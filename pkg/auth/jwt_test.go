package auth

import (
	"context"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/cloudreve/Cloudreve/v4/ent"
	"github.com/cloudreve/Cloudreve/v4/inventory"
	"github.com/cloudreve/Cloudreve/v4/pkg/cache"
	"github.com/cloudreve/Cloudreve/v4/pkg/hashid"
	"github.com/cloudreve/Cloudreve/v4/pkg/logging"
	"github.com/cloudreve/Cloudreve/v4/pkg/serializer"
	"github.com/cloudreve/Cloudreve/v4/pkg/setting"
	"github.com/gin-gonic/gin"
	"github.com/gofrs/uuid"
	"github.com/golang-jwt/jwt/v5"
	"github.com/stretchr/testify/require"
)

type stubSettingProvider struct {
	setting.Provider
	tokenAuth *setting.TokenAuth
	siteBasic *setting.SiteBasic
}

func (s *stubSettingProvider) TokenAuth(ctx context.Context) *setting.TokenAuth {
	return s.tokenAuth
}

func (s *stubSettingProvider) SiteBasic(ctx context.Context) *setting.SiteBasic {
	return s.siteBasic
}

type stubUserClient struct {
	inventory.UserClient
	user *ent.User
	err  error
}

func (s *stubUserClient) GetActiveByID(ctx context.Context, id int) (*ent.User, error) {
	if s.err != nil {
		return nil, s.err
	}
	return s.user, nil
}

func newTestTokenAuth(t *testing.T, userClient inventory.UserClient, kv cache.Driver) *tokenAuth {
	t.Helper()
	encoder, err := hashid.New("test-salt")
	if err != nil {
		t.Fatalf("failed to create hashid encoder: %v", err)
	}

	return &tokenAuth{
		idEncoder: encoder,
		s: &stubSettingProvider{
			tokenAuth: &setting.TokenAuth{
				AccessTokenTTL:  time.Hour,
				RefreshTokenTTL: 24 * time.Hour,
			},
			siteBasic: &setting.SiteBasic{ID: "site-id"},
		},
		secret:     []byte("jwt-secret"),
		userClient: userClient,
		l:          logging.NewConsoleLogger(logging.LevelDebug),
		kv:         kv,
	}
}

func TestIssueAndClaimsRoundTrip(t *testing.T) {
	ta := newTestTokenAuth(t, &stubUserClient{}, cache.NewMemoStore("", nil))

	user := &ent.User{ID: 42, Email: "u@example.com", Password: "pw"}
	token, err := ta.Issue(context.Background(), &IssueTokenArgs{User: user})
	if err != nil {
		t.Fatalf("Issue failed: %v", err)
	}

	claims, err := ta.Claims(context.Background(), token.AccessToken)
	if err != nil {
		t.Fatalf("Claims failed: %v", err)
	}
	if claims.TokenType != TokenTypeAccess {
		t.Fatalf("expected access token type, got %q", claims.TokenType)
	}

	uid, err := ta.idEncoder.Decode(claims.Subject, hashid.UserID)
	if err != nil {
		t.Fatalf("failed to decode subject: %v", err)
	}
	if uid != user.ID {
		t.Fatalf("expected uid %d, got %d", user.ID, uid)
	}

	refreshClaims, err := ta.Claims(context.Background(), token.RefreshToken)
	if err != nil {
		t.Fatalf("Claims on refresh token failed: %v", err)
	}
	if refreshClaims.TokenType != TokenTypeRefresh {
		t.Fatalf("expected refresh token type, got %q", refreshClaims.TokenType)
	}
	if refreshClaims.RootTokenID == nil {
		t.Fatal("refresh token missing RootTokenID")
	}
}

func TestClaimsRejectsTamperedToken(t *testing.T) {
	ta := newTestTokenAuth(t, &stubUserClient{}, cache.NewMemoStore("", nil))

	if _, err := ta.Claims(context.Background(), "not.a.jwt"); err == nil {
		t.Fatal("expected error for malformed token")
	}

	// Sign with a different secret must fail verification.
	other := newTestTokenAuth(t, &stubUserClient{}, cache.NewMemoStore("", nil))
	other.secret = []byte("other-secret")
	token, err := other.Issue(context.Background(), &IssueTokenArgs{User: &ent.User{ID: 1}})
	if err != nil {
		t.Fatalf("Issue failed: %v", err)
	}
	if _, err := ta.Claims(context.Background(), token.AccessToken); err == nil {
		t.Fatal("expected signature mismatch error")
	}
}

func TestRefreshRotatesTokenPair(t *testing.T) {
	user := &ent.User{ID: 7, Email: "r@example.com", Password: "pw"}
	kv := cache.NewMemoStore("", nil)
	ta := newTestTokenAuth(t, &stubUserClient{user: user}, kv)

	token, err := ta.Issue(context.Background(), &IssueTokenArgs{User: user})
	if err != nil {
		t.Fatalf("Issue failed: %v", err)
	}

	refreshed, err := ta.Refresh(context.Background(), token.RefreshToken)
	if err != nil {
		t.Fatalf("Refresh failed: %v", err)
	}
	if refreshed.AccessToken == "" || refreshed.RefreshToken == "" {
		t.Fatal("refresh returned empty token pair")
	}
}

func TestRefreshRejectsAccessToken(t *testing.T) {
	user := &ent.User{ID: 7, Email: "r@example.com", Password: "pw"}
	ta := newTestTokenAuth(t, &stubUserClient{user: user}, cache.NewMemoStore("", nil))

	token, err := ta.Issue(context.Background(), &IssueTokenArgs{User: user})
	if err != nil {
		t.Fatalf("Issue failed: %v", err)
	}

	if _, err := ta.Refresh(context.Background(), token.AccessToken); err != ErrInvalidRefreshToken {
		t.Fatalf("expected ErrInvalidRefreshToken, got %v", err)
	}
}

func TestRefreshRejectsRevokedRootToken(t *testing.T) {
	user := &ent.User{ID: 7, Email: "r@example.com", Password: "pw"}
	kv := cache.NewMemoStore("", nil)
	ta := newTestTokenAuth(t, &stubUserClient{user: user}, kv)

	token, err := ta.Issue(context.Background(), &IssueTokenArgs{User: user})
	if err != nil {
		t.Fatalf("Issue failed: %v", err)
	}

	claims, err := ta.Claims(context.Background(), token.RefreshToken)
	if err != nil {
		t.Fatalf("Claims failed: %v", err)
	}
	kv.Set(RevokeTokenPrefix+claims.RootTokenID.String(), true, 0)

	if _, err := ta.Refresh(context.Background(), token.RefreshToken); err != ErrInvalidRefreshToken {
		t.Fatalf("expected ErrInvalidRefreshToken for revoked root, got %v", err)
	}
}

func TestRefreshRejectsChangedUserState(t *testing.T) {
	user := &ent.User{ID: 7, Email: "r@example.com", Password: "pw"}
	kv := cache.NewMemoStore("", nil)
	ta := newTestTokenAuth(t, &stubUserClient{user: user}, kv)

	token, err := ta.Issue(context.Background(), &IssueTokenArgs{User: user})
	if err != nil {
		t.Fatalf("Issue failed: %v", err)
	}

	// Password change invalidates the state hash in the refresh token.
	changed := &ent.User{ID: 7, Email: "r@example.com", Password: "new-pw"}
	ta.userClient = &stubUserClient{user: changed}

	if _, err := ta.Refresh(context.Background(), token.RefreshToken); err != ErrInvalidRefreshToken {
		t.Fatalf("expected ErrInvalidRefreshToken after password change, got %v", err)
	}
}

func TestRevocableAccessToken(t *testing.T) {
	gin.SetMode(gin.TestMode)
	user := &ent.User{ID: 7, Email: "r@example.com", Password: "pw"}
	kv := cache.NewMemoStore("", nil)
	ta := newTestTokenAuth(t, &stubUserClient{user: user}, kv)

	token, err := ta.Issue(context.Background(), &IssueTokenArgs{
		User:              user,
		Revocable:         true,
		AccessTTLOverride: 30 * 24 * time.Hour,
	})
	if err != nil {
		t.Fatalf("Issue failed: %v", err)
	}
	if token.AccessExpires.Before(time.Now().Add(29 * 24 * time.Hour)) {
		t.Fatal("expected the access token to last about 30 days")
	}

	verify := func() error {
		c, _ := gin.CreateTestContext(httptest.NewRecorder())
		c.Request = httptest.NewRequest(http.MethodGet, "/", nil)
		c.Request.Header.Set(AuthorizationHeader, TokenHeaderPrefix+token.AccessToken)
		_, err := ta.VerifyAndRetrieveUser(c)
		return err
	}
	if err := verify(); err != nil {
		t.Fatalf("fresh token rejected: %v", err)
	}

	claims, err := ta.Claims(context.Background(), token.AccessToken)
	if err != nil || claims.RootTokenID == nil || len(claims.StateHash) == 0 {
		t.Fatalf("revocable access token missing root id or state hash: %+v %v", claims, err)
	}
	kv.Set(RevokeTokenPrefix+claims.RootTokenID.String(), true, 0)
	if err := verify(); err == nil {
		t.Fatal("revoked token was accepted")
	}

	kv.Delete(RevokeTokenPrefix, claims.RootTokenID.String())
	ta.userClient = &stubUserClient{user: &ent.User{ID: 7, Email: "r@example.com", Password: "new-pw"}}
	if err := verify(); err == nil {
		t.Fatal("token was accepted after a password change")
	}
}

func TestAgentTokenGating(t *testing.T) {
	gin.SetMode(gin.TestMode)
	user := &ent.User{ID: 7, Email: "r@example.com", Password: "pw"}
	kv := cache.NewMemoStore("", nil)
	ta := newTestTokenAuth(t, &stubUserClient{user: user}, kv)

	rootID, err := uuid.NewV4()
	if err != nil {
		t.Fatalf("uuid: %v", err)
	}
	token, err := ta.Issue(context.Background(), &IssueTokenArgs{
		User:              user,
		RootTokenID:       &rootID,
		Revocable:         true,
		AccessTTLOverride: 30 * 24 * time.Hour,
		Agent:             true,
	})
	if err != nil {
		t.Fatalf("Issue failed: %v", err)
	}

	verify := func(path string) error {
		c, _ := gin.CreateTestContext(httptest.NewRecorder())
		c.Request = httptest.NewRequest(http.MethodPost, path, nil)
		c.Request.Header.Set(AuthorizationHeader, TokenHeaderPrefix+token.AccessToken)
		_, err := ta.VerifyAndRetrieveUser(c)
		return err
	}

	// Agent tokens are refused on any route but the MCP endpoint, with or
	// without a record.
	if err := verify("/api/v4/user/me"); err == nil {
		t.Fatal("agent token accepted on a REST route")
	}
	if err := verify("/api/v4/mcp"); err == nil {
		t.Fatal("agent token accepted without a record")
	}

	// With a live record the MCP endpoint accepts it.
	if err := SaveAgentTokens(kv, user.ID, []AgentTokenMeta{{
		ID:      rootID.String(),
		Created: time.Now(),
		Expires: time.Now().Add(time.Hour),
	}}); err != nil {
		t.Fatalf("SaveAgentTokens failed: %v", err)
	}
	if err := verify("/api/v4/mcp"); err != nil {
		t.Fatalf("agent token rejected on the MCP endpoint: %v", err)
	}

	// An expired record cuts the token off immediately.
	if err := SaveAgentTokens(kv, user.ID, []AgentTokenMeta{{
		ID:      rootID.String(),
		Created: time.Now().Add(-2 * time.Hour),
		Expires: time.Now().Add(-time.Hour),
	}}); err != nil {
		t.Fatalf("SaveAgentTokens failed: %v", err)
	}
	if err := verify("/api/v4/mcp"); err == nil {
		t.Fatal("expired agent token was accepted")
	}

	// A zero Expires means the token never expires.
	if err := SaveAgentTokens(kv, user.ID, []AgentTokenMeta{{
		ID:      rootID.String(),
		Created: time.Now(),
	}}); err != nil {
		t.Fatalf("SaveAgentTokens failed: %v", err)
	}
	if err := verify("/api/v4/mcp"); err != nil {
		t.Fatalf("never-expiring agent token rejected: %v", err)
	}
}

func TestValidateScopes(t *testing.T) {
	if !ValidateScopes([]string{"a", "b"}, []string{"a", "b", "c"}) {
		t.Fatal("subset should validate")
	}
	if ValidateScopes([]string{"a", "z"}, []string{"a", "b"}) {
		t.Fatal("superset scope should be rejected")
	}
	if !ValidateScopes(nil, []string{"a"}) {
		t.Fatal("empty request should validate")
	}
}

func TestUndecodableTokenSubjectContinuesAsAnonymous(t *testing.T) {
	encoder, err := hashid.New("undecodable-subject-test")
	require.NoError(t, err)
	secret := []byte("undecodable-subject-test-secret")
	tokenAuth := NewTokenAuth(encoder, nil, secret, nil, logging.NewConsoleLogger(logging.LevelError), nil, nil)

	c, _ := gin.CreateTestContext(httptest.NewRecorder())
	c.Request = httptest.NewRequest(http.MethodGet, "/api/v4/site/config/basic", nil)
	token, err := jwt.NewWithClaims(jwt.SigningMethodHS256, Claims{
		TokenType: TokenTypeAccess,
		RegisteredClaims: jwt.RegisteredClaims{
			Subject: hashid.EncodeFileID(encoder, 1), ExpiresAt: jwt.NewNumericDate(time.Now().Add(time.Hour)),
		},
	}).SignedString(secret)
	require.NoError(t, err)
	c.Request.Header.Set(AuthorizationHeader, TokenHeaderPrefix+token)

	_, err = tokenAuth.VerifyAndRetrieveUser(c)
	require.NoError(t, err)
	require.Zero(t, inventory.UserIDFromContext(c))
}

func TestFirstPartyRequiresVerifiedAccessToken(t *testing.T) {
	oldMode := gin.Mode()
	gin.SetMode(gin.TestMode)
	t.Cleanup(func() { gin.SetMode(oldMode) })

	encoder, err := hashid.New("first-party-auth-test")
	require.NoError(t, err)
	secret := []byte("first-party-auth-test-secret")
	tokenAuth := NewTokenAuth(encoder, nil, secret, nil, logging.NewConsoleLogger(logging.LevelError), nil, nil)

	for _, test := range []struct {
		name        string
		clientID    string
		tokenType   TokenType
		signingKey  []byte
		subject     string
		expires     time.Time
		allowed     bool
		verifyError bool
	}{
		{
			name: "first-party access", tokenType: TokenTypeAccess, signingKey: secret,
			subject: hashid.EncodeUserID(encoder, 1), expires: time.Now().Add(time.Hour), allowed: true,
		},
		{
			name: "OAuth access without scopes", tokenType: TokenTypeAccess, signingKey: secret,
			subject: hashid.EncodeUserID(encoder, 1), expires: time.Now().Add(time.Hour), clientID: "oauth-client",
		},
		{
			name: "invalid signature", tokenType: TokenTypeAccess, signingKey: []byte("wrong-secret"),
			subject: hashid.EncodeUserID(encoder, 1), expires: time.Now().Add(time.Hour),
		},
		{
			name: "expired access", tokenType: TokenTypeAccess, signingKey: secret,
			subject: hashid.EncodeUserID(encoder, 1), expires: time.Now().Add(-time.Hour),
		},
		{
			name: "refresh token", tokenType: TokenTypeRefresh, signingKey: secret,
			subject: hashid.EncodeUserID(encoder, 1), expires: time.Now().Add(time.Hour), verifyError: true,
		},
		{
			name: "invalid user ID", tokenType: TokenTypeAccess, signingKey: secret,
			subject: hashid.EncodeFileID(encoder, 1), expires: time.Now().Add(time.Hour),
		},
	} {
		t.Run(test.name, func(t *testing.T) {
			c, engine := gin.CreateTestContext(httptest.NewRecorder())
			engine.ContextWithFallback = true
			c.Request = httptest.NewRequest(http.MethodPost, "/", nil)
			token, err := jwt.NewWithClaims(jwt.SigningMethodHS256, Claims{
				TokenType: test.tokenType,
				ClientID:  test.clientID,
				RegisteredClaims: jwt.RegisteredClaims{
					Subject: test.subject, ExpiresAt: jwt.NewNumericDate(test.expires),
				},
			}).SignedString(test.signingKey)
			require.NoError(t, err)
			c.Request.Header.Set(AuthorizationHeader, TokenHeaderPrefix+token)

			_, err = tokenAuth.VerifyAndRetrieveUser(c)
			if test.verifyError {
				require.Error(t, err)
			} else {
				require.NoError(t, err)
			}
			err = CheckFirstParty(c)
			if test.allowed {
				require.NoError(t, err)
				require.Equal(t, 1, inventory.UserIDFromContext(c))
			} else {
				var appErr serializer.AppError
				require.ErrorAs(t, err, &appErr)
				require.Equal(t, serializer.CodeNoPermissionErr, appErr.Code)
			}
		})
	}
}
