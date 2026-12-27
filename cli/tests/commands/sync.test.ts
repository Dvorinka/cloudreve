import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { afterEach, expect, it } from "vitest";
import {
  conflictList,
  conflictResolve,
  conflictShow,
  syncReconcile,
  syncRetry,
  syncStatus,
  syncTasks,
} from "../../src/commands/sync.js";
import { SyncStore } from "../../src/platform/sync.js";
import { context } from "./context.js";

const roots: string[] = [];

afterEach(() => {
  for (const root of roots.splice(0)) {
    rmSync(root, { recursive: true, force: true });
  }
});

function fixture() {
  const root = mkdtempSync(join(tmpdir(), "cr-sync-"));

  roots.push(root);

  const dbPath = join(root, "meta.db");
  const drivesPath = join(root, "drives.json");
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

  const localPath = join(root, "notes.docx");

  writeFileSync(localPath, "local-bytes");

  db.prepare(
    "INSERT INTO file_metadata (drive_id, is_folder, local_path, created_at, updated_at, etag, metadata, permissions, shared, size, conflict_state, local_updated_at, local_size) VALUES (?, 0, ?, 1, 2, 'etag', '{}', '', 0, 11, 'pending', 1, 999)",
  ).run("drive-1", localPath);

  db.prepare(
    "INSERT INTO task_queue (id, drive_id, task_type, local_path, status, error, created_at, updated_at) VALUES ('failed-1', 'drive-1', 'upload', ?, 'failed', 'boom', 1, 2)",
  ).run(join(root, "assets", "a.png"));

  db.prepare(
    "INSERT INTO task_queue (id, drive_id, task_type, local_path, status, error, created_at, updated_at) VALUES ('active-1', 'drive-1', 'upload', ?, 'pending', NULL, 1, 2)",
  ).run(localPath);

  db.close();

  writeFileSync(
    drivesPath,
    JSON.stringify({
      drives: [{ id: "drive-1", name: "Work", sync_path: root, remote_path: "cloudreve://my" }],
    }),
  );

  return { root, dbPath, drivesPath, localPath };
}

function wired(argv: string[], dbPath: string, drivesPath: string) {
  const x = context(argv);

  (x.raw.sync as unknown) = new SyncStore(dbPath, drivesPath);

  return x;
}

it("reports conflicts, failed tasks and local drift from the desktop inventory", async () => {
  const f = fixture();
  const x = wired(["sync", "status"], f.dbPath, f.drivesPath);
  const report = await syncStatus(x.c);

  expect(report.database.exists).toBe(true);
  expect(report.drives[0]?.name).toBe("Work");
  expect(report.conflicts).toHaveLength(1);

  expect(report.conflicts[0]).toMatchObject({
    drive_name: "Work",
    conflict_state: "pending",
    local_exists: true,
  });

  expect(report.tasks.failed.map((task) => task.id)).toEqual(["failed-1"]);
  expect(report.tasks.active.map((task) => task.id)).toEqual(["active-1"]);

  expect(report.issues).toMatchObject({
    pending_conflicts: 1,
    failed_tasks: 1,
    modified_local: 1,
  });

  expect(report.drift.entries[0]).toMatchObject({
    local_path: f.localPath,
    reason: "modified",
  });

  expect(report.conflicts[0]?.local_size).toBe(11);
  expect(report.conflicts[0]?.local_updated_at).toBeGreaterThan(0);
  expect(report.conflicts[0]?.conflict_copies).toEqual([]);

  const strict = wired(["sync", "status", "--fail-on-issues"], f.dbPath, f.drivesPath);

  await expect(syncStatus(strict.c)).rejects.toThrow("need attention");
});

it("lists and resolves conflicts by suffix, id or full path", async () => {
  const f = fixture();
  const list = wired(["conflict", "list", "--state", "pending"], f.dbPath, f.drivesPath);
  const conflicts = await conflictList(list.c);

  expect(conflicts).toHaveLength(1);
  expect(conflicts[0]?.local_path).toBe(f.localPath);

  const keepLocal = wired(["conflict", "keep-local", "notes.docx"], f.dbPath, f.drivesPath);
  const localResult = await conflictResolve(keepLocal.c, "keep-local");

  expect(localResult).toMatchObject({
    action: "keep-local",
    conflict_state: "override",
  });

  expect(localResult.upload_task_id).toBeTruthy();

  const db = new DatabaseSync(f.dbPath);

  try {
    const row = db.prepare("SELECT conflict_state FROM file_metadata WHERE id = 1").get() as {
      conflict_state: string;
    };

    expect(row.conflict_state).toBe("override");

    const task = db
      .prepare("SELECT status FROM task_queue WHERE id = ?")
      .get(localResult.upload_task_id!) as { status: string };

    expect(task.status).toBe("pending");
  } finally {
    db.close();
  }

  // Reset back to pending to exercise keep-remote on the same fixture.
  const db2 = new DatabaseSync(f.dbPath);

  db2.prepare("UPDATE file_metadata SET conflict_state = 'pending' WHERE id = 1").run();
  db2.prepare("UPDATE task_queue SET status = 'running' WHERE id = 'active-1'").run();
  db2.close();

  const keepRemote = wired(["conflict", "keep-remote", "1"], f.dbPath, f.drivesPath);
  const remoteResult = await conflictResolve(keepRemote.c, "keep-remote");

  expect(remoteResult).toMatchObject({
    action: "keep-remote",
    conflict_state: "keep_remote",
  });

  const db3 = new DatabaseSync(f.dbPath);

  try {
    const row = db3.prepare("SELECT conflict_state FROM file_metadata WHERE id = 1").get() as {
      conflict_state: string;
    };

    expect(row.conflict_state).toBe("keep_remote");

    const cancelled = db3.prepare("SELECT status FROM task_queue WHERE id = 'active-1'").get() as {
      status: string;
    };

    expect(cancelled.status).toBe("cancelled");
  } finally {
    db3.close();
  }
});

it("requires an unambiguous resolution action and reports missing conflicts", async () => {
  const f = fixture();
  const missingAction = wired(["conflict", "resolve", "notes.docx"], f.dbPath, f.drivesPath);

  await expect(conflictResolve(missingAction.c)).rejects.toThrow("exactly one");

  const unknown = wired(["conflict", "keep-local", "does-not-exist.docx"], f.dbPath, f.drivesPath);

  await expect(conflictResolve(unknown.c, "keep-local")).rejects.toThrow("No conflict matches");

  const unavailable = wired(
    ["sync", "status"],
    join(f.root, "missing.db"),
    join(f.root, "missing-drives.json"),
  );

  const empty = await syncStatus(unavailable.c);

  expect(empty.database.exists).toBe(false);
});

it("shows conflict details and preserved copies, and supports save-as-new", async () => {
  const f = fixture();
  const copy = join(f.root, "__conflict__20260101000000_notes.docx");

  writeFileSync(copy, "backup");

  const show = wired(["conflict", "show", "notes.docx"], f.dbPath, f.drivesPath);
  const detail = await conflictShow(show.c);

  expect(detail.local_path).toBe(f.localPath);
  expect(detail.conflict_copies).toContain(copy);
  expect(detail.local_size).toBe(11);

  const saveAsNew = wired(["conflict", "save-as-new", "notes.docx"], f.dbPath, f.drivesPath);
  const result = await conflictResolve(saveAsNew.c, "save-as-new");

  expect(result).toMatchObject({ action: "save-as-new", conflict_state: "save_as_new" });

  const db = new DatabaseSync(f.dbPath);

  try {
    const row = db.prepare("SELECT conflict_state FROM file_metadata WHERE id = 1").get() as {
      conflict_state: string;
    };

    expect(row.conflict_state).toBe("save_as_new");
  } finally {
    db.close();
  }
});

it("lists and requeues failed sync tasks without duplicating active work", async () => {
  const f = fixture();
  const db = new DatabaseSync(f.dbPath);

  db.prepare(
    "INSERT INTO task_queue (id, drive_id, task_type, local_path, status, error, created_at, updated_at) VALUES ('cancelled-1', 'drive-1', 'download', ?, 'cancelled', 'cancelled', 1, 2)",
  ).run(join(f.root, "assets", "b.png"));

  db.close();

  const tasks = wired(["sync", "tasks", "--status", "failed"], f.dbPath, f.drivesPath);
  const failed = await syncTasks(tasks.c);

  expect(failed.map((task) => task.id)).toEqual(["failed-1"]);
  expect(failed[0]?.error).toBe("boom");

  const none = wired(["sync", "retry"], f.dbPath, f.drivesPath);

  await expect(syncRetry(none.c)).rejects.toThrow("Choose task IDs");

  const retry = wired(["sync", "retry", "--all-failed"], f.dbPath, f.drivesPath);
  const result = await syncRetry(retry.c);

  expect(result).toMatchObject({ retried: 1, skipped: 0 });
  expect(result.outcomes[0]?.id).toBe("failed-1");

  const db2 = new DatabaseSync(f.dbPath);

  const row = db2.prepare("SELECT status, error FROM task_queue WHERE id = 'failed-1'").get() as {
    status: string;
    error: string | null;
  };

  db2.close();

  expect(row.status).toBe("pending");
  expect(row.error).toBeNull();

  const unknownId = wired(["sync", "retry", "missing-id"], f.dbPath, f.drivesPath);

  await expect(syncRetry(unknownId.c)).rejects.toThrow("not a failed or cancelled");

  // A failed task whose path already has an active task is skipped.
  const db3 = new DatabaseSync(f.dbPath);

  db3
    .prepare(
      "INSERT INTO task_queue (id, drive_id, task_type, local_path, status, error, created_at, updated_at) VALUES ('failed-2', 'drive-1', 'upload', ?, 'failed', 'boom', 1, 2)",
    )
    .run(f.localPath);

  db3.close();

  const activeConflict = wired(["sync", "retry", "failed-2"], f.dbPath, f.drivesPath);
  const skipped = await syncRetry(activeConflict.c);

  expect(skipped).toMatchObject({ retried: 0, skipped: 1 });

  expect(skipped.outcomes[0]).toMatchObject({
    status: "skipped-active",
    active_task_id: "active-1",
  });
});

it("queues uploads for locally modified drift while skipping conflicts and missing files", async () => {
  const f = fixture();
  const assets = join(f.root, "assets");
  const localModified = join(assets, "local.txt");
  const missing = join(assets, "gone.txt");

  mkdirSync(assets, { recursive: true });
  writeFileSync(localModified, "changed-on-disk");

  const db = new DatabaseSync(f.dbPath);

  db.prepare(
    "INSERT INTO file_metadata (drive_id, is_folder, local_path, created_at, updated_at, etag, metadata, permissions, shared, size, conflict_state, local_updated_at, local_size) VALUES ('drive-1', 0, ?, 1, 2, 'etag-a', '{}', '', 0, 15, NULL, 1, 5)",
  ).run(localModified);

  db.prepare(
    "INSERT INTO file_metadata (drive_id, is_folder, local_path, created_at, updated_at, etag, metadata, permissions, shared, size, conflict_state, local_updated_at, local_size) VALUES ('drive-1', 0, ?, 1, 2, 'etag-b', '{}', '', 0, 4, NULL, 1, 4)",
  ).run(missing);

  db.close();

  const reconcile = wired(["sync", "reconcile"], f.dbPath, f.drivesPath);
  const result = await syncReconcile(reconcile.c);

  expect(result).toMatchObject({
    truncated: false,
    skipped_conflicts: 1,
    missing_local: 1,
  });

  expect(result.queued.map((item) => item.local_path)).toEqual([localModified]);

  const db2 = new DatabaseSync(f.dbPath);

  const task = db2
    .prepare("SELECT task_type, status, local_path FROM task_queue WHERE id = ?")
    .get(result.queued[0]!.task_id) as { task_type: string; status: string; local_path: string };

  db2.close();
  expect(task).toEqual({ task_type: "upload", status: "pending", local_path: localModified });
});

it("validates sync command flags and optional filters", async () => {
  const f = fixture();

  const invalidState = wired(["conflict", "list"], f.dbPath, f.drivesPath);

  invalidState.c.inv.flags.state = "bogus";

  await expect(conflictList(invalidState.c)).rejects.toThrow("--state");

  const all = wired(["conflict", "list"], f.dbPath, f.drivesPath);

  expect(await conflictList(all.c)).toHaveLength(1);

  const combined = wired(
    ["conflict", "resolve", "notes.docx", "--keep-local"],
    f.dbPath,
    f.drivesPath,
  );

  await expect(conflictResolve(combined.c, "keep-local")).rejects.toThrow("Do not combine");

  const keepRemote = wired(
    ["conflict", "resolve", "notes.docx", "--keep-remote"],
    f.dbPath,
    f.drivesPath,
  );

  expect(await conflictResolve(keepRemote.c)).toMatchObject({ conflict_state: "keep_remote" });

  const saveAsNew = wired(
    ["conflict", "resolve", "notes.docx", "--save-as-new"],
    f.dbPath,
    f.drivesPath,
  );

  expect(await conflictResolve(saveAsNew.c)).toMatchObject({ conflict_state: "save_as_new" });

  const badStatus = wired(["sync", "tasks"], f.dbPath, f.drivesPath);

  badStatus.c.inv.flags.status = "nope";

  await expect(syncTasks(badStatus.c)).rejects.toThrow("--status");

  const allTasks = wired(["sync", "tasks"], f.dbPath, f.drivesPath);

  expect((await syncTasks(allTasks.c)).length).toBeGreaterThan(0);
});

it("reports missing databases across conflict and sync operations plus default paths", async () => {
  const root = mkdtempSync(join(tmpdir(), "cr-sync-missing-"));

  roots.push(root);

  const dbPath = join(root, "missing.db");
  const drivesPath = join(root, "missing-drives.json");
  const store = new SyncStore(dbPath, drivesPath);

  await expect(store.listConflicts()).rejects.toThrow("not found");
  await expect(store.getConflict("x")).rejects.toThrow("not found");
  await expect(store.retryTasks({ allFailed: true })).rejects.toThrow("not found");
  await expect(store.reconcileDrift()).rejects.toThrow("not found");
  await expect(store.resolveConflict("x", "keep-local")).rejects.toThrow("not found");

  const defaults = new SyncStore();

  expect(defaults.dbPath).toContain(".cloudreve");
  expect(defaults.drivesPath).toContain("drives.json");
});

it("handles malformed drive configs, missing drives, directories, missing files and extensionless conflict copies", async () => {
  const f = fixture();
  const directory = join(f.root, "folder-conflict");
  const missing = join(f.root, "missing-conflict");
  const noExt = join(f.root, "README");

  mkdirSync(directory);
  writeFileSync(noExt, "readme");
  writeFileSync(join(f.root, "__conflict__20260101000000_README"), "copy");
  writeFileSync(join(f.root, "__conflict__20260101000000_root"), "root-copy");

  const db = new DatabaseSync(f.dbPath);

  const insert = db.prepare(
    "INSERT INTO file_metadata (drive_id, is_folder, local_path, created_at, updated_at, etag, metadata, permissions, shared, size, conflict_state, local_updated_at, local_size) VALUES (?, 0, ?, 1, 2, 'etag', '{}', '', 0, 3, 'pending', 1, 3)",
  );

  insert.run("unknown-drive", directory);
  insert.run("drive-1", missing);
  insert.run("drive-1", noExt);
  insert.run("drive-1", "/");
  db.close();

  writeFileSync(f.drivesPath, "not json");

  const broken = wired(["sync", "status"], f.dbPath, f.drivesPath);
  const brokenStatus = await syncStatus(broken.c);

  expect(brokenStatus.drives).toEqual([]);

  expect(brokenStatus.conflicts.find((item) => item.local_path === directory)).toMatchObject({
    local_exists: true,
    is_folder: false,
  });

  expect(brokenStatus.conflicts.find((item) => item.local_path === missing)?.local_exists).toBe(
    false,
  );

  expect(brokenStatus.conflicts.find((item) => item.local_path === noExt)?.conflict_copies).toEqual(
    [join(f.root, "__conflict__20260101000000_README")],
  );

  expect(brokenStatus.conflicts.find((item) => item.local_path === "/")?.conflict_copies).toEqual(
    [],
  );

  writeFileSync(f.drivesPath, JSON.stringify({ drives: [{ id: "drive-1" }] }));

  const unnamed = await new SyncStore(f.dbPath, f.drivesPath).status();

  expect(unnamed.drives).toEqual([{ id: "drive-1", name: "drive-1" }]);

  writeFileSync(f.drivesPath, JSON.stringify({ drives: "bad" }));

  expect((await new SyncStore(f.dbPath, f.drivesPath).status()).drives).toEqual([]);
});

it("reconciles all-cancelled retries, skips active drift paths, and handles direct retry validation", async () => {
  const f = fixture();
  const db = new DatabaseSync(f.dbPath);

  db.prepare(
    "INSERT INTO task_queue (id, drive_id, task_type, local_path, status, error, created_at, updated_at) VALUES ('cancelled-1', 'drive-1', 'download', ?, 'cancelled', NULL, 1, 2)",
  ).run(join(f.root, "cancel.bin"));

  const localDrift = join(f.root, "active-drift.txt");

  writeFileSync(localDrift, "new");

  db.prepare(
    "INSERT INTO file_metadata (drive_id, is_folder, local_path, created_at, updated_at, etag, metadata, permissions, shared, size, conflict_state, local_updated_at, local_size) VALUES ('drive-1', 0, ?, 1, 2, 'e', '{}', '', 0, 3, NULL, 1, 1)",
  ).run(localDrift);

  db.prepare(
    "INSERT INTO task_queue (id, drive_id, task_type, local_path, status, error, created_at, updated_at) VALUES ('active-drift', 'drive-1', 'upload', ?, 'running', NULL, 1, 2)",
  ).run(localDrift);

  db.close();

  const store = new SyncStore(f.dbPath, f.drivesPath);
  const retried = await store.retryTasks({ allCancelled: true });

  expect(retried.retried).toBe(1);
  await expect(store.retryTasks({})).rejects.toThrow("Choose task IDs");

  await expect(store.retryTasks({ ids: ["cancelled-1"], allFailed: true })).rejects.toThrow(
    "Choose either",
  );

  const reconciled = await store.reconcileDrift();

  expect(reconciled.queued).toEqual([]);
  expect(reconciled.missing_local).toBe(0);
});

it("detects ambiguous conflicts by suffix and exact path disambiguation, and reports empty inventories", async () => {
  const f = fixture();
  const otherDir = join(f.root, "other");

  mkdirSync(otherDir);

  const other = join(otherDir, "notes.docx");

  writeFileSync(other, "other");

  const db = new DatabaseSync(f.dbPath);

  db.prepare(
    "INSERT INTO file_metadata (drive_id, is_folder, local_path, created_at, updated_at, etag, metadata, permissions, shared, size, conflict_state, local_updated_at, local_size) VALUES ('drive-1', 0, ?, 1, 2, 'e', '{}', '', 0, 5, 'pending', 1, 5)",
  ).run(other);

  db.close();

  const ambiguous = wired(["conflict", "show", "notes.docx"], f.dbPath, f.drivesPath);

  await expect(conflictShow(ambiguous.c)).rejects.toThrow("Multiple conflicts");

  const exact = wired(["conflict", "show", other], f.dbPath, f.drivesPath);

  expect((await conflictShow(exact.c)).local_path).toBe(other);

  const db2 = new DatabaseSync(f.dbPath);

  db2.exec("UPDATE file_metadata SET conflict_state = NULL");
  db2.close();

  const none = wired(["conflict", "list"], f.dbPath, f.drivesPath);

  expect(await conflictList(none.c)).toEqual([]);

  const showNone = wired(["conflict", "show", "anything"], f.dbPath, f.drivesPath);

  await expect(conflictShow(showNone.c)).rejects.toThrow("No conflicts found");
});

it("marks drift scans truncated when more than 500 tracked files need checking", async () => {
  const f = fixture();
  const db = new DatabaseSync(f.dbPath);

  db.exec("BEGIN");

  const insert = db.prepare(
    "INSERT INTO file_metadata (drive_id, is_folder, local_path, created_at, updated_at, etag, metadata, permissions, shared, size, conflict_state, local_updated_at, local_size) VALUES ('drive-1', 0, ?, 1, 2, 'e', '{}', '', 0, 3, NULL, 1, 1)",
  );

  for (let index = 0; index < 501; index++) {
    const path = join(f.root, `drift-${index}.txt`);

    writeFileSync(path, "x");
    insert.run(path);
  }

  db.exec("COMMIT");
  db.close();

  const report = await new SyncStore(f.dbPath, f.drivesPath).status();

  expect(report.drift.checked).toBe(500);
  expect(report.drift.truncated).toBe(true);
});
