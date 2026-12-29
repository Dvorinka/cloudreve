package dbfs

import (
	"context"
	"database/sql"
	"path/filepath"
	"testing"

	"entgo.io/ent/dialect"
	entsql "entgo.io/ent/dialect/sql"
	"github.com/cloudreve/Cloudreve/v4/ent"
	_ "github.com/cloudreve/Cloudreve/v4/ent/runtime"
	"github.com/cloudreve/Cloudreve/v4/inventory"
	"github.com/cloudreve/Cloudreve/v4/inventory/types"
	"github.com/cloudreve/Cloudreve/v4/pkg/boolset"
	"github.com/cloudreve/Cloudreve/v4/pkg/cache"
	"github.com/cloudreve/Cloudreve/v4/pkg/conf"
	"github.com/cloudreve/Cloudreve/v4/pkg/filemanager/fs"
	"github.com/cloudreve/Cloudreve/v4/pkg/filemanager/lock"
	"github.com/cloudreve/Cloudreve/v4/pkg/hashid"
	"github.com/cloudreve/Cloudreve/v4/pkg/logging"
	"github.com/stretchr/testify/require"
)

func TestPatchViewFieldsMergesInheritedViewAndResets(t *testing.T) {
	db, err := sql.Open("sqlite3", filepath.Join(t.TempDir(), "view.db"))
	require.NoError(t, err)
	db.SetMaxOpenConns(10)
	_, err = db.Exec("PRAGMA journal_mode=WAL; PRAGMA busy_timeout=5000; PRAGMA foreign_keys=ON;")
	require.NoError(t, err)
	client := ent.NewClient(ent.Driver(entsql.OpenDB(dialect.SQLite, db)))
	t.Cleanup(func() { require.NoError(t, client.Close()) })
	ctx := context.Background()
	require.NoError(t, client.Schema.Create(ctx))

	group := client.Group.Create().SetName("user").SetPermissions(&boolset.BooleanSet{}).
		SetSettings(&types.GroupSetting{MaxWalkedFiles: 100}).SaveX(ctx)
	owner := client.User.Create().SetEmail("owner@example.com").SetNick("owner").
		SetGroupID(group.ID).SaveX(ctx)
	owner.Edges.Group = group
	root := client.File.Create().SetName(inventory.RootFolderName).SetOwnerID(owner.ID).
		SetType(int(types.FileTypeFolder)).SaveX(ctx)

	parentView := &types.ExplorerView{
		PageSize:       120,
		Order:          "size",
		OrderDirection: "desc",
		View:           "gallery",
		GalleryWidth:   220,
		Columns:        []types.ListViewColumn{{Type: 1}},
	}
	parent := client.File.Create().SetName("parent").SetOwnerID(owner.ID).SetParent(root).
		SetType(int(types.FileTypeFolder)).SetProps(&types.FileProps{View: parentView}).SaveX(ctx)
	child := client.File.Create().SetName("child").SetOwnerID(owner.ID).SetParent(parent).
		SetType(int(types.FileTypeFolder)).SaveX(ctx)
	client.File.Create().SetName("doc.txt").SetOwnerID(owner.ID).SetParent(parent).
		SetType(int(types.FileTypeFile)).SaveX(ctx)

	l := logging.NewConsoleLogger(logging.LevelError)
	hasher, err := hashid.New("view-patch-salt")
	require.NoError(t, err)
	kv := cache.NewMemoStore("", l)
	dfs := NewDatabaseFS(owner, DBFSDependencies{
		FileClient:      inventory.NewFileClient(client, conf.SQLiteDB, hasher),
		UserClient:      inventory.NewUserClient(client),
		Logger:          l,
		LockSystem:      lock.NewMemLS(hasher, l),
		SettingProvider: copyTestSettings{},
		Hasher:          hasher,
		Cache:           kv,
		StateKV:         kv,
	})
	t.Cleanup(dfs.Recycle)

	childURI, err := fs.NewUriFromString("cloudreve://my/parent/child")
	require.NoError(t, err)
	docURI, err := fs.NewUriFromString("cloudreve://my/parent/doc.txt")
	require.NoError(t, err)

	// Changing sort on an inherited child keeps inherited layout, columns and width.
	require.NoError(t, dfs.PatchView(ctx, childURI, nil, &fs.ViewFields{
		Order: "name", OrderDirection: "asc",
	}))
	stored := client.File.GetX(ctx, child.ID)
	require.NotNil(t, stored.Props)
	require.NotNil(t, stored.Props.View)
	want := *parentView
	want.Order, want.OrderDirection = "name", "asc"
	require.Equal(t, &want, stored.Props.View)
	parentAfter := client.File.GetX(ctx, parent.ID)
	require.Equal(t, parentView, parentAfter.Props.View)

	// A second partial edit merges into the stored child view instead of clearing it.
	thumbnailOff := false
	require.NoError(t, dfs.PatchView(ctx, childURI, nil, &fs.ViewFields{Thumbnail: &thumbnailOff}))
	stored = client.File.GetX(ctx, child.ID)
	want.Thumbnail = false
	require.Equal(t, &want, stored.Props.View)

	// Only explicit folder owners can patch folder views.
	err = dfs.PatchView(ctx, docURI, nil, &fs.ViewFields{Order: "name"})
	require.ErrorIs(t, err, fs.ErrNotSupportedAction)

	// Reset removes the child override so it inherits the parent again.
	require.NoError(t, dfs.PatchView(ctx, childURI, nil, &fs.ViewFields{Reset: true}))
	stored = client.File.GetX(ctx, child.ID)
	require.True(t, stored.Props == nil || stored.Props.View == nil)

	// Disabled view sync rejects further field patches.
	require.NoError(t, client.User.UpdateOneID(owner.ID).
		SetSettings(&types.UserSetting{DisableViewSync: true}).Exec(ctx))
	owner.Settings = &types.UserSetting{DisableViewSync: true}
	err = dfs.PatchView(ctx, childURI, nil, &fs.ViewFields{View: "list"})
	require.ErrorIs(t, err, fs.ErrNotSupportedAction)
}
