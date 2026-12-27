import { randomUUID } from "node:crypto";
import { existsSync, readFileSync, readdirSync, statSync } from "node:fs";
import { homedir } from "node:os";
import { basename, dirname, extname, join } from "node:path";
import { CliError } from "../output/errors.js";

type SqlValue = string | number | null;

type SqlRow = Record<string, unknown>;

interface Statement {
  all(...params: SqlValue[]): SqlRow[];
  get(...params: SqlValue[]): SqlRow | undefined;
  run(...params: SqlValue[]): { changes: number | bigint };
}

interface Database {
  exec(sql: string): void;
  prepare(sql: string): Statement;
  close(): void;
}

async function openDatabase(path: string, readOnly: boolean): Promise<Database> {
  const isBun = typeof (globalThis as { Bun?: unknown }).Bun !== "undefined";

  try {
    if (isBun) {
      const specifier = "bun:" + "sqlite";

      const module = (await import(/* @vite-ignore */ specifier)) as {
        Database: new (path: string, options?: { readonly?: boolean }) => Database;
      };

      return readOnly ? new module.Database(path, { readonly: true }) : new module.Database(path);
    }

    const specifier = "node:" + "sqlite";

    const module = (await import(/* @vite-ignore */ specifier)) as {
      DatabaseSync: new (path: string, options?: { readOnly?: boolean }) => Database;
    };

    return new module.DatabaseSync(path, { readOnly });
  } catch (error) {
    throw new CliError(
      "sync",
      `Cannot open the desktop sync database at ${path}: ${error instanceof Error ? error.message : String(error)}`,
      1,
    );
  }
}

export interface SyncConflict {
  id: number;
  drive_id: string;
  drive_name?: string;
  local_path: string;
  conflict_state: string;
  is_folder: boolean;
  size: number;
  updated_at: number;
  local_exists: boolean;
  local_size?: number;
  local_updated_at?: number;
  conflict_copies: string[];
}

export type ConflictAction = "keep-local" | "keep-remote" | "save-as-new";

export interface SyncTask {
  id: string;
  drive_id: string;
  task_type: string;
  local_path: string;
  status: string;
  progress: number;
  total_bytes: number;
  processed_bytes: number;
  error: string | null;
  created_at: number;
  updated_at: number;
}

export interface SyncDriftEntry {
  local_path: string;
  reason: "modified" | "missing";
  local_size?: number;
  recorded_size?: number;
  local_mtime_ms?: number;
  recorded_mtime_ms?: number;
}

export interface SyncStatus {
  database: { path: string; exists: boolean; drives_path: string };
  drives: { id: string; name: string; sync_path?: string; remote_path?: string }[];
  conflicts: SyncConflict[];
  tasks: {
    active: SyncTask[];
    failed: SyncTask[];
    cancelled: SyncTask[];
    recent: SyncTask[];
  };
  drift: {
    checked: number;
    truncated: boolean;
    entries: SyncDriftEntry[];
  };
  issues: {
    pending_conflicts: number;
    failed_tasks: number;
    cancelled_tasks: number;
    modified_local: number;
    missing_local: number;
  };
}

export interface ConflictResolution {
  conflict: SyncConflict;
  action: ConflictAction;
  conflict_state: string;
  upload_task_id?: string;
  note: string;
}

export interface SyncTaskOutcome {
  id: string;
  status: "queued" | "skipped-active";
  local_path: string;
  task_type: string;
  active_task_id?: string;
}

export interface SyncRetryResult {
  retried: number;
  skipped: number;
  outcomes: SyncTaskOutcome[];
}

export interface ReconcileResult {
  checked: number;
  truncated: boolean;
  queued: { task_id: string; local_path: string; drive_id: string }[];
  skipped_conflicts: number;
  missing_local: number;
}

const TASK_STATUS_ACTIVE = new Set(["pending", "running"]);

function number(value: unknown): number {
  return typeof value === "bigint" ? Number(value) : Number(value ?? 0);
}

function bool(value: unknown): boolean {
  return value === true || value === 1 || value === "1";
}

function text(value: unknown): string {
  return value === null || value === undefined ? "" : String(value);
}

function findConflictCopies(localPath: string): string[] {
  const directory = dirname(localPath);
  const name = basename(localPath);
  const ext = extname(name);
  const stem = ext ? name.slice(0, -ext.length) : name;

  if (!stem || !existsSync(directory)) {
    return [];
  }

  try {
    return readdirSync(directory)
      .filter((entry) => entry.startsWith("__conflict__") && entry.includes(`_${stem}`))
      .sort()
      .map((entry) => join(directory, entry));
  } catch {
    return [];
  }
}

function mapConflict(row: SqlRow): SyncConflict {
  const localPath = text(row.local_path);
  let localExists = false;
  let localSize: number | undefined;
  let localUpdatedAt: number | undefined;

  try {
    const info = statSync(localPath);

    localExists = info.isFile() || info.isDirectory();

    if (info.isFile()) {
      localSize = info.size;
      localUpdatedAt = Math.trunc(info.mtimeMs);
    }
  } catch {
    localExists = false;
  }

  return {
    id: number(row.id),
    drive_id: text(row.drive_id),
    local_path: localPath,
    conflict_state: text(row.conflict_state),
    is_folder: bool(row.is_folder),
    size: number(row.size),
    updated_at: number(row.updated_at),
    local_exists: localExists,
    ...(localSize !== undefined ? { local_size: localSize } : {}),
    ...(localUpdatedAt !== undefined ? { local_updated_at: localUpdatedAt } : {}),
    conflict_copies: findConflictCopies(localPath),
  };
}

function mapTask(row: SqlRow): SyncTask {
  return {
    id: text(row.id),
    drive_id: text(row.drive_id),
    task_type: text(row.task_type),
    local_path: text(row.local_path),
    status: text(row.status),
    progress: number(row.progress),
    total_bytes: number(row.total_bytes),
    processed_bytes: number(row.processed_bytes),
    error: row.error === null || row.error === undefined ? null : text(row.error),
    created_at: number(row.created_at),
    updated_at: number(row.updated_at),
  };
}

function readDrives(path: string) {
  if (!existsSync(path)) {
    return [];
  }

  try {
    const parsed = JSON.parse(readFileSync(path, "utf8")) as {
      drives?: { id?: string; name?: string; sync_path?: string; remote_path?: string }[];
    };

    return Array.isArray(parsed.drives)
      ? parsed.drives
          .filter((drive) => typeof drive?.id === "string" && drive.id)
          .map((drive) => ({
            id: drive.id!,
            name: drive.name ?? drive.id!,
            ...(typeof drive.sync_path === "string" ? { sync_path: drive.sync_path } : {}),
            ...(typeof drive.remote_path === "string" ? { remote_path: drive.remote_path } : {}),
          }))
      : [];
  } catch {
    return [];
  }
}

/** Local desktop-sync inventory access for CLI status and conflict resolution. */
export class SyncStore {
  readonly dbPath: string;
  readonly drivesPath: string;

  constructor(dbPath?: string, drivesPath?: string) {
    this.dbPath = dbPath ?? join(homedir(), ".cloudreve", "meta.db");
    this.drivesPath = drivesPath ?? join(dirname(this.dbPath), "drives.json");
  }

  async listConflicts(): Promise<SyncConflict[]> {
    if (!existsSync(this.dbPath)) {
      throw new CliError("sync", `Desktop sync database not found: ${this.dbPath}`, 1);
    }

    const db = await openDatabase(this.dbPath, true);

    try {
      const rows = db
        .prepare(
          "SELECT id, drive_id, local_path, conflict_state, is_folder, size, updated_at FROM file_metadata WHERE conflict_state IS NOT NULL ORDER BY updated_at DESC",
        )
        .all();

      return this.decorate(rows.map(mapConflict));
    } finally {
      db.close();
    }
  }

  private decorate(conflicts: SyncConflict[]): SyncConflict[] {
    const drives = readDrives(this.drivesPath);
    const names = new Map(drives.map((drive) => [drive.id, drive.name]));

    return conflicts.map((conflict) => {
      const driveName = names.get(conflict.drive_id);

      return driveName ? { ...conflict, drive_name: driveName } : conflict;
    });
  }

  private queryDrift(db: Database): {
    checked: number;
    truncated: boolean;
    entries: SyncDriftEntry[];
  } {
    const inventoryRows = db
      .prepare(
        "SELECT local_path, local_size, local_updated_at FROM file_metadata WHERE is_folder = 0 AND local_size IS NOT NULL AND local_updated_at IS NOT NULL ORDER BY updated_at DESC LIMIT 500",
      )
      .all();

    const totalInventory = number(
      db
        .prepare(
          "SELECT COUNT(*) AS count FROM file_metadata WHERE is_folder = 0 AND local_size IS NOT NULL AND local_updated_at IS NOT NULL",
        )
        .get()?.count,
    );

    const entries: SyncDriftEntry[] = [];

    for (const row of inventoryRows) {
      const localPath = text(row.local_path);
      const recordedSize = number(row.local_size);
      const recordedMtime = number(row.local_updated_at);
      let info;

      try {
        info = statSync(localPath);
      } catch {
        entries.push({
          local_path: localPath,
          reason: "missing",
          recorded_size: recordedSize,
          recorded_mtime_ms: recordedMtime,
        });

        continue;
      }

      if (!info.isFile()) {
        continue;
      }

      if (info.size !== recordedSize || Math.trunc(info.mtimeMs) !== recordedMtime) {
        entries.push({
          local_path: localPath,
          reason: "modified",
          local_size: info.size,
          recorded_size: recordedSize,
          local_mtime_ms: Math.trunc(info.mtimeMs),
          recorded_mtime_ms: recordedMtime,
        });
      }
    }

    return {
      checked: inventoryRows.length,
      truncated: totalInventory > inventoryRows.length,
      entries,
    };
  }

  async status(): Promise<SyncStatus> {
    const drives = readDrives(this.drivesPath);

    const empty: SyncStatus = {
      database: {
        path: this.dbPath,
        exists: existsSync(this.dbPath),
        drives_path: this.drivesPath,
      },
      drives,
      conflicts: [],
      tasks: { active: [], failed: [], cancelled: [], recent: [] },
      drift: { checked: 0, truncated: false, entries: [] },
      issues: {
        pending_conflicts: 0,
        failed_tasks: 0,
        cancelled_tasks: 0,
        modified_local: 0,
        missing_local: 0,
      },
    };

    if (!empty.database.exists) {
      return empty;
    }

    const db = await openDatabase(this.dbPath, true);

    try {
      const conflictRows = db
        .prepare(
          "SELECT id, drive_id, local_path, conflict_state, is_folder, size, updated_at FROM file_metadata WHERE conflict_state IS NOT NULL ORDER BY updated_at DESC",
        )
        .all();

      const taskRows = db
        .prepare(
          "SELECT id, drive_id, task_type, local_path, status, progress, total_bytes, processed_bytes, error, created_at, updated_at FROM task_queue ORDER BY updated_at DESC LIMIT 200",
        )
        .all();

      const conflicts = this.decorate(conflictRows.map(mapConflict));
      const tasks = taskRows.map(mapTask);
      const active = tasks.filter((task) => TASK_STATUS_ACTIVE.has(task.status));
      const failed = tasks.filter((task) => task.status === "failed");
      const cancelled = tasks.filter((task) => task.status === "cancelled");
      const recent = tasks.filter((task) => !TASK_STATUS_ACTIVE.has(task.status)).slice(0, 25);
      const drift = this.queryDrift(db);

      return {
        database: empty.database,
        drives,
        conflicts,
        tasks: { active, failed, cancelled, recent },
        drift,
        issues: {
          pending_conflicts: conflicts.filter((item) => item.conflict_state === "pending").length,
          failed_tasks: failed.length,
          cancelled_tasks: cancelled.length,
          modified_local: drift.entries.filter((entry) => entry.reason === "modified").length,
          missing_local: drift.entries.filter((entry) => entry.reason === "missing").length,
        },
      };
    } finally {
      db.close();
    }
  }

  async getConflict(target: string): Promise<SyncConflict> {
    if (!existsSync(this.dbPath)) {
      throw new CliError("sync", `Desktop sync database not found: ${this.dbPath}`, 1);
    }

    const db = await openDatabase(this.dbPath, true);

    try {
      const { conflict } = this.findConflict(db, target);

      return this.decorate([conflict])[0]!;
    } finally {
      db.close();
    }
  }

  async retryTasks(options: {
    ids?: string[];
    allFailed?: boolean;
    allCancelled?: boolean;
  }): Promise<SyncRetryResult> {
    if (!existsSync(this.dbPath)) {
      throw new CliError("sync", `Desktop sync database not found: ${this.dbPath}`, 1);
    }

    const ids = [...new Set(options.ids ?? [])];

    if (!options.allFailed && !options.allCancelled && ids.length === 0) {
      throw new CliError("usage", "Choose task IDs, --all-failed or --all-cancelled");
    }

    if (
      [options.allFailed, options.allCancelled].filter(Boolean).length + (ids.length ? 1 : 0) >
      1
    ) {
      throw new CliError(
        "usage",
        "Choose either explicit task IDs, --all-failed or --all-cancelled",
      );
    }

    const db = await openDatabase(this.dbPath, false);
    const outcomes: SyncTaskOutcome[] = [];

    try {
      db.exec("BEGIN IMMEDIATE");

      try {
        const now = Math.floor(Date.now() / 1000);

        let candidates: SqlRow[] = db
          .prepare(
            "SELECT id, drive_id, task_type, local_path, status, progress, total_bytes, processed_bytes, error, created_at, updated_at FROM task_queue WHERE status IN ('failed', 'cancelled') ORDER BY updated_at DESC",
          )
          .all();

        if (ids.length) {
          const byId = new Map(candidates.map((row) => [text(row.id), row]));

          candidates = ids.map((id) => {
            const row = byId.get(id);

            if (!row) {
              throw new CliError("sync", `Task '${id}' is not a failed or cancelled sync task`, 1);
            }

            return row;
          });
        } else if (options.allFailed) {
          candidates = candidates.filter((row) => text(row.status) === "failed");
        } else {
          candidates = candidates.filter((row) => text(row.status) === "cancelled");
        }

        for (const row of candidates) {
          const id = text(row.id);
          const driveId = text(row.drive_id);
          const taskType = text(row.task_type);
          const localPath = text(row.local_path);

          const active = db
            .prepare(
              "SELECT id FROM task_queue WHERE drive_id = ? AND task_type = ? AND local_path = ? AND status IN ('pending', 'running') AND id != ? LIMIT 1",
            )
            .get(driveId, taskType, localPath, id);

          if (active) {
            outcomes.push({
              id,
              status: "skipped-active",
              local_path: localPath,
              task_type: taskType,
              active_task_id: text(active.id),
            });

            continue;
          }

          db.prepare(
            "UPDATE task_queue SET status = 'pending', progress = 0, processed_bytes = 0, error = NULL, updated_at = ? WHERE id = ?",
          ).run(now, id);

          outcomes.push({
            id,
            status: "queued",
            local_path: localPath,
            task_type: taskType,
          });
        }

        db.exec("COMMIT");
      } catch (error) {
        db.exec("ROLLBACK");

        throw error;
      }
    } finally {
      db.close();
    }

    const retried = outcomes.filter((item) => item.status === "queued").length;

    return { retried, skipped: outcomes.length - retried, outcomes };
  }

  async reconcileDrift(): Promise<ReconcileResult> {
    if (!existsSync(this.dbPath)) {
      throw new CliError("sync", `Desktop sync database not found: ${this.dbPath}`, 1);
    }

    const db = await openDatabase(this.dbPath, false);
    const queued: ReconcileResult["queued"] = [];
    let skippedConflicts = 0;
    let missingLocal = 0;

    try {
      db.exec("BEGIN IMMEDIATE");

      try {
        const drift = this.queryDrift(db);
        const now = Math.floor(Date.now() / 1000);

        for (const entry of drift.entries) {
          if (entry.reason === "missing") {
            missingLocal++;
            continue;
          }

          const metadata = db
            .prepare("SELECT id, drive_id, conflict_state FROM file_metadata WHERE local_path = ?")
            .get(entry.local_path);

          if (
            metadata &&
            metadata.conflict_state !== null &&
            metadata.conflict_state !== undefined
          ) {
            skippedConflicts++;
            continue;
          }

          const driveId = metadata ? text(metadata.drive_id) : "";

          if (!driveId) {
            continue;
          }

          const active = db
            .prepare(
              "SELECT id FROM task_queue WHERE drive_id = ? AND task_type = 'upload' AND local_path = ? AND status IN ('pending', 'running') LIMIT 1",
            )
            .get(driveId, entry.local_path);

          if (active) {
            continue;
          }

          const taskId = randomUUID();

          db.prepare(
            "INSERT INTO task_queue (id, drive_id, task_type, local_path, status, progress, total_bytes, processed_bytes, priority, custom_state, error, created_at, updated_at) VALUES (?, ?, 'upload', ?, 'pending', 0, ?, 0, 0, NULL, NULL, ?, ?)",
          ).run(taskId, driveId, entry.local_path, entry.local_size ?? 0, now, now);

          queued.push({ task_id: taskId, local_path: entry.local_path, drive_id: driveId });
        }

        db.exec("COMMIT");

        return {
          checked: drift.checked,
          truncated: drift.truncated,
          queued,
          skipped_conflicts: skippedConflicts,
          missing_local: missingLocal,
        };
      } catch (error) {
        db.exec("ROLLBACK");

        throw error;
      }
    } finally {
      db.close();
    }
  }

  async listTasks(status?: string): Promise<SyncTask[]> {
    if (!existsSync(this.dbPath)) {
      throw new CliError("sync", `Desktop sync database not found: ${this.dbPath}`, 1);
    }

    const db = await openDatabase(this.dbPath, true);

    try {
      const rows = status
        ? db
            .prepare(
              "SELECT id, drive_id, task_type, local_path, status, progress, total_bytes, processed_bytes, error, created_at, updated_at FROM task_queue WHERE status = ? ORDER BY updated_at DESC LIMIT 200",
            )
            .all(status)
        : db
            .prepare(
              "SELECT id, drive_id, task_type, local_path, status, progress, total_bytes, processed_bytes, error, created_at, updated_at FROM task_queue ORDER BY updated_at DESC LIMIT 200",
            )
            .all();

      return rows.map(mapTask);
    } finally {
      db.close();
    }
  }

  private findConflict(db: Database, target: string): { row: SqlRow; conflict: SyncConflict } {
    const rows = db
      .prepare(
        "SELECT id, drive_id, local_path, conflict_state, is_folder, size, updated_at FROM file_metadata WHERE conflict_state IS NOT NULL ORDER BY updated_at DESC",
      )
      .all();

    if (!rows.length) {
      throw new CliError("conflict", "No conflicts found in the desktop sync inventory", 1);
    }

    const id = /^\d+$/.test(target) ? Number(target) : undefined;

    const matches = rows.filter((row) => {
      if (id !== undefined && number(row.id) === id) {
        return true;
      }

      const path = text(row.local_path);

      return path === target || path.endsWith("/" + target) || path.endsWith("\\" + target);
    });

    if (!matches.length) {
      throw new CliError("conflict", `No conflict matches '${target}'`, 1);
    }

    if (matches.length > 1) {
      const exact = matches.filter((row) => text(row.local_path) === target);

      if (exact.length !== 1) {
        throw new CliError(
          "conflict",
          `Multiple conflicts match '${target}'; use the numeric conflict id or full path`,
          1,
        );
      }

      return {
        row: exact[0]!,
        conflict: mapConflict(exact[0]!),
      };
    }

    return { row: matches[0]!, conflict: mapConflict(matches[0]!) };
  }

  async resolveConflict(target: string, action: ConflictAction): Promise<ConflictResolution> {
    if (!existsSync(this.dbPath)) {
      throw new CliError("sync", `Desktop sync database not found: ${this.dbPath}`, 1);
    }

    const db = await openDatabase(this.dbPath, false);

    try {
      db.exec("BEGIN IMMEDIATE");

      try {
        const { conflict } = this.findConflict(db, target);
        const now = Math.floor(Date.now() / 1000);

        if (action === "keep-local") {
          db.prepare("UPDATE file_metadata SET conflict_state = 'override' WHERE id = ?").run(
            conflict.id,
          );

          const active = db
            .prepare(
              "SELECT id FROM task_queue WHERE drive_id = ? AND task_type = 'upload' AND local_path = ? AND status IN ('pending', 'running') LIMIT 1",
            )
            .get(conflict.drive_id, conflict.local_path);

          const taskId = active ? text(active.id) : randomUUID();

          if (active) {
            db.prepare(
              "UPDATE task_queue SET status = 'pending', progress = 0, processed_bytes = 0, error = NULL, updated_at = ? WHERE id = ?",
            ).run(now, taskId);
          } else {
            db.prepare(
              "INSERT INTO task_queue (id, drive_id, task_type, local_path, status, progress, total_bytes, processed_bytes, priority, custom_state, error, created_at, updated_at) VALUES (?, ?, 'upload', ?, 'pending', 0, 0, 0, 0, NULL, NULL, ?, ?)",
            ).run(taskId, conflict.drive_id, conflict.local_path, now, now);
          }

          db.exec("COMMIT");

          return {
            conflict,
            action,
            conflict_state: "override",
            upload_task_id: taskId,
            note: "Local file queued to overwrite the remote version; the desktop app picks this up on its next sync pass.",
          };
        }

        const nextState = action === "save-as-new" ? "save_as_new" : "keep_remote";

        db.prepare("UPDATE file_metadata SET conflict_state = ? WHERE id = ?").run(
          nextState,
          conflict.id,
        );

        db.prepare(
          "UPDATE task_queue SET status = 'cancelled', updated_at = ? WHERE drive_id = ? AND task_type = 'upload' AND local_path = ? AND status IN ('pending', 'running')",
        ).run(now, conflict.drive_id, conflict.local_path);

        db.exec("COMMIT");

        return {
          conflict,
          action,
          conflict_state: nextState,
          note:
            action === "save-as-new"
              ? "Local copy will be moved aside as a new file while the remote version is restored at the original path."
              : "Remote version selected; the desktop sync planner will discard the local copy on its next pass without racing the file watcher.",
        };
      } catch (error) {
        db.exec("ROLLBACK");

        throw error;
      }
    } finally {
      db.close();
    }
  }
}
