package webdav

import (
	"context"
	"errors"
	"net/http"
	"testing"

	"github.com/cloudreve/Cloudreve/v4/ent"
	"github.com/cloudreve/Cloudreve/v4/inventory/types"
	"github.com/cloudreve/Cloudreve/v4/pkg/boolset"
	"github.com/cloudreve/Cloudreve/v4/pkg/filemanager/fs"
)

type copyMoveOperationsStub struct {
	calls         []string
	files         map[string]string
	moveErr       error
	deleteErr     error
	failRename    func(from, to string) error
	moveIsCopy    bool
	translateHits int
}

func newCopyMoveStub(files map[string]string) *copyMoveOperationsStub {
	return &copyMoveOperationsStub{files: files}
}

func (s *copyMoveOperationsStub) Delete(_ context.Context, paths []*fs.URI, _ ...fs.Option) error {
	s.calls = append(s.calls, "delete")
	if s.deleteErr != nil {
		return s.deleteErr
	}
	for _, path := range paths {
		delete(s.files, path.String())
	}
	return nil
}

func (s *copyMoveOperationsStub) MoveOrCopy(_ context.Context, src []*fs.URI, dst *fs.URI, isCopy bool) error {
	s.calls = append(s.calls, "move")
	s.moveIsCopy = isCopy
	if s.moveErr != nil {
		return s.moveErr
	}
	for _, source := range src {
		data, ok := s.files[source.String()]
		if !ok {
			return &ent.NotFoundError{}
		}
		target := dst.Join(source.Name())
		if _, exists := s.files[target.String()]; exists {
			return fs.ErrFileExisted
		}
		s.files[target.String()] = data
		if !isCopy {
			delete(s.files, source.String())
		}
	}
	return nil
}

func (s *copyMoveOperationsStub) Rename(_ context.Context, path *fs.URI, newName string) (fs.File, error) {
	s.calls = append(s.calls, "rename")
	data, ok := s.files[path.String()]
	if !ok {
		return nil, &ent.NotFoundError{}
	}
	target := path.DirUri().Join(newName)
	if s.failRename != nil {
		if err := s.failRename(path.String(), target.String()); err != nil {
			return nil, err
		}
	}
	if _, exists := s.files[target.String()]; exists {
		return nil, fs.ErrFileExisted
	}
	delete(s.files, path.String())
	s.files[target.String()] = data
	return nil, nil
}

func (s *copyMoveOperationsStub) SharedAddressTranslation(_ context.Context, path *fs.URI, _ ...fs.Option) (fs.File, *fs.URI, error) {
	s.translateHits++
	if _, ok := s.files[path.String()]; ok {
		return nil, path, nil
	}
	return nil, nil, &ent.NotFoundError{}
}

func TestParseOverwrite(t *testing.T) {
	tests := []struct {
		value string
		want  bool
		err   bool
	}{
		{value: "", want: true},
		{value: "T", want: true},
		{value: "F", want: false},
		{value: "true", err: true},
	}

	for _, test := range tests {
		t.Run(test.value, func(t *testing.T) {
			got, err := parseOverwrite(test.value)
			if (err != nil) != test.err {
				t.Fatalf("unexpected error: %v", err)
			}
			if got != test.want {
				t.Fatalf("unexpected overwrite value: %v", got)
			}
		})
	}
}

func TestPerformCopyMove(t *testing.T) {
	src := mustWebDAVTestURI(t, "cloudreve://my/a/input.txt")
	dst := mustWebDAVTestURI(t, "cloudreve://my/b/result.txt")
	dstFolder := dst.DirUri()

	t.Run("overwrite disabled", func(t *testing.T) {
		operations := newCopyMoveStub(map[string]string{
			src.String(): "source",
			dst.String(): "old",
		})
		status, err := performCopyMove(context.Background(), operations, src, dst, dstFolder, false, false, true, "u1")
		if status != http.StatusPreconditionFailed || !errors.Is(err, errDestinationExists) {
			t.Fatalf("unexpected result: status=%d err=%v", status, err)
		}
		if len(operations.calls) != 0 {
			t.Fatalf("unexpected operations: %v", operations.calls)
		}
	})

	t.Run("overwrite move preserves unrelated intermediate name", func(t *testing.T) {
		operations := newCopyMoveStub(map[string]string{
			src.String():                 "source",
			dst.String():                 "old",
			"cloudreve://my/b/input.txt": "unrelated",
		})
		status, err := performCopyMove(context.Background(), operations, src, dst, dstFolder, false, true, true, "u1")
		if err != nil || status != http.StatusNoContent {
			t.Fatalf("unexpected result: status=%d err=%v", status, err)
		}
		if operations.files[dst.String()] != "source" {
			t.Fatalf("destination not replaced: %v", operations.files)
		}
		if operations.files["cloudreve://my/b/input.txt"] != "unrelated" {
			t.Fatalf("unrelated intermediate was disturbed: %v", operations.files)
		}
		if _, ok := operations.files[src.String()]; ok {
			t.Fatalf("source still present after move: %v", operations.files)
		}
		if len(operations.files) != 2 {
			t.Fatalf("unexpected leftover temporary files: %v", operations.files)
		}
		if operations.moveIsCopy {
			t.Fatal("move was executed as copy")
		}
	})

	t.Run("new copy keeps source", func(t *testing.T) {
		operations := newCopyMoveStub(map[string]string{src.String(): "source"})
		status, err := performCopyMove(context.Background(), operations, src, dst, dstFolder, true, true, false, "u1")
		if err != nil || status != http.StatusCreated {
			t.Fatalf("unexpected result: status=%d err=%v", status, err)
		}
		if operations.files[dst.String()] != "source" || operations.files[src.String()] != "source" {
			t.Fatalf("copy or source missing: %v", operations.files)
		}
		if !operations.moveIsCopy {
			t.Fatal("copy was executed as move")
		}
	})

	t.Run("rename failure restores destination and source", func(t *testing.T) {
		operations := newCopyMoveStub(map[string]string{
			src.String(): "source",
			dst.String(): "old",
		})
		failed := false
		operations.failRename = func(_, to string) error {
			if !failed && to == dst.String() {
				failed = true
				return errors.New("injected rename failure")
			}
			return nil
		}
		status, err := performCopyMove(context.Background(), operations, src, dst, dstFolder, false, true, true, "u1")
		if err == nil || status == http.StatusNoContent || status == http.StatusCreated {
			t.Fatalf("expected failure, got status=%d err=%v", status, err)
		}
		if operations.files[dst.String()] != "old" {
			t.Fatalf("original destination not restored: %v", operations.files)
		}
		if operations.files[src.String()] != "source" {
			t.Fatalf("source not restored: %v", operations.files)
		}
		if len(operations.files) != 2 {
			t.Fatalf("unexpected leftover temporary files: %v", operations.files)
		}
	})

	t.Run("move failure after backup restores destination", func(t *testing.T) {
		operations := newCopyMoveStub(map[string]string{
			src.String(): "source",
			dst.String(): "old",
		})
		operations.moveErr = errors.New("injected move failure")
		status, err := performCopyMove(context.Background(), operations, src, dst, dstFolder, false, true, true, "u1")
		if err == nil || status == http.StatusNoContent {
			t.Fatalf("expected failure, got status=%d err=%v", status, err)
		}
		if operations.files[dst.String()] != "old" || operations.files[src.String()] != "source" {
			t.Fatalf("original state not restored: %v", operations.files)
		}
		if len(operations.files) != 2 {
			t.Fatalf("unexpected leftover temporary files: %v", operations.files)
		}
	})

	t.Run("same-name move", func(t *testing.T) {
		sameSrc := mustWebDAVTestURI(t, "cloudreve://my/a/source.txt")
		sameDst := mustWebDAVTestURI(t, "cloudreve://my/b/source.txt")
		operations := newCopyMoveStub(map[string]string{
			sameSrc.String(): "source",
			sameDst.String(): "old",
		})
		status, err := performCopyMove(context.Background(), operations, sameSrc, sameDst, sameDst.DirUri(), false, true, true, "u1")
		if err != nil || status != http.StatusNoContent {
			t.Fatalf("unexpected result: status=%d err=%v", status, err)
		}
		if operations.files[sameDst.String()] != "source" {
			t.Fatalf("destination not replaced: %v", operations.files)
		}
		if len(operations.files) != 1 {
			t.Fatalf("unexpected leftover files: %v", operations.files)
		}
	})
}

func TestStripPrefixContainment(t *testing.T) {
	user := &ent.User{}
	user.Edges.DavAccounts = []*ent.DavAccount{{URI: "cloudreve://my/mount"}}

	t.Run("normal child path", func(t *testing.T) {
		rel, uri, status, err := stripPrefix("/dav/sub/file.txt", user)
		if err != nil || status != http.StatusOK {
			t.Fatalf("unexpected result: status=%d err=%v", status, err)
		}
		if rel != "sub/file.txt" || uri.String() != "cloudreve://my/mount/sub/file.txt" {
			t.Fatalf("unexpected uri: rel=%q uri=%q", rel, uri.String())
		}
	})

	t.Run("dot segments inside mount", func(t *testing.T) {
		_, uri, status, err := stripPrefix("/dav/sub/../file.txt", user)
		if err != nil || status != http.StatusOK {
			t.Fatalf("unexpected result: status=%d err=%v", status, err)
		}
		if uri.String() != "cloudreve://my/mount/file.txt" {
			t.Fatalf("unexpected uri: %q", uri.String())
		}
	})

	t.Run("parent traversal rejected", func(t *testing.T) {
		_, uri, status, err := stripPrefix("/dav/../outside.txt", user)
		if status != http.StatusForbidden || err != errPrefixMismatch || uri != nil {
			t.Fatalf("unexpected result: status=%d err=%v uri=%v", status, err, uri)
		}
	})
}

func mustWebDAVTestURI(t *testing.T, raw string) *fs.URI {
	t.Helper()
	uri, err := fs.NewUriFromString(raw)
	if err != nil {
		t.Fatal(err)
	}
	return uri
}

func TestParseContentRange(t *testing.T) {
	tests := []struct {
		header string
		want   *contentRange
		err    bool
	}{
		{"", nil, false},
		{"bytes 0-1048575/3145728", &contentRange{0, 1048575, 3145728}, false},
		{"bytes 1048576-2097151/3145728", &contentRange{1048576, 2097151, 3145728}, false},
		{"bytes 0-99/100", &contentRange{0, 99, 100}, false},
		{" bytes 0-9/10 ", &contentRange{0, 9, 10}, false},
		{"bytes 0-9/*", nil, true},
		{"items 0-9/10", nil, true},
		{"bytes 0-9", nil, true},
		{"bytes */10", nil, true},
		{"bytes 9-0/10", nil, true},
		{"bytes 0-10/10", nil, true},
		{"bytes -1-9/10", nil, true},
		{"bytes 0-9/0", nil, true},
		{"bytes a-b/c", nil, true},
	}

	for _, tt := range tests {
		got, err := parseContentRange(tt.header)
		if tt.err {
			if err == nil {
				t.Fatalf("header %q: expected error, got %+v", tt.header, got)
			}
			continue
		}
		if err != nil {
			t.Fatalf("header %q: unexpected error: %v", tt.header, err)
		}
		if tt.want == nil {
			if got != nil {
				t.Fatalf("header %q: expected nil, got %+v", tt.header, got)
			}
			continue
		}
		if got == nil || *got != *tt.want {
			t.Fatalf("header %q: got %+v, want %+v", tt.header, got, tt.want)
		}
	}
}

func TestDavWriteForbidden(t *testing.T) {
	readOnlyAccount := &boolset.BooleanSet{}
	boolset.Set(types.DavAccountReadOnly, true, readOnlyAccount)
	readOnlyGroup := &boolset.BooleanSet{}
	boolset.Set(types.GroupPermissionWebDAVReadOnly, true, readOnlyGroup)

	mkUser := func(group *boolset.BooleanSet, account *boolset.BooleanSet) *ent.User {
		u := &ent.User{}
		if group != nil {
			u.SetGroup(&ent.Group{Permissions: group})
		}
		if account != nil {
			u.Edges.DavAccounts = []*ent.DavAccount{{Options: account}}
		}
		return u
	}

	if !davWriteForbidden(mkUser(nil, readOnlyAccount)) {
		t.Fatal("read-only dav account not blocked")
	}
	if !davWriteForbidden(mkUser(readOnlyGroup, &boolset.BooleanSet{})) {
		t.Fatal("read-only group not blocked")
	}
	if davWriteForbidden(mkUser(&boolset.BooleanSet{}, &boolset.BooleanSet{})) {
		t.Fatal("normal user blocked")
	}
	if davWriteForbidden(nil) {
		t.Fatal("nil user blocked")
	}
}
