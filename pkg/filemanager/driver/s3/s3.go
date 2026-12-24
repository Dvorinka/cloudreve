package s3

import (
	"context"
	"crypto/sha256"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/cloudreve/Cloudreve/v4/ent"
	"github.com/cloudreve/Cloudreve/v4/inventory/types"
	"github.com/cloudreve/Cloudreve/v4/pkg/boolset"
	"github.com/cloudreve/Cloudreve/v4/pkg/cluster/routes"
	"github.com/cloudreve/Cloudreve/v4/pkg/conf"
	"github.com/cloudreve/Cloudreve/v4/pkg/filemanager/chunk"
	"github.com/cloudreve/Cloudreve/v4/pkg/filemanager/chunk/backoff"
	"github.com/cloudreve/Cloudreve/v4/pkg/filemanager/driver"
	"github.com/cloudreve/Cloudreve/v4/pkg/filemanager/fs"
	"github.com/cloudreve/Cloudreve/v4/pkg/filemanager/fs/mime"
	"github.com/cloudreve/Cloudreve/v4/pkg/logging"
	"github.com/cloudreve/Cloudreve/v4/pkg/request"
	"github.com/cloudreve/Cloudreve/v4/pkg/serializer"
	"github.com/cloudreve/Cloudreve/v4/pkg/setting"
	"github.com/samber/lo"

	"github.com/aws/aws-sdk-go-v2/aws"
	"github.com/aws/aws-sdk-go-v2/aws/signer/v4"
	"github.com/aws/aws-sdk-go-v2/credentials"
	"github.com/aws/aws-sdk-go-v2/feature/s3/transfermanager"
	s3v2 "github.com/aws/aws-sdk-go-v2/service/s3"
	s3types "github.com/aws/aws-sdk-go-v2/service/s3/types"
	smithymiddleware "github.com/aws/smithy-go/middleware"
	smithyhttp "github.com/aws/smithy-go/transport/http"
)

// Driver S3 compatible driver
type Driver struct {
	policy    *ent.StoragePolicy
	chunkSize int64

	settings setting.Provider
	l        logging.Logger
	config   conf.ConfigProvider
	mime     mime.MimeDetector

	svc         *s3v2.Client
	presigner   *s3v2.PresignClient
	credentials aws.Credentials
	region      string
}

// UploadPolicy S3上传策略
type UploadPolicy struct {
	Expiration string        `json:"expiration"`
	Conditions []interface{} `json:"conditions"`
}

// MetaData 文件信息
type MetaData struct {
	Size int64
	Etag string
}

var (
	features = &boolset.BooleanSet{}

	s3ClientCacheMu sync.RWMutex
	s3ClientCache   = make(map[[32]byte]cachedS3Client)
)

const maxS3ClientCacheEntries = 128

type cachedS3Client struct {
	svc         *s3v2.Client
	presigner   *s3v2.PresignClient
	credentials aws.Credentials
	region      string
}

func s3ClientCacheKey(endpoint, region, accessKey, secretKey string, forcePathStyle bool) [32]byte {
	h := sha256.New()
	writeField := func(v string) {
		var lenBuf [4]byte
		binary.BigEndian.PutUint32(lenBuf[:], uint32(len(v)))
		_, _ = h.Write(lenBuf[:])
		_, _ = h.Write([]byte(v))
	}
	writeField(endpoint)
	writeField(region)
	writeField(accessKey)
	writeField(secretKey)
	if forcePathStyle {
		_, _ = h.Write([]byte{1})
	} else {
		_, _ = h.Write([]byte{0})
	}
	var sum [32]byte
	copy(sum[:], h.Sum(nil))
	return sum
}

func getOrCreateS3Client(endpoint, region, accessKey, secretKey string, forcePathStyle bool) (cachedS3Client, error) {
	key := s3ClientCacheKey(endpoint, region, accessKey, secretKey, forcePathStyle)

	s3ClientCacheMu.RLock()
	if cached, ok := s3ClientCache[key]; ok {
		s3ClientCacheMu.RUnlock()
		return cached, nil
	}
	s3ClientCacheMu.RUnlock()

	s3ClientCacheMu.Lock()
	defer s3ClientCacheMu.Unlock()
	if cached, ok := s3ClientCache[key]; ok {
		return cached, nil
	}

	staticCredentials := aws.Credentials{
		AccessKeyID:     accessKey,
		SecretAccessKey: secretKey,
		Source:          "storage policy",
	}
	cfg := aws.Config{
		Credentials: credentials.NewStaticCredentialsProvider(accessKey, secretKey, ""),
		Region:      region,
		HTTPClient:  &http.Client{Transport: request.DefaultTransport()},
	}
	svc := s3v2.NewFromConfig(cfg, func(o *s3v2.Options) {
		o.BaseEndpoint = aws.String(endpoint)
		o.UsePathStyle = forcePathStyle
	})

	cached := cachedS3Client{
		svc:         svc,
		presigner:   s3v2.NewPresignClient(svc),
		credentials: staticCredentials,
		region:      region,
	}
	if len(s3ClientCache) >= maxS3ClientCacheEntries {
		clear(s3ClientCache)
	}
	s3ClientCache[key] = cached
	return cached, nil
}

func init() {
	boolset.Sets(map[driver.HandlerCapability]bool{
		driver.HandlerCapabilityUploadSentinelRequired: true,
	}, features)
}

func New(ctx context.Context, policy *ent.StoragePolicy, settings setting.Provider,
	config conf.ConfigProvider, l logging.Logger, mime mime.MimeDetector) (*Driver, error) {
	chunkSize := int64(25 << 20) // 25 MB
	if policy.Settings != nil && policy.Settings.ChunkSize > 0 {
		chunkSize = policy.Settings.ChunkSize
	}

	driver := &Driver{
		policy:    policy,
		settings:  settings,
		chunkSize: chunkSize,
		config:    config,
		l:         l,
		mime:      mime,
	}

	// S3-compatible servers ignore the region value but the AWS SDK still
	// requires one; an empty region fails every signed request with
	// MissingRegion (upstream #3592).
	region := "us-east-1"
	forcePathStyle := false
	if policy.Settings != nil {
		if policy.Settings.Region != "" {
			region = policy.Settings.Region
		}
		forcePathStyle = policy.Settings.S3ForcePathStyle
	}

	cached, err := getOrCreateS3Client(policy.Server, region, policy.AccessKey, policy.SecretKey, forcePathStyle)
	if err != nil {
		return nil, err
	}
	driver.svc = cached.svc
	driver.presigner = cached.presigner
	driver.credentials = cached.credentials
	driver.region = cached.region

	return driver, nil
}

// List 列出给定路径下的文件
func (handler *Driver) List(ctx context.Context, base string, onProgress driver.ListProgressFunc, recursive bool) ([]fs.PhysicalObject, error) {
	// 初始化列目录参数
	base = strings.TrimPrefix(base, "/")
	if base != "" {
		base += "/"
	}

	opt := &s3v2.ListObjectsInput{
		Bucket:  &handler.policy.BucketName,
		Prefix:  &base,
		MaxKeys: aws.Int32(1000),
	}

	// 是否为递归列出
	if !recursive {
		opt.Delimiter = aws.String("/")
	}

	var (
		objects []s3types.Object
		commons []s3types.CommonPrefix
	)

	for {
		res, err := handler.svc.ListObjects(ctx, opt)
		if err != nil {
			return nil, err
		}
		objects = append(objects, res.Contents...)
		commons = append(commons, res.CommonPrefixes...)

		// 如果本次未列取完，则继续使用marker获取结果
		if *res.IsTruncated {
			opt.Marker = res.NextMarker
		} else {
			break
		}
	}

	// 处理列取结果
	res := make([]fs.PhysicalObject, 0, len(objects)+len(commons))

	// 处理目录
	for _, object := range commons {
		rel, err := filepath.Rel(*opt.Prefix, *object.Prefix)
		if err != nil {
			continue
		}
		res = append(res, fs.PhysicalObject{
			Name:         path.Base(*object.Prefix),
			RelativePath: filepath.ToSlash(rel),
			Size:         0,
			IsDir:        true,
			LastModify:   time.Now(),
		})
	}
	onProgress(len(commons))

	// 处理文件
	for _, object := range objects {
		if strings.HasSuffix(*object.Key, "/") && *object.Size == 0 {
			continue
		}
		rel, err := filepath.Rel(*opt.Prefix, *object.Key)
		if err != nil {
			continue
		}
		res = append(res, fs.PhysicalObject{
			Name:         path.Base(*object.Key),
			Source:       *object.Key,
			RelativePath: filepath.ToSlash(rel),
			Size:         int64(*object.Size),
			IsDir:        false,
			LastModify:   time.Now(),
		})
	}
	onProgress(len(objects))

	return res, nil
}

// Open 打开文件
func (handler *Driver) Open(ctx context.Context, path string) (*os.File, error) {
	return nil, errors.New("not implemented")
}

// Put 将文件流保存到指定目录
func (handler *Driver) Put(ctx context.Context, file *fs.UploadRequest) error {
	defer file.Close()

	// 是否允许覆盖
	overwrite := file.Mode&fs.ModeOverwrite == fs.ModeOverwrite
	if !overwrite {
		// Check for duplicated file
		if _, err := handler.Meta(ctx, file.Props.SavePath); err == nil {
			return fs.ErrFileExisted
		}
	}

	uploader := transfermanager.New(handler.svc, func(u *transfermanager.Options) {
		u.PartSizeBytes = handler.chunkSize
		u.MultipartUploadThreshold = handler.chunkSize
		u.RequestChecksumCalculation = aws.RequestChecksumCalculationWhenRequired
	})

	mimeType := file.Props.MimeType
	if mimeType == "" {
		mimeType = handler.mime.TypeByName(file.Props.Uri.Name())
	}

	_, err := uploader.UploadObject(ctx, &transfermanager.UploadObjectInput{
		Bucket:      &handler.policy.BucketName,
		Key:         &file.Props.SavePath,
		Body:        io.LimitReader(file, file.Props.Size),
		ContentType: aws.String(mimeType),
	})

	if err != nil {
		return err
	}

	return nil
}

// Delete 删除一个或多个文件，
// 返回未删除的文件，及遇到的最后一个错误
func (handler *Driver) Delete(ctx context.Context, files ...string) ([]string, error) {
	failed := make([]string, 0, len(files))
	batchSize := handler.policy.Settings.S3DeleteBatchSize
	if batchSize == 0 {
		// https://docs.aws.amazon.com/AmazonS3/latest/API/API_DeleteObjects.html
		// The request can contain a list of up to 1000 keys that you want to delete.
		batchSize = 1000
	}

	var lastErr error

	groups := lo.Chunk(files, batchSize)
	for _, group := range groups {
		if len(group) == 1 {
			// Invoke single file delete API
			_, err := handler.svc.DeleteObject(ctx, &s3v2.DeleteObjectInput{
				Bucket: &handler.policy.BucketName,
				Key:    &group[0],
			})

			if err != nil {
				var noSuchKey *s3types.NoSuchKey
				// Ignore NoSuchKey error
				if errors.As(err, &noSuchKey) {
					continue
				}
				failed = append(failed, group[0])
				lastErr = err
			}
		} else {
			// Invoke batch delete API
			res, err := handler.svc.DeleteObjects(ctx,
				&s3v2.DeleteObjectsInput{
					Bucket: &handler.policy.BucketName,
					Delete: &s3types.Delete{
						Objects: lo.Map(group, func(s string, i int) s3types.ObjectIdentifier {
							return s3types.ObjectIdentifier{Key: &s}
						}),
					},
				})

			if err != nil {
				failed = append(failed, group...)
				lastErr = err
				continue
			}

			for _, v := range res.Errors {
				handler.l.Debug("Failed to delete file: %s, Code:%s, Message:%s", v.Key, v.Code, v.Key)
				failed = append(failed, *v.Key)
			}
		}
	}

	return failed, lastErr

}

// Thumb 获取文件缩略图
func (handler *Driver) Thumb(ctx context.Context, expire *time.Time, ext string, e fs.Entity) (string, error) {
	return "", errors.New("not implemented")
}

// Source 获取外链URL
func (handler *Driver) Source(ctx context.Context, e fs.Entity, args *driver.GetSourceArgs) (string, error) {
	ttl := time.Duration(604800) * time.Second // 7 days
	if args.Expire != nil {
		ttl = time.Until(*args.Expire)
	}

	var (
		signedURL string
		err       error
	)
	if args.HTTPMethod() == http.MethodHead {
		req, presignErr := handler.presigner.PresignHeadObject(ctx, &s3v2.HeadObjectInput{
			Bucket: &handler.policy.BucketName,
			Key:    aws.String(e.Source()),
		}, s3v2.WithPresignExpires(ttl))
		if presignErr == nil {
			signedURL = req.URL
		}
		err = presignErr
	} else {
		var contentDescription *string
		if args.IsDownload {
			encodedFilename := url.PathEscape(args.DisplayName)
			contentDescription = aws.String(fmt.Sprintf(`attachment; filename="%s"; filename*=UTF-8''%s`,
				encodedFilename, encodedFilename))
		}

		req, presignErr := handler.presigner.PresignGetObject(ctx,
			&s3v2.GetObjectInput{
				Bucket:                     &handler.policy.BucketName,
				Key:                        aws.String(e.Source()),
				ResponseContentDisposition: contentDescription,
			}, s3v2.WithPresignExpires(ttl))
		if presignErr == nil {
			signedURL = req.URL
		}
		err = presignErr
	}
	if err != nil {
		return "", err
	}

	// 将最终生成的签名URL域名换成用户自定义的加速域名（如果有）
	finalURL, err := url.Parse(signedURL)
	if err != nil {
		return "", err
	}

	// 公有空间替换掉Key及不支持的头
	if !handler.policy.IsPrivate {
		finalURL.RawQuery = ""
	}

	return finalURL.String(), nil
}

// Token 获取上传策略和认证Token
func (handler *Driver) Token(ctx context.Context, uploadSession *fs.UploadSession, file *fs.UploadRequest) (*fs.UploadCredential, error) {
	// Check for duplicated file
	if _, err := handler.Meta(ctx, file.Props.SavePath); err == nil {
		return nil, fs.ErrFileExisted
	}

	// 生成回调地址
	siteURL := handler.settings.SiteURL(setting.UseFirstSiteUrl(ctx))
	// 在从机端创建上传会话
	uploadSession.ChunkSize = handler.chunkSize
	uploadSession.Callback = routes.MasterSlaveCallbackUrl(siteURL, types.PolicyTypeS3, uploadSession.Props.UploadSessionID, uploadSession.CallbackSecret).String()

	mimeType := file.Props.MimeType
	if mimeType == "" {
		mimeType = handler.mime.TypeByName(file.Props.Uri.Name())
	}

	// 创建分片上传
	res, err := handler.svc.CreateMultipartUpload(ctx, &s3v2.CreateMultipartUploadInput{
		Bucket:      &handler.policy.BucketName,
		Key:         &uploadSession.Props.SavePath,
		Expires:     &uploadSession.Props.ExpireAt,
		ContentType: aws.String(mimeType),
	})
	if err != nil {
		return nil, fmt.Errorf("failed to create multipart upload: %w", err)
	}

	uploadSession.UploadID = *res.UploadId

	// 为每个分片签名上传 URL
	chunks := chunk.NewChunkGroup(file, handler.chunkSize, &backoff.ConstantBackoff{}, false, handler.l, "")
	urls := make([]string, chunks.Num())
	for chunks.Next() {
		err := chunks.Process(func(c *chunk.ChunkGroup, chunk io.Reader) error {
			signedURL, err := handler.uploadPartURL(
				ctx, uploadSession.Props.SavePath, *res.UploadId, int64(c.Index()+1),
				time.Until(uploadSession.Props.ExpireAt))
			if err != nil {
				return err
			}

			urls[c.Index()] = signedURL
			return nil
		})
		if err != nil {
			return nil, err
		}
	}

	// 签名完成分片上传的请求URL
	signedURL, err := handler.completeMultipartUploadURL(ctx, file.Props.SavePath, *res.UploadId, time.Until(uploadSession.Props.ExpireAt))
	if err != nil {
		return nil, err
	}

	// 生成上传凭证
	return &fs.UploadCredential{
		UploadID:    *res.UploadId,
		UploadURLs:  urls,
		CompleteURL: signedURL,
		SessionID:   uploadSession.Props.UploadSessionID,
		ChunkSize:   handler.chunkSize,
	}, nil
}

// uploadPartURL presigns a part-upload URL. ContentLength must not be set on the
// input: it puts "content-length" into X-Amz-SignedHeaders, and Ceph RGW (as
// well as proxies that alter or drop Content-Length) then rejects the browser's
// PUT with 403 AccessDenied (upstream cloudreve/cloudreve#3606).
// Content-Type is explicitly signed to match the client's application/octet-stream header.
func (handler *Driver) uploadPartURL(ctx context.Context, key, uploadID string, partNumber int64, ttl time.Duration) (string, error) {
	req, err := handler.presigner.PresignUploadPart(ctx, &s3v2.UploadPartInput{
		Bucket:     &handler.policy.BucketName,
		Key:        &key,
		PartNumber: aws.Int32(int32(partNumber)),
		UploadId:   &uploadID,
	},
		s3v2.WithPresignExpires(ttl),
		s3v2.WithPresignClientFromClientOptions(withSignedOctetStreamContentType()),
	)
	if err != nil {
		return "", err
	}
	return req.URL, nil
}

func withSignedOctetStreamContentType() func(*s3v2.Options) {
	return func(o *s3v2.Options) {
		o.APIOptions = append(o.APIOptions, func(stack *smithymiddleware.Stack) error {
			return stack.Build.Add(smithymiddleware.BuildMiddlewareFunc("CloudreveSignedContentType",
				func(ctx context.Context, in smithymiddleware.BuildInput, next smithymiddleware.BuildHandler) (smithymiddleware.BuildOutput, smithymiddleware.Metadata, error) {
					if req, ok := in.Request.(*smithyhttp.Request); ok {
						req.Header.Set("Content-Type", "application/octet-stream")
					}
					return next.HandleBuild(ctx, in)
				}), smithymiddleware.After)
		})
	}
}

// completeMultipartUploadURL presigns the CompleteMultipartUpload POST. SDK v2
// does not expose a modeled presigner for this operation, so derive the exact
// endpoint from an UploadPart presign for the same object and sign the POST
// with an unsigned payload, matching SDK v1 behavior.
func (handler *Driver) completeMultipartUploadURL(ctx context.Context, key, uploadID string, ttl time.Duration) (string, error) {
	return handler.completeMultipartUploadURLAt(ctx, key, uploadID, ttl, time.Now())
}

func (handler *Driver) completeMultipartUploadURLAt(ctx context.Context, key, uploadID string, ttl time.Duration, signingTime time.Time) (string, error) {
	templateURL, err := handler.uploadPartURL(ctx, key, uploadID, 1, ttl)
	if err != nil {
		return "", err
	}

	endpoint, err := url.Parse(templateURL)
	if err != nil {
		return "", err
	}
	query := url.Values{}
	query.Set("uploadId", uploadID)
	query.Set("X-Amz-Expires", fmt.Sprintf("%d", int64(ttl/time.Second)))
	endpoint.RawQuery = query.Encode()

	req := &http.Request{
		Method: http.MethodPost,
		URL:    endpoint,
		Header: make(http.Header),
	}
	req.Header.Set("Content-Type", "application/octet-stream")

	signer := v4.NewSigner(func(o *v4.SignerOptions) {
		o.DisableURIPathEscaping = true
	})
	signedURL, _, err := signer.PresignHTTP(ctx, handler.credentials, req, "UNSIGNED-PAYLOAD", "s3", handler.region, signingTime)
	return signedURL, err
}

// Meta 获取文件信息
func (handler *Driver) Meta(ctx context.Context, path string) (*MetaData, error) {
	res, err := handler.svc.HeadObject(ctx,
		&s3v2.HeadObjectInput{
			Bucket: &handler.policy.BucketName,
			Key:    &path,
		})

	if err != nil {
		return nil, err
	}

	if res == nil || res.ContentLength == nil {
		return nil, errors.New("invalid response from S3: missing ContentLength")
	}

	etag := ""
	if res.ETag != nil {
		etag = *res.ETag
	}

	return &MetaData{
		Size: *res.ContentLength,
		Etag: etag,
	}, nil

}

// CORS 创建跨域策略
func (handler *Driver) CORS() error {
	rule := s3types.CORSRule{
		AllowedMethods: []string{
			"GET",
			"POST",
			"PUT",
			"DELETE",
			"HEAD",
		},
		AllowedOrigins: []string{"*"},
		AllowedHeaders: []string{"*"},
		ExposeHeaders:  []string{"ETag"},
		MaxAgeSeconds:  aws.Int32(3600),
	}

	_, err := handler.svc.PutBucketCors(context.Background(), &s3v2.PutBucketCorsInput{
		Bucket: &handler.policy.BucketName,
		CORSConfiguration: &s3types.CORSConfiguration{
			CORSRules: []s3types.CORSRule{rule},
		},
	})

	return err
}

// 取消上传凭证
func (handler *Driver) CancelToken(ctx context.Context, uploadSession *fs.UploadSession) error {
	_, err := handler.svc.AbortMultipartUpload(ctx, &s3v2.AbortMultipartUploadInput{
		UploadId: &uploadSession.UploadID,
		Bucket:   &handler.policy.BucketName,
		Key:      &uploadSession.Props.SavePath,
	})
	return err
}

func (handler *Driver) cancelUpload(key, id *string) {
	if _, err := handler.svc.AbortMultipartUpload(context.Background(), &s3v2.AbortMultipartUploadInput{
		Bucket:   &handler.policy.BucketName,
		UploadId: id,
		Key:      key,
	}); err != nil {
		handler.l.Warning("failed to abort multipart upload: %s", err)
	}
}

func (handler *Driver) Capabilities() *driver.Capabilities {
	return &driver.Capabilities{
		StaticFeatures:  features,
		MediaMetaProxy:  handler.policy.Settings.MediaMetaGeneratorProxy,
		ThumbProxy:      handler.policy.Settings.ThumbGeneratorProxy,
		MaxSourceExpire: time.Duration(604800) * time.Second,
	}
}

func (handler *Driver) MediaMeta(ctx context.Context, path, ext, language string) ([]driver.MediaMeta, error) {
	return nil, errors.New("not implemented")
}

func (handler *Driver) LocalPath(ctx context.Context, path string) string {
	return ""
}

func (handler *Driver) CompleteUpload(ctx context.Context, session *fs.UploadSession) error {
	if session.SentinelTaskID == 0 {
		return nil
	}

	// Make sure uploaded file size is correct
	res, err := handler.Meta(ctx, session.Props.SavePath)
	if err != nil {
		return fmt.Errorf("failed to get uploaded file size: %w", err)
	}

	if res.Size != session.Props.Size {
		return serializer.NewError(
			serializer.CodeMetaMismatch,
			fmt.Sprintf("File size not match, expected: %d, actual: %d", session.Props.Size, res.Size),
			nil,
		)
	}
	return nil
}

type Reader struct {
	r io.Reader
}

func (r Reader) Read(p []byte) (int, error) {
	return r.r.Read(p)
}
