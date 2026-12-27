import assert from "node:assert/strict";
import { mkdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";

export async function sync(c) {
  const dbPath = join(c.temp, "sync-meta.db");
  const drivesPath = join(c.temp, "sync-drives.json");
  const workDir = join(c.temp, "sync-files");

  mkdirSync(workDir, { recursive: true });

  const writeLocal = (name, content) => {
    const path = join(workDir, name);

    writeFileSync(path, content);

    return path;
  };

  const listPath = writeLocal("doc-list.docx", "local-list");
  const resolvePath = writeLocal("doc-resolve.docx", "local-resolve");
  const keepLocalPath = writeLocal("doc-keep-local.docx", "local-keep");
  const keepRemotePath = writeLocal("doc-keep-remote.docx", "local-remote");
  const saveAsNewPath = writeLocal("doc-save-as-new.docx", "local-save-new");
  const driftPath = writeLocal("drift.txt", "changed-content");

  writeFileSync(join(workDir, "__conflict__20260101000000_doc-list.docx"), "preserved-copy");

  writeFileSync(
    drivesPath,
    JSON.stringify({
      drives: [{ id: "drive-sync", name: "Sync Fixture", sync_path: workDir }],
    }),
  );

  const db = new DatabaseSync(dbPath);

  db.exec(`
    CREATE TABLE file_metadata (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      drive_id TEXT NOT NULL,
      is_folder BOOLEAN NOT NULL,
      local_path TEXT NOT NULL UNIQUE,
      created_at BIGINT NOT NULL,
      updated_at BIGINT NOT NULL,
      etag TEXT NOT NULL,
      metadata TEXT NOT NULL,
      props TEXT,
      permissions TEXT NOT NULL,
      shared BOOLEAN NOT NULL,
      size BIGINT NOT NULL,
      conflict_state TEXT,
      local_updated_at BIGINT,
      local_size BIGINT
    );
    CREATE TABLE task_queue (
      id TEXT PRIMARY KEY,
      drive_id TEXT NOT NULL,
      task_type TEXT NOT NULL,
      local_path TEXT NOT NULL,
      status TEXT NOT NULL,
      progress REAL NOT NULL DEFAULT 0,
      total_bytes BIGINT NOT NULL DEFAULT 0,
      processed_bytes BIGINT NOT NULL DEFAULT 0,
      priority INTEGER NOT NULL DEFAULT 0,
      custom_state TEXT,
      error TEXT,
      created_at BIGINT NOT NULL,
      updated_at BIGINT NOT NULL
    );
  `);

  const insertMetadata = db.prepare(
    "INSERT INTO file_metadata (drive_id, is_folder, local_path, created_at, updated_at, etag, metadata, permissions, shared, size, conflict_state, local_updated_at, local_size) VALUES (?, 0, ?, 1, 2, 'etag', '{}', '', 0, ?, ?, ?, ?)",
  );

  for (const path of [listPath, resolvePath, keepLocalPath, keepRemotePath, saveAsNewPath]) {
    insertMetadata.run("drive-sync", path, 12, "pending", 1, 99);
  }

  insertMetadata.run("drive-sync", driftPath, 14, null, 1, 3);

  const insertTask = db.prepare(
    "INSERT INTO task_queue (id, drive_id, task_type, local_path, status, error, created_at, updated_at) VALUES (?, 'drive-sync', ?, ?, ?, ?, 1, 2)",
  );

  insertTask.run("failed-sync-1", "upload", join(workDir, "failed.bin"), "failed", "boom");

  insertTask.run(
    "cancelled-sync-1",
    "download",
    join(workDir, "cancelled.bin"),
    "cancelled",
    "cancelled",
  );

  db.close();

  const localFlags = ["--sync-db", dbPath, "--sync-drives", drivesPath];

  const check = (result, assertion) => {
    if (!c.human) {
      assertion(result.data);
    }
  };

  const status = await c.run("sync status", localFlags);

  check(status, (data) => {
    assert.equal(data.issues.pending_conflicts, 5);
    assert.equal(data.issues.failed_tasks, 1);
  });

  c.prove("sync status", "default", "Offline inventory reports conflicts, failed tasks and drift");

  const tasks = await c.run("sync tasks", ["--status", "failed", ...localFlags]);

  check(tasks, (data) => {
    assert.equal(data.length, 1);
    assert.equal(data[0].id, "failed-sync-1");
  });

  c.prove("sync tasks", "default", "Offline task listing filters failed desktop sync work");

  const conflicts = await c.run("conflict list", ["--state", "pending", ...localFlags]);

  check(conflicts, (data) => {
    assert.equal(data.length, 5);
  });

  c.prove("conflict list", "default", "Conflict listing reads pending inventory rows");

  const shown = await c.run("conflict show", ["doc-list.docx", ...localFlags]);

  check(shown, (data) => {
    assert.equal(data.local_path, listPath);
    assert.equal(data.conflict_copies.length, 1);
  });

  c.prove("conflict show", "default", "Conflict details include local/remote metadata and copies");

  const reconciled = await c.run("sync reconcile", localFlags);

  check(reconciled, (data) => {
    assert.equal(data.queued.length, 1);
    assert.equal(data.queued[0].local_path, driftPath);
  });

  c.prove(
    "sync reconcile",
    "default",
    "Drift reconciliation queues an upload for the modified file",
  );

  const retried = await c.run("sync retry", ["--all-failed", ...localFlags]);

  check(retried, (data) => {
    assert.equal(data.retried, 1);
  });

  c.prove("sync retry", "default", "Failed task is reset to pending for desktop reconciliation");

  const resolved = await c.run("conflict resolve", [
    "doc-resolve.docx",
    "--keep-local",
    ...localFlags,
  ]);

  check(resolved, (data) => {
    assert.equal(data.conflict_state, "override");
  });

  c.prove(
    "conflict resolve",
    "default",
    "Explicit resolve flag queues the local overwrite request",
  );

  const keepLocal = await c.run("conflict keep-local", ["doc-keep-local.docx", ...localFlags]);

  check(keepLocal, (data) => {
    assert.equal(data.conflict_state, "override");
  });

  c.prove("conflict keep-local", "default", "Keep-local marks override and queues an upload task");

  const keepRemote = await c.run("conflict keep-remote", ["doc-keep-remote.docx", ...localFlags]);

  check(keepRemote, (data) => {
    assert.equal(data.conflict_state, "keep_remote");
  });

  c.prove(
    "conflict keep-remote",
    "default",
    "Keep-remote marks the row for planner reconciliation",
  );

  const saveAsNew = await c.run("conflict save-as-new", ["doc-save-as-new.docx", ...localFlags]);

  check(saveAsNew, (data) => {
    assert.equal(data.conflict_state, "save_as_new");
  });

  c.prove("conflict save-as-new", "default", "Save-as-new queues side-by-side conflict resolution");
}
