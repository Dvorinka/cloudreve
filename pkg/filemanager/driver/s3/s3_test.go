package s3

import (
	"context"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/aws/aws-sdk-go-v2/aws"
	"github.com/aws/aws-sdk-go-v2/credentials"
	s3v2 "github.com/aws/aws-sdk-go-v2/service/s3"
	"github.com/cloudreve/Cloudreve/v4/ent"
	"github.com/cloudreve/Cloudreve/v4/inventory/types"
	"github.com/cloudreve/Cloudreve/v4/pkg/filemanager/fs"
	"github.com/cloudreve/Cloudreve/v4/pkg/logging"
	"github.com/cloudreve/Cloudreve/v4/pkg/setting"
	"github.com/stretchr/testify/require"
)

// Regression test for upstream cloudreve/cloudreve#3606 combined with
// Content-Type signing (upstream 28410c91): presigned part-upload URLs must
// sign "content-type" and "host", without signing "content-length" (which
// makes Ceph RGW and proxies that alter Content-Length reject PUT with 403).
func TestUploadPartURLSignsContentTypeWithoutContentLength(t *testing.T) {
	staticCredentials := aws.Credentials{
		AccessKeyID:     "akid",
		SecretAccessKey: "secret",
		Source:          "test",
	}
	cfg := aws.Config{
		Credentials: credentials.NewStaticCredentialsProvider("akid", "secret", ""),
		Region:      "us-east-1",
	}
	svc := s3v2.NewFromConfig(cfg, func(o *s3v2.Options) {
		o.BaseEndpoint = aws.String("https://s3.example.com")
		o.UsePathStyle = true
	})

	d := &Driver{
		policy:      &ent.StoragePolicy{BucketName: "bucket"},
		svc:         svc,
		presigner:   s3v2.NewPresignClient(svc),
		credentials: staticCredentials,
		region:      "us-east-1",
	}

	raw, err := d.uploadPartURL(context.Background(), "uploads/1/f.bin", "upload-id-1", 2, time.Hour)
	require.NoError(t, err)

	u, err := url.Parse(raw)
	require.NoError(t, err)
	q := u.Query()
	signedHeaders := strings.Split(q.Get("X-Amz-SignedHeaders"), ";")
	require.Contains(t, signedHeaders, "content-type")
	require.Contains(t, signedHeaders, "host")
	require.NotContains(t, signedHeaders, "content-length")
	require.Empty(t, q.Get("Content-Type"))
	require.Equal(t, "2", q.Get("partNumber"))
	require.Equal(t, "upload-id-1", q.Get("uploadId"))
}

func TestCompleteMultipartUploadURLUsesPostShapeAndEscapesKey(t *testing.T) {
	staticCredentials := aws.Credentials{
		AccessKeyID:     "akid",
		SecretAccessKey: "secret",
		Source:          "test",
	}
	cfg := aws.Config{
		Credentials: credentials.NewStaticCredentialsProvider("akid", "secret", ""),
		Region:      "us-east-1",
	}
	svc := s3v2.NewFromConfig(cfg, func(o *s3v2.Options) {
		o.BaseEndpoint = aws.String("https://s3.example.com")
		o.UsePathStyle = true
	})

	d := &Driver{
		policy:      &ent.StoragePolicy{BucketName: "bucket"},
		svc:         svc,
		presigner:   s3v2.NewPresignClient(svc),
		credentials: staticCredentials,
		region:      "us-east-1",
	}

	signingTime := time.Date(2026, 12, 24, 1, 2, 3, 0, time.UTC)
	raw, err := d.completeMultipartUploadURLAt(context.Background(), "dir/a+b %100#.bin", "upload-id-1", time.Hour, signingTime)
	require.NoError(t, err)

	u, err := url.Parse(raw)
	require.NoError(t, err)
	require.Equal(t, "/bucket/dir/a+b %100#.bin", u.Path)
	require.Equal(t, "/bucket/dir/a%2Bb%20%25100%23.bin", u.EscapedPath())
	q := u.Query()
	require.Equal(t, "upload-id-1", q.Get("uploadId"))
	require.Empty(t, q.Get("partNumber"))
	require.Equal(t, "3600", q.Get("X-Amz-Expires"))
	require.Equal(t, "7ab47b18022197d3c1a385564921b83809ee39043997987eadc3df70c927144d", q.Get("X-Amz-Signature"))
	signedHeaders := strings.Split(q.Get("X-Amz-SignedHeaders"), ";")
	require.Equal(t, []string{"content-type", "host"}, signedHeaders)
	require.Empty(t, q.Get("x-amz-sdk-checksum-algorithm"), "CompleteMultipartUpload URL must not request SDK default checksums")
}

func TestPutUsesExpectedWireShape(t *testing.T) {
	newDriver := func(t *testing.T, srvURL string) *Driver {
		siteURL, err := url.Parse("https://drive.example.com")
		require.NoError(t, err)
		policy := &ent.StoragePolicy{
			Type:       types.PolicyTypeS3,
			Server:     srvURL,
			BucketName: "test-bucket",
			IsPrivate:  true,
			AccessKey:  "AKIAEXAMPLE",
			SecretKey:  "SECRETEXAMPLE",
			Settings: &types.PolicySetting{
				Region:           "us-east-1",
				ChunkSize:        5 << 20,
				S3ForcePathStyle: true,
			},
		}
		d, err := New(context.Background(), policy, stubSettings{siteURL: siteURL}, nil, logging.NewConsoleLogger(logging.LevelError), stubMime{})
		require.NoError(t, err)
		return d
	}
	newURI := func(t *testing.T) *fs.URI {
		uri, err := fs.NewUriFromString("cloudreve://my/test.txt")
		require.NoError(t, err)
		return uri
	}

	t.Run("single put", func(t *testing.T) {
		var putBody []byte
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			switch {
			case r.Method == http.MethodHead:
				w.WriteHeader(http.StatusNotFound)
			case r.Method == http.MethodPut && r.URL.Path == "/test-bucket/uploads/put.txt" && !r.URL.Query().Has("partNumber"):
				if got := r.Header.Get("Content-Type"); got != "text/plain" {
					t.Errorf("Content-Type = %q, want text/plain", got)
				}
				if got := r.Header.Get("X-Amz-Sdk-Checksum-Algorithm"); got != "" {
					t.Errorf("unexpected SDK checksum algorithm header %q", got)
				}
				var err error
				putBody, err = io.ReadAll(r.Body)
				if err != nil {
					t.Errorf("read put body: %v", err)
				}
				w.Header().Set("ETag", `"put-etag"`)
				w.WriteHeader(http.StatusOK)
			default:
				t.Errorf("unexpected S3 request: %s %s", r.Method, r.URL.String())
				w.WriteHeader(http.StatusBadRequest)
			}
		}))
		defer srv.Close()

		d := newDriver(t, srv.URL)
		body := "hello s3"
		props := &fs.UploadProps{Uri: newURI(t), Size: int64(len(body)), SavePath: "uploads/put.txt", MimeType: "text/plain"}
		err := d.Put(context.Background(), &fs.UploadRequest{
			Props: props,
			Mode:  fs.ModeOverwrite,
			File:  io.NopCloser(strings.NewReader(body)),
		})
		require.NoError(t, err)
		require.Equal(t, body, string(putBody))
	})

	t.Run("multipart put", func(t *testing.T) {
		const partSize = 5 << 20
		var mu sync.Mutex
		partLengths := map[int]int{}
		completeSeen := false
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			switch {
			case r.Method == http.MethodHead:
				w.WriteHeader(http.StatusNotFound)
			case r.Method == http.MethodPost && r.URL.Query().Has("uploads"):
				w.Header().Set("Content-Type", "application/xml")
				w.WriteHeader(http.StatusOK)
				_, _ = w.Write([]byte(`<?xml version="1.0" encoding="UTF-8"?>` +
					`<InitiateMultipartUploadResult><Bucket>test-bucket</Bucket><Key>uploads/large.bin</Key><UploadId>upload-put</UploadId></InitiateMultipartUploadResult>`))
			case r.Method == http.MethodPut && r.URL.Query().Has("partNumber"):
				if got := r.Header.Get("X-Amz-Sdk-Checksum-Algorithm"); got != "" {
					t.Errorf("unexpected SDK checksum algorithm header on part upload %q", got)
				}
				partNumber, err := strconv.Atoi(r.URL.Query().Get("partNumber"))
				if err != nil {
					t.Errorf("invalid part number: %v", err)
					w.WriteHeader(http.StatusBadRequest)
					return
				}
				body, err := io.ReadAll(r.Body)
				if err != nil {
					t.Errorf("read part body: %v", err)
					w.WriteHeader(http.StatusBadRequest)
					return
				}
				mu.Lock()
				partLengths[partNumber] = len(body)
				mu.Unlock()
				w.Header().Set("ETag", `"part-etag"`)
				w.WriteHeader(http.StatusOK)
			case r.Method == http.MethodPost && r.URL.Query().Has("uploadId"):
				body, err := io.ReadAll(r.Body)
				if err != nil {
					t.Errorf("read complete body: %v", err)
				}
				if !strings.Contains(string(body), "<PartNumber>1</PartNumber>") || !strings.Contains(string(body), "<PartNumber>2</PartNumber>") {
					t.Errorf("complete multipart body missing parts: %q", string(body))
				}
				mu.Lock()
				completeSeen = true
				mu.Unlock()
				w.Header().Set("Content-Type", "application/xml")
				w.WriteHeader(http.StatusOK)
				_, _ = w.Write([]byte(`<?xml version="1.0" encoding="UTF-8"?>` +
					`<CompleteMultipartUploadResult><Bucket>test-bucket</Bucket><Key>uploads/large.bin</Key><ETag>"final-etag"</ETag></CompleteMultipartUploadResult>`))
			default:
				t.Errorf("unexpected S3 request: %s %s", r.Method, r.URL.String())
				w.WriteHeader(http.StatusBadRequest)
			}
		}))
		defer srv.Close()

		d := newDriver(t, srv.URL)
		size := int64(partSize + 128)
		props := &fs.UploadProps{Uri: newURI(t), Size: size, SavePath: "uploads/large.bin", MimeType: "application/octet-stream"}
		err := d.Put(context.Background(), &fs.UploadRequest{
			Props: props,
			Mode:  fs.ModeOverwrite,
			File:  io.NopCloser(io.LimitReader(zeroReader{}, size)),
		})
		require.NoError(t, err)

		mu.Lock()
		defer mu.Unlock()
		require.Equal(t, map[int]int{1: partSize, 2: 128}, partLengths)
		require.True(t, completeSeen)
	})
}

type zeroReader struct{}

func (zeroReader) Read(p []byte) (int, error) {
	for i := range p {
		p[i] = 0
	}
	return len(p), nil
}

type stubSettings struct {
	setting.Provider
	siteURL *url.URL
}

func (s stubSettings) SiteURL(context.Context) *url.URL {
	return s.siteURL
}

type stubMime struct{}

func (stubMime) TypeByName(string) string {
	return "application/octet-stream"
}

func TestTokenPresignsContentTypeHeader(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case r.Method == http.MethodHead:
			w.WriteHeader(http.StatusNotFound)
		case r.Method == http.MethodPost && r.URL.Query().Has("uploads"):
			w.Header().Set("Content-Type", "application/xml")
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte(`<?xml version="1.0" encoding="UTF-8"?>` +
				`<InitiateMultipartUploadResult>` +
				`<Bucket>test-bucket</Bucket>` +
				`<Key>uploads/1/test.docx</Key>` +
				`<UploadId>upload-123</UploadId>` +
				`</InitiateMultipartUploadResult>`))
		default:
			t.Errorf("unexpected S3 request: %s %s", r.Method, r.URL.String())
			w.WriteHeader(http.StatusBadRequest)
		}
	}))
	defer srv.Close()

	siteURL, err := url.Parse("https://drive.example.com")
	require.NoError(t, err)

	policy := &ent.StoragePolicy{
		Type:       types.PolicyTypeS3,
		Server:     srv.URL,
		BucketName: "test-bucket",
		IsPrivate:  true,
		AccessKey:  "AKIAEXAMPLE",
		SecretKey:  "SECRETEXAMPLE",
		Settings: &types.PolicySetting{
			Region:           "us-east-1",
			ChunkSize:        5 << 20,
			S3ForcePathStyle: true,
		},
	}

	d, err := New(context.Background(), policy, stubSettings{siteURL: siteURL}, nil, logging.NewConsoleLogger(logging.LevelError), stubMime{})
	require.NoError(t, err)

	uri, err := fs.NewUriFromString("cloudreve://my/test.docx")
	require.NoError(t, err)

	expire := time.Now().Add(time.Hour)
	props := &fs.UploadProps{
		Uri:             uri,
		Size:            (5 << 20) + 128,
		SavePath:        "uploads/1/test.docx",
		UploadSessionID: "session-1",
		ExpireAt:        expire,
	}
	session := &fs.UploadSession{
		Props:          props,
		CallbackSecret: "secret-1",
	}
	req := &fs.UploadRequest{Props: props}

	cred, err := d.Token(context.Background(), session, req)
	require.NoError(t, err)
	require.Equal(t, "upload-123", cred.UploadID)
	require.Len(t, cred.UploadURLs, 2)

	for i, rawURL := range cred.UploadURLs {
		parsed, err := url.Parse(rawURL)
		require.NoError(t, err)
		signedHeaders := strings.Split(parsed.Query().Get("X-Amz-SignedHeaders"), ";")
		require.Contains(t, signedHeaders, "content-type", "chunk %d UploadPart URL must sign content-type", i)
		require.NotContains(t, signedHeaders, "content-length", "chunk %d UploadPart URL must not sign content-length (Ceph RGW #3606)", i)
		require.Contains(t, signedHeaders, "host", "chunk %d UploadPart URL must sign host", i)
		require.Empty(t, parsed.Query().Get("Content-Type"), "Content-Type must remain a signed header, not hoisted to query")
		require.Empty(t, parsed.Query().Get("x-amz-sdk-checksum-algorithm"), "chunk %d UploadPart URL must not request SDK default checksums", i)
	}

	completeParsed, err := url.Parse(cred.CompleteURL)
	require.NoError(t, err)
	completeSignedHeaders := strings.Split(completeParsed.Query().Get("X-Amz-SignedHeaders"), ";")
	require.Contains(t, completeSignedHeaders, "content-type", "CompleteMultipartUpload URL must sign content-type")
	require.Contains(t, completeSignedHeaders, "host", "CompleteMultipartUpload URL must sign host")
	require.Empty(t, completeParsed.Query().Get("Content-Type"))
}

func TestS3ClientCache(t *testing.T) {
	basePolicy := func() *ent.StoragePolicy {
		return &ent.StoragePolicy{
			Type:       types.PolicyTypeS3,
			Server:     "https://s3-cache-test.example.com",
			BucketName: "bucket-a",
			AccessKey:  "ak-cache-1",
			SecretKey:  "sk-cache-1",
			Settings: &types.PolicySetting{
				Region:           "us-east-1",
				S3ForcePathStyle: true,
			},
		}
	}

	logger := logging.NewConsoleLogger(logging.LevelError)
	d1, err := New(context.Background(), basePolicy(), nil, nil, logger, stubMime{})
	require.NoError(t, err)
	d2, err := New(context.Background(), basePolicy(), nil, nil, logger, stubMime{})
	require.NoError(t, err)
	require.Same(t, d1.svc, d2.svc)
	require.Same(t, d1.presigner, d2.presigner)

	diffCred := basePolicy()
	diffCred.SecretKey = "sk-cache-2"
	d3, err := New(context.Background(), diffCred, nil, nil, logger, stubMime{})
	require.NoError(t, err)
	require.NotSame(t, d1.svc, d3.svc)

	diffRegion := basePolicy()
	diffRegion.Settings.Region = "eu-central-1"
	d4, err := New(context.Background(), diffRegion, nil, nil, logger, stubMime{})
	require.NoError(t, err)
	require.NotSame(t, d1.svc, d4.svc)

	diffStyle := basePolicy()
	diffStyle.Settings.S3ForcePathStyle = false
	d5, err := New(context.Background(), diffStyle, nil, nil, logger, stubMime{})
	require.NoError(t, err)
	require.NotSame(t, d1.svc, d5.svc)
}
