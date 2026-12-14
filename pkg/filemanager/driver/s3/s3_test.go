package s3

import (
	"context"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
	"time"

	"github.com/aws/aws-sdk-go/aws"
	"github.com/aws/aws-sdk-go/aws/credentials"
	"github.com/aws/aws-sdk-go/aws/session"
	awss3 "github.com/aws/aws-sdk-go/service/s3"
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
	sess, err := session.NewSession(&aws.Config{
		Credentials:      credentials.NewStaticCredentials("akid", "secret", ""),
		Endpoint:         aws.String("https://s3.example.com"),
		Region:           aws.String("us-east-1"),
		S3ForcePathStyle: aws.Bool(true),
	})
	require.NoError(t, err)

	d := &Driver{
		policy: &ent.StoragePolicy{BucketName: "bucket"},
		svc:    awss3.New(sess),
	}

	raw, err := d.uploadPartURL("uploads/1/f.bin", "upload-id-1", 2, time.Hour)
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
	require.Same(t, d1.sess, d2.sess)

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
