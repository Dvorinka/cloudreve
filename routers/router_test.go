package routers

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"

	"github.com/cloudreve/Cloudreve/v4/application/dependency"
	"github.com/cloudreve/Cloudreve/v4/ent"
	"github.com/cloudreve/Cloudreve/v4/inventory"
	"github.com/cloudreve/Cloudreve/v4/inventory/types"
	"github.com/cloudreve/Cloudreve/v4/middleware"
	"github.com/cloudreve/Cloudreve/v4/pkg/auth"
	"github.com/cloudreve/Cloudreve/v4/pkg/cache"
	"github.com/cloudreve/Cloudreve/v4/pkg/conf"
	"github.com/cloudreve/Cloudreve/v4/pkg/filemanager/fs/dbfs"
	"github.com/cloudreve/Cloudreve/v4/pkg/hashid"
	"github.com/cloudreve/Cloudreve/v4/pkg/logging"
	"github.com/cloudreve/Cloudreve/v4/pkg/serializer"
	"github.com/cloudreve/Cloudreve/v4/pkg/setting"
	"github.com/cloudreve/Cloudreve/v4/pkg/util"
	"github.com/gin-contrib/static"
	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/require"
)

// stubSettingProvider satisfies setting.Provider for route registration;
// per-request setting reads are not exercised here.
type stubSettingProvider struct {
	setting.Provider
}

func (*stubSettingProvider) AuditLogEnabled(context.Context, int) bool { return false }

// TestMasterRouteWiring verifies the master router mounts the core route
// groups end-to-end — a renamed path or dropped middleware chain fails here.
func TestMasterRouteWiring(t *testing.T) {
	gin.SetMode(gin.TestMode)
	logger := logging.NewConsoleLogger(logging.LevelError)
	cfg, err := conf.NewIniConfigProvider(filepath.Join(t.TempDir(), "conf.ini"), logger)
	require.NoError(t, err)

	dep := dependency.NewDependency(
		dependency.WithLogger(logger),
		dependency.WithConfigProvider(cfg),
		dependency.WithGeneralAuth(auth.HMACAuth{SecretKey: []byte("test")}),
		dependency.WithSettingProvider(&stubSettingProvider{}),
	)

	engine := InitRouter(dep)

	have := make(map[string]bool)
	for _, r := range engine.Routes() {
		have[r.Method+" "+r.Path] = true
	}

	expected := []string{
		"GET /api/v4/site/ping",
		"GET /api/v4/site/config/:section",
		"POST /api/v4/session/token",
		"GET /api/v4/session/prepare",
		"POST /api/v4/user",
		"GET /api/v4/user/activate/:id",
		"GET /api/v4/user/info/:id",
		"PUT /api/v4/file/upload",
		"POST /api/v4/file/upload/:sessionId/:index",
		"GET /api/v4/file/tag",
		"PATCH /api/v4/file/tag",
		"DELETE /api/v4/file/tag",
		"PATCH /api/v4/file/view/fields",
		"POST /api/v4/share/purchase/:id",
		"GET /api/v4/share/listed",
		"GET /api/v4/session/qq/login",
		"GET /api/v4/session/qq/callback",
		"DELETE /api/v4/user/setting/sso_binding/:provider",
		"POST /api/v4/user/vault",
		"PUT /api/v4/user/vault/unlock",
		"DELETE /api/v4/user/vault/unlock",
		"DELETE /api/v4/user/vault",
		"PUT /api/v4/user/setting/2fa/backup",
		"GET /f/:id/:name",
	}
	for _, e := range expected {
		require.True(t, have[e], "route missing: %s", e)
	}
}

type directLinkScopeConfig struct {
	conf.ConfigProvider
}

func (directLinkScopeConfig) System() *conf.System {
	return &conf.System{Mode: conf.MasterMode, SessionSecret: "direct-link-scope-test"}
}

func (directLinkScopeConfig) Cors() *conf.Cors {
	return &conf.Cors{AllowOrigins: []string{"UNSET"}}
}

type directLinkScopeTokenAuth struct {
	auth.TokenAuth
	scopes []string
}

func (a *directLinkScopeTokenAuth) VerifyAndRetrieveUser(c *gin.Context) (bool, error) {
	util.WithValue(c, inventory.UserIDCtx{}, 1)
	if a.scopes != nil {
		util.WithValue(c, auth.ScopeContextKey{}, a.scopes)
	}
	return false, nil
}

type directLinkScopeUsers struct {
	inventory.UserClient
}

func (directLinkScopeUsers) GetLoginUserByID(context.Context, int) (*ent.User, error) {
	return &ent.User{ID: 1}, nil
}

type directLinkScopeDep struct {
	dependency.Dep
	tokenAuth *directLinkScopeTokenAuth
	encoder   hashid.Encoder
}

func (*directLinkScopeDep) ConfigProvider() conf.ConfigProvider { return directLinkScopeConfig{} }
func (*directLinkScopeDep) Logger() logging.Logger {
	return logging.NewConsoleLogger(logging.LevelError)
}
func (*directLinkScopeDep) ServerStaticFS() static.ServeFileSystem { return nil }
func (*directLinkScopeDep) KV() cache.Driver                       { return nil }
func (*directLinkScopeDep) GeneralAuth() auth.Auth                 { return nil }
func (*directLinkScopeDep) SettingProvider() setting.Provider      { return nil }
func (*directLinkScopeDep) UserClient() inventory.UserClient       { return directLinkScopeUsers{} }
func (d *directLinkScopeDep) HashIDEncoder() hashid.Encoder        { return d.encoder }
func (d *directLinkScopeDep) TokenAuth() auth.TokenAuth            { return d.tokenAuth }
func (d *directLinkScopeDep) ForkWithLogger(ctx context.Context, _ logging.Logger) context.Context {
	return context.WithValue(ctx, dependency.DepCtx{}, d)
}

func TestDirectLinkRoutesRequireWriteScope(t *testing.T) {
	oldMode := gin.Mode()
	oldStore := middleware.Store
	gin.SetMode(gin.TestMode)
	t.Cleanup(func() {
		gin.SetMode(oldMode)
		middleware.Store = oldStore
	})

	tokenAuth := &directLinkScopeTokenAuth{}
	encoder, err := hashid.New("direct-link-scope-test")
	require.NoError(t, err)
	router := initMasterRouter(&directLinkScopeDep{tokenAuth: tokenAuth, encoder: encoder})
	tests := []struct {
		name          string
		scopes        []string
		wantCode      int
		requiredScope string
	}{
		{
			name:          "read only",
			scopes:        []string{"openid", types.ScopeFilesRead},
			wantCode:      serializer.CodeInsufficientScope,
			requiredScope: types.ScopeFilesWrite,
		},
		{
			name:          "no file scope",
			scopes:        []string{"openid"},
			wantCode:      serializer.CodeInsufficientScope,
			requiredScope: types.ScopeFilesRead,
		},
		{
			name:     "write implies read",
			scopes:   []string{"openid", types.ScopeFilesWrite},
			wantCode: serializer.CodeParamErr,
		},
		{
			name:     "read and write",
			scopes:   []string{"openid", types.ScopeFilesRead, types.ScopeFilesWrite},
			wantCode: serializer.CodeParamErr,
		},
		{
			name:     "session without OAuth scopes",
			wantCode: serializer.CodeParamErr,
		},
	}
	for _, route := range []struct {
		method string
		path   string
	}{
		{method: http.MethodPut, path: "/api/v4/file/source"},
		{method: http.MethodDelete, path: "/api/v4/file/source/!"},
	} {
		for _, test := range tests {
			t.Run(route.method+"/"+test.name, func(t *testing.T) {
				tokenAuth.scopes = test.scopes
				// Authorized requests reach input validation without mutating files.
				req := httptest.NewRequest(route.method, route.path, strings.NewReader("{"))
				req.Header.Set("Content-Type", "application/json")
				recorder := httptest.NewRecorder()
				router.ServeHTTP(recorder, req)

				require.Equal(t, http.StatusOK, recorder.Code)
				var response struct {
					Code int    `json:"code"`
					Msg  string `json:"msg"`
				}
				require.NoError(t, json.Unmarshal(recorder.Body.Bytes(), &response))
				require.Equal(t, test.wantCode, response.Code, recorder.Body.String())
				if test.requiredScope != "" {
					require.Contains(t, response.Msg, test.requiredScope)
				}
			})
		}
	}
}

type vaultLockDep struct {
	*directLinkScopeDep
	kv cache.Driver
}

func (d *vaultLockDep) KV() cache.Driver { return d.kv }
func (d *vaultLockDep) ForkWithLogger(ctx context.Context, _ logging.Logger) context.Context {
	return context.WithValue(ctx, dependency.DepCtx{}, d)
}

// TestVaultLockAcceptsEmptyBody guards the lock route against requiring a
// password: the web client sends DELETE without a body.
func TestVaultLockAcceptsEmptyBody(t *testing.T) {
	oldMode := gin.Mode()
	oldStore := middleware.Store
	gin.SetMode(gin.TestMode)
	t.Cleanup(func() {
		gin.SetMode(oldMode)
		middleware.Store = oldStore
	})

	encoder, err := hashid.New("vault-lock-test")
	require.NoError(t, err)
	kv := cache.NewMemoStore("", logging.NewConsoleLogger(logging.LevelError))
	router := initMasterRouter(&vaultLockDep{
		directLinkScopeDep: &directLinkScopeDep{tokenAuth: &directLinkScopeTokenAuth{}, encoder: encoder},
		kv:                 kv,
	})

	// directLinkScopeUsers always resolves the caller to user 1.
	key := dbfs.VaultUnlockCachePrefix + "1"
	require.NoError(t, kv.Set(key, 1, dbfs.VaultUnlockTTL))

	recorder := httptest.NewRecorder()
	router.ServeHTTP(recorder, httptest.NewRequest(http.MethodDelete, "/api/v4/user/vault/unlock", nil))

	require.Equal(t, http.StatusOK, recorder.Code)
	var response struct {
		Code int `json:"code"`
	}
	require.NoError(t, json.Unmarshal(recorder.Body.Bytes(), &response))
	require.Zero(t, response.Code, recorder.Body.String())
	_, unlocked := kv.Get(key)
	require.False(t, unlocked, "vault session must be closed")
}
