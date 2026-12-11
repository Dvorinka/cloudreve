package inventory

import (
	"context"
	rawsql "database/sql"
	"encoding/json"
	"path/filepath"
	"testing"

	"github.com/cloudreve/Cloudreve/v4/ent"
	"github.com/cloudreve/Cloudreve/v4/ent/setting"
	"github.com/cloudreve/Cloudreve/v4/inventory/types"
	"github.com/cloudreve/Cloudreve/v4/pkg/logging"
	"github.com/stretchr/testify/require"
)

// legacyV3DB builds a minimal v3-shaped sqlite database: users bind their
// group via a nullable group_id column, and groupless users carry NULL.
func legacyV3DB(t *testing.T, dbPath string) {
	t.Helper()
	raw, err := rawsql.Open("sqlite3", "file:"+dbPath)
	require.NoError(t, err)
	defer raw.Close()

	stmts := []string{
		`CREATE TABLE groups (id INTEGER PRIMARY KEY, created_at DATETIME, updated_at DATETIME, name TEXT, permissions BLOB)`,
		`INSERT INTO groups (id, created_at, updated_at, name, permissions) VALUES
			(1, '2024-01-01 00:00:00', '2024-01-01 00:00:00', 'Admin', X'00'),
			(2, '2024-01-01 00:00:00', '2024-01-01 00:00:00', 'User', X'00')`,
		`CREATE TABLE users (
			id INTEGER PRIMARY KEY,
			created_at DATETIME,
			updated_at DATETIME,
			deleted_at DATETIME,
			email VARCHAR(100),
			nick VARCHAR(100),
			password VARCHAR(255),
			status VARCHAR(20),
			storage BIGINT,
			group_id INTEGER
		)`,
		`INSERT INTO users (created_at, updated_at, email, nick, status, storage, group_id) VALUES
			('2024-01-01 00:00:00', '2024-01-01 00:00:00', 'admin@x', 'admin', 'active', 0, 1),
			('2024-01-01 00:00:00', '2024-01-01 00:00:00', 'user@x', 'user', 'active', 0, 2),
			('2024-01-01 00:00:00', '2024-01-01 00:00:00', 'groupless@x', 'groupless', 'active', 0, NULL)`,
	}
	for _, q := range stmts {
		_, err := raw.Exec(q)
		require.NoError(t, err, q)
	}
}

// TestRepairLegacyUserGroupColumn reproduces upstream #2934: upgrading a v3
// database fails inside ent's copy-migration because group_users is NOT NULL
// in v4 while v3 rows can be groupless. The repair backfills the column so
// Schema.Create succeeds.
func TestRepairLegacyUserGroupColumn(t *testing.T) {
	ctx := context.Background()
	l := logging.NewConsoleLogger(logging.LevelError)

	openClient := func(t *testing.T) *ent.Client {
		dbPath := filepath.Join(t.TempDir(), "legacy.db")
		legacyV3DB(t, dbPath)
		client, err := ent.Open("sqlite3", "file:"+dbPath)
		require.NoError(t, err)
		return client
	}

	t.Run("schema create fails without repair", func(t *testing.T) {
		client := openClient(t)
		defer client.Close()
		err := client.Schema.Create(ctx)
		require.Error(t, err)
		require.Contains(t, err.Error(), "group_users")
	})

	t.Run("repair backfills and migration succeeds", func(t *testing.T) {
		client := openClient(t)
		defer client.Close()

		repairLegacyUserGroupColumn(l, client, ctx)
		require.NoError(t, client.Schema.Create(ctx))

		rows, err := client.QueryContext(ctx, `SELECT id, group_users FROM users ORDER BY id`)
		require.NoError(t, err)
		defer rows.Close()

		got := map[int]int{}
		for rows.Next() {
			var id, gid int
			require.NoError(t, rows.Scan(&id, &gid))
			got[id] = gid
		}
		require.NoError(t, rows.Err())

		// group_id bindings preserved; groupless user lands on the
		// non-admin group (id 2), not the admin group.
		require.Equal(t, map[int]int{1: 1, 2: 2, 3: 2}, got)
	})
}

// TestApplyPatchesGating covers the patch gating regression where
// latestAppliedVersion was clamped to the required version before patch
// selection, so an upgrade from an older mark skipped every patch whose
// EndVersion was below the release being installed.
func TestApplyPatchesGating(t *testing.T) {
	ctx := context.Background()
	l := logging.NewConsoleLogger(logging.LevelError)

	orig := patches
	defer func() { patches = orig }()

	ran := map[string]bool{}
	recorder := func(name string) PatchFunc {
		return func(_ logging.Logger, _ *ent.Client, _ context.Context) error {
			ran[name] = true
			return nil
		}
	}
	patches = []Patch{
		{Name: "before_mark", EndVersion: "4.18.0", Func: recorder("before_mark")},
		{Name: "between", EndVersion: "4.20.0", Func: recorder("between")},
		{Name: "after_required", EndVersion: "4.22.0", Func: recorder("after_required")},
	}

	newClient := func(t *testing.T) *ent.Client {
		client, err := ent.Open("sqlite3", "file:"+filepath.Join(t.TempDir(), "m.db"))
		require.NoError(t, err)
		require.NoError(t, client.Schema.Create(ctx))
		return client
	}

	t.Run("upgrade from older mark runs intermediate patches", func(t *testing.T) {
		client := newClient(t)
		defer client.Close()
		require.NoError(t, client.Setting.Create().
			SetName(DBVersionPrefix+"4.19.0").SetValue("installed").Exec(ctx))

		for k := range ran {
			delete(ran, k)
		}
		require.NoError(t, applyPatches(l, client, ctx, "4.21.0"))

		require.False(t, ran["before_mark"], "EndVersion <= recorded mark must be skipped")
		require.True(t, ran["between"], "patch with EndVersion > mark but < required must run")
		require.True(t, ran["after_required"], "patch with EndVersion > required must run")
	})

	t.Run("fresh install skips patches at or below required", func(t *testing.T) {
		client := newClient(t)
		defer client.Close()

		for k := range ran {
			delete(ran, k)
		}
		require.NoError(t, applyPatches(l, client, ctx, "4.21.0"))

		require.False(t, ran["before_mark"])
		require.False(t, ran["between"])
		require.True(t, ran["after_required"])
	})
}

func TestMigrateDefaultModel3DViewerIdempotent(t *testing.T) {
	ctx := context.Background()

	newClient := func(t *testing.T) *ent.Client {
		t.Helper()
		client, err := ent.Open("sqlite3", "file:"+filepath.Join(t.TempDir(), "migration.db"))
		require.NoError(t, err)
		t.Cleanup(func() { require.NoError(t, client.Close()) })
		require.NoError(t, client.Schema.Create(ctx))
		return client
	}

	t.Run("adds icon and viewer once", func(t *testing.T) {
		client := newClient(t)

		initialIcons, err := json.Marshal([]types.FileTypeIconSetting{
			{Exts: []string{"pdf"}, Color: "#f44336", Icon: "pdf"},
		})
		require.NoError(t, err)
		initialViewers, err := json.Marshal([]types.ViewerGroup{
			{Viewers: []types.Viewer{{ID: "pdf", Type: types.ViewerTypeBuiltin, Exts: []string{"pdf"}}}},
		})
		require.NoError(t, err)

		_, err = client.Setting.Create().SetName("explorer_icons").SetValue(string(initialIcons)).Save(ctx)
		require.NoError(t, err)
		_, err = client.Setting.Create().SetName("file_viewers").SetValue(string(initialViewers)).Save(ctx)
		require.NoError(t, err)

		require.NoError(t, migrateDefaultModel3DViewer(client, ctx))
		// Second run must be idempotent without duplicating entries.
		require.NoError(t, migrateDefaultModel3DViewer(client, ctx))

		iconRow, err := client.Setting.Query().Where(setting.Name("explorer_icons")).Only(ctx)
		require.NoError(t, err)
		var icons []types.FileTypeIconSetting
		require.NoError(t, json.Unmarshal([]byte(iconRow.Value), &icons))
		require.Len(t, icons, 2)
		require.Equal(t, "model3d", icons[1].Icon)
		require.Contains(t, icons[1].Exts, "glb")
		require.Contains(t, icons[1].Exts, "fbx")

		viewerRow, err := client.Setting.Query().Where(setting.Name("file_viewers")).Only(ctx)
		require.NoError(t, err)
		var groups []types.ViewerGroup
		require.NoError(t, json.Unmarshal([]byte(viewerRow.Value), &groups))
		require.Len(t, groups, 1)
		require.Len(t, groups[0].Viewers, 2)
		require.Equal(t, "model3d", groups[0].Viewers[1].ID)
		require.Equal(t, types.ViewerType(types.ViewerTypeBuiltin), groups[0].Viewers[1].Type)
		require.Equal(t, []string{"glb", "gltf", "fbx", "obj", "stl", "ply"}, groups[0].Viewers[1].Exts)
		require.Equal(t, int64(104857600), groups[0].Viewers[1].MaxSize)
	})

	t.Run("upgrades legacy fork modelViewer entry and adds icon", func(t *testing.T) {
		client := newClient(t)

		initialIcons, err := json.Marshal([]types.FileTypeIconSetting{
			{Exts: []string{"pdf"}, Color: "#f44336", Icon: "pdf"},
		})
		require.NoError(t, err)
		initialViewers, err := json.Marshal([]types.ViewerGroup{
			{Viewers: []types.Viewer{
				{ID: "model3d", Type: types.ViewerTypeBuiltin, DisplayName: "fileManager.modelViewer", Exts: []string{"fbx", "obj", "gltf", "glb"}},
			}},
		})
		require.NoError(t, err)

		_, err = client.Setting.Create().SetName("explorer_icons").SetValue(string(initialIcons)).Save(ctx)
		require.NoError(t, err)
		_, err = client.Setting.Create().SetName("file_viewers").SetValue(string(initialViewers)).Save(ctx)
		require.NoError(t, err)

		require.NoError(t, migrateDefaultModel3DViewer(client, ctx))
		require.NoError(t, migrateDefaultModel3DViewer(client, ctx))

		iconRow, err := client.Setting.Query().Where(setting.Name("explorer_icons")).Only(ctx)
		require.NoError(t, err)
		var icons []types.FileTypeIconSetting
		require.NoError(t, json.Unmarshal([]byte(iconRow.Value), &icons))
		require.Len(t, icons, 2)
		require.Equal(t, "model3d", icons[1].Icon)

		viewerRow, err := client.Setting.Query().Where(setting.Name("file_viewers")).Only(ctx)
		require.NoError(t, err)
		var groups []types.ViewerGroup
		require.NoError(t, json.Unmarshal([]byte(viewerRow.Value), &groups))
		require.Len(t, groups, 1)
		require.Len(t, groups[0].Viewers, 1)
		require.Equal(t, "fileManager.model3dViewer", groups[0].Viewers[0].DisplayName)
		require.ElementsMatch(t, []string{"glb", "gltf", "fbx", "obj", "stl", "ply"}, groups[0].Viewers[0].Exts)
		require.Equal(t, int64(104857600), groups[0].Viewers[0].MaxSize)
	})
}
