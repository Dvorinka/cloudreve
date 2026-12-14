package routers

import (
	"compress/gzip"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	gingzip "github.com/gin-contrib/gzip"
	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/require"
)

func TestGzipExcludedPaths(t *testing.T) {
	t.Parallel()
	gin.SetMode(gin.TestMode)

	r := gin.New()
	r.Use(gingzip.Gzip(gingzip.DefaultCompression, gingzip.WithExcludedPaths(gzipExcludedPaths())))

	payload := strings.Repeat(`{"id":"123","name":"cloudreve.txt"},`, 20)
	handler := func(c *gin.Context) {
		c.String(http.StatusOK, payload)
	}

	compressedPaths := []string{
		"/api/v4/file",
		"/api/v4/site/config",
		"/api/v4/share",
		"/api/v4/admin/summary",
		"/api/v4/user/me",
	}
	excludedPaths := []string{
		"/api/v4/file/content/abc/0/a.bin",
		"/api/v4/file/thumb",
		"/api/v4/file/archive/s1/archive.zip",
		"/api/v4/file/upload",
		"/api/v4/file/wopi/1/contents",
		"/api/v4/user/avatar/1",
		"/api/v4/slave/download",
		"/api/v4/callback/oss",
		"/api/v4/mcp",
		"/dav/test.bin",
		"/f/abc/test.bin",
	}

	for _, p := range compressedPaths {
		r.GET(p, handler)
	}
	for _, p := range excludedPaths {
		r.GET(p, handler)
	}

	for _, p := range compressedPaths {
		req := httptest.NewRequest(http.MethodGet, p, nil)
		req.Header.Set("Accept-Encoding", "gzip")
		w := httptest.NewRecorder()
		r.ServeHTTP(w, req)

		require.Equal(t, http.StatusOK, w.Code, "path %s", p)
		require.Equal(t, "gzip", w.Header().Get("Content-Encoding"), "expected gzip for %s", p)

		gr, err := gzip.NewReader(w.Body)
		require.NoError(t, err, "path %s", p)
		raw, err := io.ReadAll(gr)
		require.NoError(t, err, "path %s", p)
		require.NoError(t, gr.Close())
		require.Equal(t, payload, string(raw))
	}

	for _, p := range excludedPaths {
		req := httptest.NewRequest(http.MethodGet, p, nil)
		req.Header.Set("Accept-Encoding", "gzip")
		w := httptest.NewRecorder()
		r.ServeHTTP(w, req)

		require.Equal(t, http.StatusOK, w.Code, "path %s", p)
		require.Empty(t, w.Header().Get("Content-Encoding"), "expected no gzip for %s", p)
		require.Equal(t, payload, w.Body.String())
	}
}
