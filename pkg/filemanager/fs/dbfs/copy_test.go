package dbfs

import (
	"context"
	"database/sql"
	"path/filepath"
	"testing"
	"time"

	"entgo.io/ent/dialect"
	entsql "entgo.io/ent/dialect/sql"
	"github.com/cloudreve/Cloudreve/v4/ent"
	_ "github.com/cloudreve/Cloudreve/v4/ent/runtime"
	"github.com/cloudreve/Cloudreve/v4/ent/storagepolicy"
	"github.com/cloudreve/Cloudreve/v4/inventory"
	"github.com/cloudreve/Cloudreve/v4/inventory/types"
	"github.com/cloudreve/Cloudreve/v4/pkg/boolset"
	"github.com/cloudreve/Cloudreve/v4/pkg/cache"
	"github.com/cloudreve/Cloudreve/v4/pkg/conf"
	"github.com/cloudreve/Cloudreve/v4/pkg/filemanager/eventhub"
	"github.com/cloudreve/Cloudreve/v4/pkg/filemanager/fs"
	"github.com/cloudreve/Cloudreve/v4/pkg/filemanager/lock"
	"github.com/cloudreve/Cloudreve/v4/pkg/hashid"
	"github.com/cloudreve/Cloudreve/v4/pkg/logging"
	"github.com/cloudreve/Cloudreve/v4/pkg/setting"
	"github.com/stretchr/testify/require"
)

type copyTestSettings struct{ setting.Provider }

func (copyTestSettings) DBFS(context.Context) *setting.DBFS {
	return &setting.DBFS{
		MaxPageSize:                100,
		MaxRecursiveSearchedFolder: 100,
	}
}

func (copyTestSettings) ExplorerDefaults(context.Context) *setting.ExplorerDefaults {
	return &setting.ExplorerDefaults{}
}

func (copyTestSettings) EventHubMaxOfflineDuration(context.Context) time.Duration {
	return time.Hour
}

func (copyTestSettings) EventHubDebounceDelay(context.Context) time.Duration {
	return time.Hour
}

// Regression test for cloudreve/cloudreve#3637: copying a folder with nested
// full-text indexed files must preserve intermediate subfolder segments in the
// recorded IndexDiffCopyDetails URI instead of flattening them under dst.
func TestCopyFolderPreservesNestedFullTextIndexURI(t *testing.T) {
	db, err := sql.Open("sqlite3", filepath.Join(t.TempDir(), "copy.db"))
	require.NoError(t, err)
	db.SetMaxOpenConns(10)
	_, err = db.Exec("PRAGMA journal_mode=WAL; PRAGMA busy_timeout=5000; PRAGMA foreign_keys=ON;")
	require.NoError(t, err)
	client := ent.NewClient(ent.Driver(entsql.OpenDB(dialect.SQLite, db)))
	t.Cleanup(func() { require.NoError(t, client.Close()) })

	ctx := context.Background()
	require.NoError(t, client.Schema.Create(ctx))

	policy, err := client.StoragePolicy.Create().
		SetName("local").
		SetType(string(types.PolicyTypeLocal)).
		SetStatus(storagepolicy.StatusActive).
		SetSettings(&types.PolicySetting{}).
		Save(ctx)
	require.NoError(t, err)

	grp, err := client.Group.Create().
		SetName("user").
		SetMaxStorage(1 << 30).
		SetPermissions(&boolset.BooleanSet{}).
		SetSettings(&types.GroupSetting{MaxWalkedFiles: 100}).
		SetStoragePolicies(policy).
		Save(ctx)
	require.NoError(t, err)

	owner, err := client.User.Create().
		SetEmail("copy@example.com").
		SetNick("copy").
		SetGroupID(grp.ID).
		Save(ctx)
	require.NoError(t, err)
	owner.Edges.Group = grp

	root, err := client.File.Create().
		SetName(inventory.RootFolderName).
		SetOwnerID(owner.ID).
		SetType(int(types.FileTypeFolder)).
		Save(ctx)
	require.NoError(t, err)

	src, err := client.File.Create().
		SetName("src").
		SetOwnerID(owner.ID).
		SetParent(root).
		SetType(int(types.FileTypeFolder)).
		Save(ctx)
	require.NoError(t, err)

	sub, err := client.File.Create().
		SetName("sub").
		SetOwnerID(owner.ID).
		SetParent(src).
		SetType(int(types.FileTypeFolder)).
		Save(ctx)
	require.NoError(t, err)

	entRow, err := client.Entity.Create().
		SetType(int(types.EntityTypeVersion)).
		SetSource("nested.txt").
		SetSize(128).
		SetReferenceCount(1).
		SetStoragePolicyID(policy.ID).
		SetUserID(owner.ID).
		Save(ctx)
	require.NoError(t, err)

	nested, err := client.File.Create().
		SetName("nested.txt").
		SetOwnerID(owner.ID).
		SetParent(sub).
		SetType(int(types.FileTypeFile)).
		SetSize(128).
		SetPrimaryEntity(entRow.ID).
		AddEntities(entRow).
		Save(ctx)
	require.NoError(t, err)

	_, err = client.Metadata.Create().
		SetFile(nested).
		SetName(FullTextIndexKey).
		SetValue("indexed-entity").
		SetIsPublic(false).
		Save(ctx)
	require.NoError(t, err)

	_, err = client.File.Create().
		SetName("dst").
		SetOwnerID(owner.ID).
		SetParent(root).
		SetType(int(types.FileTypeFolder)).
		Save(ctx)
	require.NoError(t, err)

	l := logging.NewConsoleLogger(logging.LevelError)
	hasher, err := hashid.New("copy-test-salt")
	require.NoError(t, err)
	kv := cache.NewMemoStore("", l)
	users := inventory.NewUserClient(client)
	settings := copyTestSettings{}
	hub := eventhub.NewEventHub(users, inventory.NewFsEventClient(client, conf.SQLiteDB), settings)
	t.Cleanup(hub.Close)

	dfs := NewDatabaseFS(owner, DBFSDependencies{
		FileClient:          inventory.NewFileClient(client, conf.SQLiteDB, hasher),
		UserClient:          users,
		StoragePolicyClient: inventory.NewStoragePolicyClient(client, kv),
		Logger:              l,
		LockSystem:          lock.NewMemLS(hasher, l),
		SettingProvider:     settings,
		Hasher:              hasher,
		Cache:               kv,
		StateKV:             kv,
		EventHub:            hub,
	})
	t.Cleanup(dfs.Recycle)

	srcURI, err := fs.NewUriFromString("cloudreve://my/src")
	require.NoError(t, err)
	dstURI, err := fs.NewUriFromString("cloudreve://my/dst")
	require.NoError(t, err)

	indexDiff, err := dfs.MoveOrCopy(ctx, []*fs.URI{srcURI}, dstURI, true)
	require.NoError(t, err)
	require.NotNil(t, indexDiff)
	require.Len(t, indexDiff.IndexToCopy, 1)

	got := indexDiff.IndexToCopy[0]
	require.Equal(t, nested.ID, got.OriginalFileID)
	require.NotEqual(t, nested.ID, got.FileID)
	require.Equal(t, "cloudreve://my/dst/src/sub/nested.txt", got.Uri.String())
}
