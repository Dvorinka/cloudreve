package mcp

import (
	"context"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/cloudreve/Cloudreve/v4/ent"
	"github.com/cloudreve/Cloudreve/v4/inventory/types"
	"github.com/cloudreve/Cloudreve/v4/pkg/filemanager/fs"
	"github.com/cloudreve/Cloudreve/v4/pkg/serializer"
	"github.com/stretchr/testify/require"
)

func TestParseURI(t *testing.T) {
	t.Parallel()

	uri, err := parseURI("")
	require.NoError(t, err)
	require.Equal(t, "cloudreve://my", uri.String())

	uri, err = parseURI("Documents/a.txt")
	require.NoError(t, err)
	require.Equal(t, "cloudreve://my/Documents/a.txt", uri.String())

	uri, err = parseURI("cloudreve://trash")
	require.NoError(t, err)
	require.Equal(t, "cloudreve://trash", uri.String())

	_, err = parseURI("https://example.com/a")
	require.Error(t, err)
}

func TestSearchURI(t *testing.T) {
	t.Parallel()

	uri, err := searchURI("cloudreve://my/Docs", "Report", "file")
	require.NoError(t, err)
	require.Equal(t, "cloudreve://my/Docs", uri.U.Scheme+"://"+uri.U.Host+uri.U.Path)
	require.Equal(t, "Report", uri.U.Query().Get("name"))
	require.Equal(t, "file", uri.U.Query().Get("type"))

	_, err = searchURI("", "", "")
	require.Error(t, err)
	_, err = searchURI("", "a", "symlink")
	require.Error(t, err)
}

func TestPrincipalAllow(t *testing.T) {
	t.Parallel()

	open := Principal{}
	require.NoError(t, open.allow(types.ScopeFilesWrite))

	reader := Principal{Scoped: true, Scopes: []string{types.ScopeFilesRead}}
	require.NoError(t, reader.allow(types.ScopeFilesRead))
	require.Error(t, reader.allow(types.ScopeFilesWrite))

	writer := Principal{Scoped: true, Scopes: []string{types.ScopeFilesWrite}}
	require.NoError(t, writer.allow(types.ScopeFilesRead))
	require.NoError(t, writer.allow(types.ScopeFilesWrite))
}

func TestPrincipalAllowURI(t *testing.T) {
	t.Parallel()

	roots := parseRoots([]string{"cloudreve://my/Documents", "cloudreve://my/Photos"})
	p := Principal{Roots: roots}
	uri := func(raw string) *fs.URI {
		u, err := fs.NewUriFromString(raw)
		require.NoError(t, err)
		return u
	}

	require.NoError(t, p.allowURI("u1", uri("cloudreve://my/Documents")))
	require.NoError(t, p.allowURI("u1", uri("cloudreve://my/Documents/a.txt")))
	require.NoError(t, p.allowURI("u1", uri("cloudreve://my/Photos/x/y")))
	require.Error(t, p.allowURI("u1", uri("cloudreve://my")))
	require.Error(t, p.allowURI("u1", uri("cloudreve://my/Documents2/x")))
	require.Error(t, p.allowURI("u1", uri("cloudreve://trash/x")))
	require.Error(t, p.allowURI("u1", uri("cloudreve://my/ok"), uri("cloudreve://my/nope")))

	open := Principal{}
	require.NoError(t, open.allowURI("u1", uri("cloudreve://my/anything")))
}

func TestHandlerRequiresBearerToken(t *testing.T) {
	t.Parallel()

	srv := httptest.NewServer(NewHandler(staticAuth{}, listingStore{}))
	t.Cleanup(srv.Close)

	res, err := http.Post(srv.URL, "application/json", strings.NewReader(`{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"test","version":"0"}}}`))
	require.NoError(t, err)
	defer res.Body.Close()
	require.Equal(t, http.StatusUnauthorized, res.StatusCode)
	require.Contains(t, res.Header.Get("WWW-Authenticate"), "Bearer")
}

func TestHandlerListFiles(t *testing.T) {
	t.Parallel()

	srv := httptest.NewServer(NewHandler(staticAuth{}, listingStore{}))
	t.Cleanup(srv.Close)

	body := `{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"list_files","arguments":{"uri":"cloudreve://my"}}}`
	req, err := http.NewRequest(http.MethodPost, srv.URL, strings.NewReader(body))
	require.NoError(t, err)
	req.Header.Set("Authorization", "Bearer test")
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "application/json, text/event-stream")

	res, err := http.DefaultClient.Do(req)
	require.NoError(t, err)
	defer res.Body.Close()
	payload, err := io.ReadAll(res.Body)
	require.NoError(t, err)
	require.Equal(t, http.StatusOK, res.StatusCode, string(payload))
	require.Contains(t, string(payload), "notes.txt")
	require.Contains(t, string(payload), "cloudreve://my/notes.txt")
}

func TestHandlerRejectsMissingScope(t *testing.T) {
	t.Parallel()

	store := &recordingStore{}
	srv := httptest.NewServer(NewHandler(scopedAuth{}, store))
	t.Cleanup(srv.Close)

	body := `{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"delete_files","arguments":{"uris":["cloudreve://my/notes.txt"]}}}`
	req, err := http.NewRequest(http.MethodPost, srv.URL, strings.NewReader(body))
	require.NoError(t, err)
	req.Header.Set("Authorization", "Bearer test")
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "application/json, text/event-stream")

	res, err := http.DefaultClient.Do(req)
	require.NoError(t, err)
	defer res.Body.Close()
	payload, err := io.ReadAll(res.Body)
	require.NoError(t, err)
	require.Equal(t, http.StatusOK, res.StatusCode, string(payload))
	require.Contains(t, string(payload), "insufficient scope")
	require.False(t, store.deleted)
}

type staticAuth struct{}

func (staticAuth) Authenticate(r *http.Request) (Principal, error) {
	if r.Header.Get("Authorization") != "Bearer test" {
		return Principal{}, errUnauthorized
	}
	return Principal{User: &ent.User{ID: 1, Email: "ada@example.com", Nick: "Ada"}}, nil
}

type scopedAuth struct{}

func (scopedAuth) Authenticate(r *http.Request) (Principal, error) {
	if r.Header.Get("Authorization") != "Bearer test" {
		return Principal{}, errUnauthorized
	}
	return Principal{
		User:   &ent.User{ID: 1, Email: "ada@example.com"},
		Scoped: true,
		Scopes: []string{types.ScopeFilesRead},
	}, nil
}

type stubStore struct{}

func (stubStore) WhoAmI(context.Context, Principal) (userInfo, error) {
	return userInfo{}, errUnauthorized
}
func (stubStore) Quota(context.Context, Principal) (quotaInfo, error) {
	return quotaInfo{}, errUnauthorized
}
func (stubStore) List(context.Context, Principal, listInput) (listOutput, error) {
	return listOutput{}, errUnauthorized
}
func (stubStore) Get(context.Context, Principal, string) (fileInfo, error) {
	return fileInfo{}, errUnauthorized
}
func (stubStore) Search(context.Context, Principal, searchInput) (listOutput, error) {
	return listOutput{}, errUnauthorized
}
func (stubStore) SearchFullText(context.Context, Principal, fullTextInput) (fullTextOutput, error) {
	return fullTextOutput{}, errUnauthorized
}
func (stubStore) Create(context.Context, Principal, string, bool) (fileInfo, error) {
	return fileInfo{}, errUnauthorized
}
func (stubStore) WriteText(context.Context, Principal, string, string, string) (fileInfo, error) {
	return fileInfo{}, errUnauthorized
}
func (stubStore) UploadFile(context.Context, Principal, uploadInput) (fileInfo, error) {
	return fileInfo{}, errUnauthorized
}
func (stubStore) ReadText(context.Context, Principal, string) (textOutput, error) {
	return textOutput{}, errUnauthorized
}
func (stubStore) DownloadFile(context.Context, Principal, string) (binaryOutput, error) {
	return binaryOutput{}, errUnauthorized
}
func (stubStore) ListVersions(context.Context, Principal, string) (versionList, error) {
	return versionList{}, errUnauthorized
}
func (stubStore) PromoteVersion(context.Context, Principal, string, string) error {
	return errUnauthorized
}
func (stubStore) DeleteVersion(context.Context, Principal, string, string) error {
	return errUnauthorized
}
func (stubStore) Rename(context.Context, Principal, string, string) (fileInfo, error) {
	return fileInfo{}, errUnauthorized
}
func (stubStore) Transfer(context.Context, Principal, []string, string, bool) error {
	return errUnauthorized
}
func (stubStore) Delete(context.Context, Principal, []string, bool) error {
	return errUnauthorized
}
func (stubStore) Restore(context.Context, Principal, []string) error { return errUnauthorized }
func (stubStore) EmptyTrash(context.Context, Principal) error        { return errUnauthorized }
func (stubStore) DownloadURL(context.Context, Principal, string) (downloadInfo, error) {
	return downloadInfo{}, errUnauthorized
}
func (stubStore) CreateShare(context.Context, Principal, shareInput) (shareInfo, error) {
	return shareInfo{}, errUnauthorized
}
func (stubStore) ListShares(context.Context, Principal, pageInput) (shareList, error) {
	return shareList{}, errUnauthorized
}
func (stubStore) DeleteShares(context.Context, Principal, []string) error {
	return errUnauthorized
}

type listingStore struct{ stubStore }

func (listingStore) List(context.Context, Principal, listInput) (listOutput, error) {
	return listOutput{
		Files: []fileInfo{{
			URI:  "cloudreve://my/notes.txt",
			Name: "notes.txt",
			Type: "file",
			Size: 12,
		}},
		Pagination: pageInfo{PageSize: 50},
	}, nil
}

type recordingStore struct {
	stubStore
	deleted bool
}

func (s *recordingStore) Delete(context.Context, Principal, []string, bool) error {
	s.deleted = true
	return nil
}

type preconditionStore struct {
	stubStore
	expected string
	uri      string
	content  string
	err      error
}

func (s *preconditionStore) WriteText(_ context.Context, _ Principal, uri, content, expected string) (fileInfo, error) {
	s.uri = uri
	s.content = content
	s.expected = expected
	if s.err != nil {
		return fileInfo{}, s.err
	}
	return fileInfo{URI: uri, Name: "notes.txt", Type: "file", Entity: "entity-2"}, nil
}

func (s *preconditionStore) ListVersions(context.Context, Principal, string) (versionList, error) {
	return versionList{
		File: fileInfo{URI: "cloudreve://my/notes.txt", Name: "notes.txt", Type: "file", Entity: "v2"},
		Versions: []versionInfo{
			{ID: "v2", Type: "version", Size: 12, Current: true},
			{ID: "v1", Type: "version", Size: 8},
		},
	}, nil
}

func (s *preconditionStore) DownloadFile(context.Context, Principal, string) (binaryOutput, error) {
	return binaryOutput{
		File:          fileInfo{URI: "cloudreve://my/notes.txt", Entity: "v1"},
		ContentBase64: "aGVsbG8=",
		Encoding:      "base64",
	}, nil
}

func (s *preconditionStore) DeleteVersion(_ context.Context, _ Principal, uri, version string) error {
	s.uri = uri
	s.expected = version
	return nil
}

func (s *preconditionStore) UploadFile(_ context.Context, _ Principal, in uploadInput) (fileInfo, error) {
	s.uri = in.URI
	s.expected = in.ExpectedEntity
	s.content = in.ContentBase64
	return fileInfo{URI: in.URI, Name: "logo.png", Type: "file", Entity: "entity-3"}, nil
}

func callTool(t *testing.T, srvURL, name, arguments string) (int, string) {
	t.Helper()
	body := `{"jsonrpc":"2.0","id":9,"method":"tools/call","params":{"name":"` + name + `","arguments":` + arguments + `}}`
	req, err := http.NewRequest(http.MethodPost, srvURL, strings.NewReader(body))
	require.NoError(t, err)
	req.Header.Set("Authorization", "Bearer test")
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "application/json, text/event-stream")

	res, err := http.DefaultClient.Do(req)
	require.NoError(t, err)
	defer res.Body.Close()
	payload, err := io.ReadAll(res.Body)
	require.NoError(t, err)
	return res.StatusCode, string(payload)
}

func TestWriteTextPassesExpectedEntity(t *testing.T) {
	t.Parallel()

	store := &preconditionStore{}
	srv := httptest.NewServer(NewHandler(staticAuth{}, store))
	t.Cleanup(srv.Close)

	status, payload := callTool(t, srv.URL, "write_text", `{"uri":"cloudreve://my/notes.txt","content":"updated","expected_entity":"entity-1"}`)
	require.Equal(t, http.StatusOK, status, payload)
	require.Equal(t, "cloudreve://my/notes.txt", store.uri)
	require.Equal(t, "updated", store.content)
	require.Equal(t, "entity-1", store.expected)
	require.Contains(t, payload, "entity-2")
}

func TestUploadFilePassesBytesAndPrecondition(t *testing.T) {
	t.Parallel()

	store := &preconditionStore{}
	srv := httptest.NewServer(NewHandler(staticAuth{}, store))
	t.Cleanup(srv.Close)

	status, payload := callTool(
		t,
		srv.URL,
		"upload_file",
		`{"uri":"cloudreve://my/logo.png","content_base64":"aGVsbG8=","mime_type":"image/png","expected_entity":"entity-1"}`,
	)
	require.Equal(t, http.StatusOK, status, payload)
	require.Equal(t, "cloudreve://my/logo.png", store.uri)
	require.Equal(t, "aGVsbG8=", store.content)
	require.Equal(t, "entity-1", store.expected)
	require.Contains(t, payload, "entity-3")
}

func TestWriteTextVersionConflictIsActionable(t *testing.T) {
	t.Parallel()

	store := &preconditionStore{err: serializer.NewError(serializer.CodeStaleVersion, "File is updated during your edit", nil)}
	srv := httptest.NewServer(NewHandler(staticAuth{}, store))
	t.Cleanup(srv.Close)

	status, payload := callTool(t, srv.URL, "write_text", `{"uri":"cloudreve://my/notes.txt","content":"updated","expected_entity":"stale"}`)
	require.Equal(t, http.StatusOK, status, payload)
	require.Contains(t, payload, "version conflict")
	require.Contains(t, payload, "get_file")
	require.Contains(t, payload, "expected_entity")
}

func TestExplainErrorMapsLockConflict(t *testing.T) {
	t.Parallel()

	err := explainError(serializer.NewError(serializer.CodeLockConflict, "Lock conflict", nil))
	require.ErrorContains(t, err, "locked by another editor")
	require.Nil(t, explainError(nil))
}

func TestVersionHistoryAndDownloadTools(t *testing.T) {
	t.Parallel()

	store := &preconditionStore{}
	srv := httptest.NewServer(NewHandler(staticAuth{}, store))
	t.Cleanup(srv.Close)

	status, payload := callTool(t, srv.URL, "list_versions", `{"uri":"cloudreve://my/notes.txt"}`)
	require.Equal(t, http.StatusOK, status, payload)
	require.Contains(t, payload, `"current":true`)
	require.Contains(t, payload, `"id":"v1"`)

	status, payload = callTool(t, srv.URL, "download_file", `{"uri":"cloudreve://my/notes.txt"}`)
	require.Equal(t, http.StatusOK, status, payload)
	require.Contains(t, payload, "aGVsbG8=")
	require.Contains(t, payload, `"encoding":"base64"`)

	status, payload = callTool(t, srv.URL, "delete_version", `{"uri":"cloudreve://my/notes.txt","version":"v0-old"}`)
	require.Equal(t, http.StatusOK, status, payload)
	require.Contains(t, payload, `"ok":true`)
	require.Equal(t, "v0-old", store.expected)
}

func TestReadScopedTokenRejectsWriteTools(t *testing.T) {
	t.Parallel()

	srv := httptest.NewServer(NewHandler(scopedAuth{}, &recordingStore{}))
	t.Cleanup(srv.Close)

	for _, tc := range []struct {
		name string
		args string
	}{
		{"upload_file", `{"uri":"cloudreve://my/notes.txt","content_base64":"aGk="}`},
		{"promote_version", `{"uri":"cloudreve://my/notes.txt","version":"v1"}`},
		{"delete_version", `{"uri":"cloudreve://my/notes.txt","version":"v1"}`},
		{"write_text", `{"uri":"cloudreve://my/notes.txt","content":"x","expected_entity":"e"}`},
	} {
		status, payload := callTool(t, srv.URL, tc.name, tc.args)
		require.Equal(t, http.StatusOK, status, payload)
		require.Contains(t, payload, "insufficient scope", tc.name)
	}
}
