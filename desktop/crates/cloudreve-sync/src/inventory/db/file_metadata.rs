use super::InventoryDb;
use crate::inventory::{ConflictState, FileMetadata, MetadataEntry};
use anyhow::{Context, Result};
use diesel::prelude::*;
use diesel::sql_types::Text;
use std::collections::{HashMap, HashSet};
use uuid::Uuid;

use crate::inventory::schema::file_metadata::{self, dsl as file_metadata_dsl};

impl InventoryDb {
    /// Insert file metadata entries in bulk, refreshing rows that already exist.
    ///
    /// The same local path is re-enumerated on every mount, remount and folder expansion, so a
    /// plain `INSERT` aborts the entire batch with `UNIQUE constraint failed:
    /// file_metadata.local_path` as soon as one of the paths is already known. The caller only
    /// logs that error while the placeholders have already been handed to the OS, which leaves
    /// the visible tree and the inventory disagreeing and makes later operations fail with
    /// `Path not exist: ent: file not found`.
    ///
    /// `created_at` and `conflict_state` are deliberately left untouched for existing rows:
    /// re-enumerating a path must not reset its age nor clear a conflict that still awaits the
    /// user's decision. Local snapshots keep the behaviour of `from_entry`.
    pub fn batch_insert(&self, entries: &[MetadataEntry]) -> Result<()> {
        if entries.is_empty() {
            return Ok(());
        }

        // Collapse repeated paths so a single batch never touches the same row twice.
        let mut seen: HashSet<&str> = HashSet::with_capacity(entries.len());
        let mut upserts: Vec<(NewFileMetadata, FileMetadataChangeset)> =
            Vec::with_capacity(entries.len());
        for entry in entries {
            if !seen.insert(entry.local_path.as_str()) {
                continue;
            }
            let mut changeset = FileMetadataChangeset::from_entry(entry)?;
            // Leaving this as None keeps the column out of the SET clause: re-enumerating a
            // path must not clear a conflict that is still waiting for the user's decision.
            changeset.conflict_state = None;
            upserts.push((NewFileMetadata::try_from(entry)?, changeset));
        }

        // A single multi-row `INSERT ... ON CONFLICT` is not expressible in Diesel's SQLite
        // backend, so the rows are upserted one by one inside one transaction (which is still
        // a single fsync per batch).
        let mut conn = self.connection()?;
        (&mut *conn)
            .transaction::<(), diesel::result::Error, _>(|tx_conn| {
                for (row, changeset) in &upserts {
                    diesel::insert_into(file_metadata::table)
                        .values(row)
                        .on_conflict(file_metadata::local_path)
                        .do_update()
                        .set(changeset)
                        .execute(tx_conn)?;
                }
                Ok(())
            })
            .context("Failed to batch upsert inventory metadata")?;
        Ok(())
    }

    /// Delete every inventory row belonging to a removed drive: file metadata,
    /// queued/finished tasks, upload sessions, and cached drive props.
    /// Runs in a single transaction so a drive is never half-removed.
    pub fn nuke_drive(&self, drive: &str) -> Result<()> {
        use crate::inventory::schema::{drive_props, task_queue, upload_sessions};

        let mut conn = self.connection()?;
        (&mut *conn)
            .transaction::<(), diesel::result::Error, _>(|tx| {
                diesel::delete(
                    file_metadata_dsl::file_metadata
                        .filter(file_metadata_dsl::drive_id.eq(drive)),
                )
                .execute(tx)?;
                diesel::delete(
                    task_queue::table.filter(task_queue::drive_id.eq(drive)),
                )
                .execute(tx)?;
                diesel::delete(
                    upload_sessions::table.filter(upload_sessions::drive_id.eq(drive)),
                )
                .execute(tx)?;
                diesel::delete(
                    drive_props::table.filter(drive_props::drive_id.eq(drive)),
                )
                .execute(tx)?;
                Ok(())
            })
            .context("Failed to delete inventory rows for drive")?;
        Ok(())
    }

    /// Insert a new file metadata entry
    pub fn insert(&self, entry: &MetadataEntry) -> Result<usize> {
        let mut conn = self.connection()?;
        let new_entry = NewFileMetadata::try_from(entry)?;
        diesel::insert_into(file_metadata::table)
            .values(&new_entry)
            .execute(&mut conn)
            .context("Failed to insert inventory metadata")
    }

    /// Update an existing file metadata entry by local path
    pub fn update(&self, entry: &MetadataEntry) -> Result<bool> {
        let mut conn = self.connection()?;
        let changeset = FileMetadataChangeset::from_entry(entry)?;
        let rows_affected = diesel::update(
            file_metadata_dsl::file_metadata
                .filter(file_metadata_dsl::local_path.eq(&entry.local_path)),
        )
        .set(changeset)
        .execute(&mut conn)
        .context("Failed to update inventory metadata")?;
        Ok(rows_affected > 0)
    }

    /// Insert or update a file metadata entry (upsert based on local_path)
    pub fn upsert(&self, entry: &MetadataEntry) -> Result<usize> {
        let mut conn = self.connection()?;
        let insert_data = NewFileMetadata::try_from(entry)?;
        let update_data = FileMetadataChangeset::from_entry(entry)?;

        diesel::insert_into(file_metadata::table)
            .values(&insert_data)
            .on_conflict(file_metadata::local_path)
            .do_update()
            .set(update_data)
            .execute(&mut conn)
            .context("Failed to upsert inventory metadata")
    }

    /// Query file metadata by local path
    pub fn query_by_path(&self, path: &str) -> Result<Option<FileMetadata>> {
        let mut conn = self.connection()?;
        let row = file_metadata_dsl::file_metadata
            .filter(file_metadata_dsl::local_path.eq(path))
            .first::<FileMetadataRow>(&mut conn)
            .optional()
            .context("Failed to query inventory metadata by path")?;

        row.map(FileMetadata::try_from).transpose()
    }

    /// Query direct children of a directory path for one drive.
    ///
    /// Rows are keyed by absolute `local_path`, so children of `parent` are the
    /// `parent/%` rows whose remaining path segment contains no further
    /// separator. Depth filtering happens in Rust because SQLite LIKE cannot
    /// express "exactly one path level".
    pub fn query_children(&self, drive_id: &str, parent: &str) -> Result<Vec<FileMetadata>> {
        let mut conn = self.connection()?;
        let prefix = format!("{}/%", parent.trim_end_matches('/'));
        let rows = file_metadata_dsl::file_metadata
            .filter(file_metadata_dsl::drive_id.eq(drive_id))
            .filter(file_metadata_dsl::local_path.like(&prefix))
            .load::<FileMetadataRow>(&mut conn)
            .context("Failed to query inventory children")?;

        let parent_len = parent.trim_end_matches('/').len() + 1;
        let real_prefix = format!("{}/", parent.trim_end_matches('/'));
        rows.into_iter()
            .map(FileMetadata::try_from)
            .filter(|meta| {
                meta.as_ref()
                    .map(|m| {
                        // LIKE treats `_`/`%` in the parent path as wildcards,
                        // so verify the textual prefix before the depth check.
                        m.local_path.starts_with(&real_prefix)
                            && !m.local_path[parent_len..].contains('/')
                    })
                    .unwrap_or(false)
            })
            .collect()
    }

    /// Query file metadata by id
    pub fn query_by_id(&self, id: i64) -> Result<Option<FileMetadata>> {
        let mut conn = self.connection()?;
        let row = file_metadata_dsl::file_metadata
            .filter(file_metadata_dsl::id.eq(id))
            .first::<FileMetadataRow>(&mut conn)
            .optional()
            .context("Failed to query inventory metadata by id")?;

        row.map(FileMetadata::try_from).transpose()
    }

    /// List all distinct drive IDs present in the inventory.
    pub fn list_drive_ids(&self) -> Result<Vec<String>> {
        let mut conn = self.connection()?;
        file_metadata_dsl::file_metadata
            .select(file_metadata_dsl::drive_id)
            .distinct()
            .load::<String>(&mut conn)
            .context("Failed to list inventory drive IDs")
    }

    /// Query files that are waiting for manual conflict resolution.
    ///
    /// `drive_id` is optional because the popup can show either a single drive
    /// or the aggregate status across all configured drives.
    pub fn query_pending_conflicts(&self, drive_id: Option<&str>) -> Result<Vec<FileMetadata>> {
        let mut conn = self.connection()?;
        let mut query = file_metadata_dsl::file_metadata
            .filter(
                file_metadata_dsl::conflict_state
                    .eq(Some(ConflictState::Pending.as_str().to_string())),
            )
            .into_boxed();

        if let Some(drive_id) = drive_id {
            query = query.filter(file_metadata_dsl::drive_id.eq(drive_id));
        }

        query
            .order(file_metadata_dsl::updated_at.desc())
            .load::<FileMetadataRow>(&mut conn)
            .context("Failed to query pending conflict metadata")?
            .into_iter()
            .map(FileMetadata::try_from)
            .collect()
    }

    /// Query files whose conflict_state carries an explicit resolution command
    /// (`keep_remote` from the CLI, or `override` left by an external caller).
    /// Used by the mount's reconciliation loop so state written directly to
    /// the inventory is acted on without waiting for a filesystem event.
    pub fn query_conflict_requests(&self, drive_id: Option<&str>) -> Result<Vec<FileMetadata>> {
        let mut conn = self.connection()?;
        let states = vec![
            ConflictState::KeepRemote.as_str().to_string(),
            ConflictState::SaveAsNew.as_str().to_string(),
            ConflictState::Override.as_str().to_string(),
        ];
        let mut query = file_metadata_dsl::file_metadata
            .filter(file_metadata_dsl::conflict_state.eq_any(states))
            .into_boxed();

        if let Some(drive_id) = drive_id {
            query = query.filter(file_metadata_dsl::drive_id.eq(drive_id));
        }

        query
            .order(file_metadata_dsl::updated_at.desc())
            .load::<FileMetadataRow>(&mut conn)
            .context("Failed to query conflict resolution requests")?
            .into_iter()
            .map(FileMetadata::try_from)
            .collect()
    }

    /// Batch delete file metadata by local path
    pub fn batch_delete_by_path(&self, paths: Vec<&str>) -> Result<bool> {
        if paths.is_empty() {
            return Ok(false);
        }

        let affected = {
            let mut conn = self.connection()?;
            (&mut *conn)
                .transaction::<i64, diesel::result::Error, _>(|tx_conn| {
                    let mut total: i64 = 0;
                    for path in &paths {
                        total += diesel::delete(
                            file_metadata_dsl::file_metadata
                                .filter(file_metadata_dsl::local_path.eq(path)),
                        )
                        .execute(tx_conn)? as i64;

                        let prefix = format!("{}/%", path);
                        total += diesel::delete(
                            file_metadata_dsl::file_metadata
                                .filter(file_metadata_dsl::local_path.like(&prefix)),
                        )
                        .execute(tx_conn)? as i64;
                    }
                    Ok(total)
                })
                .context("Failed to batch delete inventory metadata")?
        }; // conn is dropped here, releasing it back to the pool

        // Delete upload sessions - now safe to acquire a new connection
        self.batch_delete_upload_session_by_path(&paths)?;
        Ok(affected > 0)
    }

    /// Get total count of entries in the database
    pub fn count(&self) -> Result<i64> {
        let mut conn = self.connection()?;
        file_metadata_dsl::file_metadata
            .count()
            .get_result(&mut conn)
            .context("Failed to count inventory metadata")
    }

    /// Clear all entries from the database
    pub fn clear(&self) -> Result<()> {
        let mut conn = self.connection()?;
        diesel::delete(file_metadata::table)
            .execute(&mut conn)
            .context("Failed to clear inventory metadata")?;
        Ok(())
    }

    /// Rename or move a file/folder and update all its descendants.
    /// Uses two UPDATE queries: one for the exact path, one for descendants.
    /// Only replaces the prefix portion to avoid issues with duplicate path segments.
    ///
    /// Returns the number of rows updated.
    pub fn rename_path(&self, old_path: &str, new_path: &str) -> Result<usize> {
        if old_path == new_path {
            return Ok(0);
        }

        let mut conn = self.connection()?;
        let old_prefix = format!("{}{}", old_path, std::path::MAIN_SEPARATOR);
        let new_prefix = format!("{}{}", new_path, std::path::MAIN_SEPARATOR);
        let descendant_like = format!("{}%", old_prefix);
        let replaced_descendant_like = format!("{}%", new_prefix);

        let total = (&mut *conn)
            .transaction::<usize, diesel::result::Error, _>(|tx_conn| {
                // Replacing an existing file means its inventory identity is
                // superseded by the source identity. Remove the old destination
                // rows first; otherwise the exact-path UPDATE violates the
                // local_path UNIQUE constraint and the rename is never recorded.
                // Keep the destination rows when the source itself is untracked:
                // they still provide the overwrite version needed by a later upload.
                let source_tracked: i64 = file_metadata_dsl::file_metadata
                    .filter(file_metadata_dsl::local_path.eq(old_path))
                    .count()
                    .get_result(tx_conn)?;
                if source_tracked > 0 {
                    diesel::delete(
                        file_metadata_dsl::file_metadata
                            .filter(file_metadata_dsl::local_path.eq(new_path)),
                    )
                    .execute(tx_conn)?;
                    diesel::sql_query("DELETE FROM file_metadata WHERE local_path LIKE ?")
                        .bind::<Text, _>(&replaced_descendant_like)
                        .execute(tx_conn)?;
                }

                let exact = diesel::update(
                    file_metadata_dsl::file_metadata
                        .filter(file_metadata_dsl::local_path.eq(old_path)),
                )
                .set((file_metadata_dsl::local_path.eq(new_path),))
                .execute(tx_conn)?;

                let descendants = diesel::sql_query(
                    "UPDATE file_metadata \
                     SET local_path = ? || substr(local_path, length(?) + 1) \
                     WHERE local_path LIKE ?",
                )
                .bind::<Text, _>(&new_prefix)
                .bind::<Text, _>(&old_prefix)
                .bind::<Text, _>(&descendant_like)
                .execute(tx_conn)?;

                Ok(exact + descendants)
            })
            .context("Failed to rename metadata path")?;

        Ok(total)
    }

    /// Mark a file as conflicted by setting its conflict_state.
    /// Pass `None` to clear the conflict state.
    ///
    /// Returns true if a row was updated.
    pub fn mark_as_conflicted(&self, path: &str, state: Option<ConflictState>) -> Result<bool> {
        let mut conn = self.connection()?;
        let state_str = state.map(|s| s.as_str().to_string());
        let rows_affected = diesel::update(
            file_metadata_dsl::file_metadata.filter(file_metadata_dsl::local_path.eq(path)),
        )
        .set(file_metadata_dsl::conflict_state.eq(state_str))
        .execute(&mut conn)
        .context("Failed to update conflict state")?;
        Ok(rows_affected > 0)
    }
}

// =========================================================================
// Row Types
// =========================================================================

#[derive(Queryable)]
struct FileMetadataRow {
    id: i64,
    drive_id: String,
    is_folder: bool,
    local_path: String,
    created_at: i64,
    updated_at: i64,
    etag: String,
    metadata: String,
    props: Option<String>,
    permissions: String,
    shared: bool,
    size: i64,
    conflict_state: Option<String>,
    local_updated_at: Option<i64>,
    local_size: Option<i64>,
}

#[derive(Insertable)]
#[diesel(table_name = file_metadata)]
struct NewFileMetadata {
    drive_id: String,
    is_folder: bool,
    local_path: String,
    created_at: i64,
    updated_at: i64,
    etag: String,
    metadata: String,
    props: Option<String>,
    permissions: String,
    shared: bool,
    size: i64,
    conflict_state: Option<String>,
    local_updated_at: Option<i64>,
    local_size: Option<i64>,
}

#[derive(AsChangeset)]
#[diesel(table_name = file_metadata)]
struct FileMetadataChangeset {
    drive_id: String,
    is_folder: bool,
    updated_at: i64,
    etag: String,
    metadata: String,
    props: Option<String>,
    permissions: String,
    shared: bool,
    size: i64,
    /// Use Option<Option<String>> so that:
    /// - Some(None) explicitly sets conflict_state to NULL
    /// - Some(Some(value)) sets it to a value
    conflict_state: Option<Option<String>>,
    /// Local snapshots are only overwritten when the new entry carries one;
    /// entries built without snapshot info leave the stored value untouched.
    local_updated_at: Option<Option<i64>>,
    local_size: Option<Option<i64>>,
}

impl TryFrom<FileMetadataRow> for FileMetadata {
    type Error = anyhow::Error;

    fn try_from(row: FileMetadataRow) -> Result<Self> {
        let metadata_map: HashMap<String, String> =
            serde_json::from_str(&row.metadata).context("Failed to deserialize metadata column")?;
        let props_value = match row.props {
            Some(json) => {
                Some(serde_json::from_str(&json).context("Failed to deserialize props column")?)
            }
            None => None,
        };
        let conflict_state = row
            .conflict_state
            .as_deref()
            .and_then(ConflictState::from_str);

        Ok(FileMetadata {
            id: row.id,
            drive_id: Uuid::parse_str(&row.drive_id).context("Failed to parse drive_id column")?,
            is_folder: row.is_folder,
            local_path: row.local_path,
            created_at: row.created_at,
            updated_at: row.updated_at,
            etag: row.etag,
            metadata: metadata_map,
            props: props_value,
            permissions: row.permissions,
            shared: row.shared,
            size: row.size,
            conflict_state,
            local_updated_at: row.local_updated_at,
            local_size: row.local_size,
        })
    }
}

impl TryFrom<&MetadataEntry> for NewFileMetadata {
    type Error = anyhow::Error;

    fn try_from(entry: &MetadataEntry) -> Result<Self> {
        Ok(Self {
            drive_id: entry.drive_id.to_string(),
            is_folder: entry.is_folder,
            local_path: entry.local_path.clone(),
            created_at: entry.created_at,
            updated_at: entry.updated_at,
            etag: entry.etag.clone(),
            metadata: serde_json::to_string(&entry.metadata)
                .context("Failed to serialize metadata map")?,
            props: entry
                .props
                .as_ref()
                .map(|p| serde_json::to_string(p))
                .transpose()
                .context("Failed to serialize props field")?,
            permissions: entry.permissions.clone(),
            shared: entry.shared,
            size: entry.size,
            conflict_state: entry.conflict_state.map(|s| s.as_str().to_string()),
            local_updated_at: entry.local_updated_at,
            local_size: entry.local_size,
        })
    }
}

impl FileMetadataChangeset {
    fn from_entry(entry: &MetadataEntry) -> Result<Self> {
        Ok(Self {
            drive_id: entry.drive_id.to_string(),
            is_folder: entry.is_folder,
            updated_at: entry.updated_at,
            etag: entry.etag.clone(),
            metadata: serde_json::to_string(&entry.metadata)
                .context("Failed to serialize metadata map")?,
            props: entry
                .props
                .as_ref()
                .map(|p| serde_json::to_string(p))
                .transpose()
                .context("Failed to serialize props field")?,
            permissions: entry.permissions.clone(),
            shared: entry.shared,
            size: entry.size,
            // Use Some(...) to always update the column, even when clearing to NULL
            conflict_state: Some(entry.conflict_state.map(|s| s.as_str().to_string())),
            // Keep the stored snapshot when the entry carries none
            local_updated_at: entry.local_updated_at.map(Some),
            local_size: entry.local_size.map(Some),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::inventory::models::{DrivePropsUpdate, NewTaskRecord};
    use uuid::Uuid;

    fn test_db() -> (tempfile::TempDir, InventoryDb) {
        let dir = tempfile::tempdir().unwrap();
        let db = InventoryDb::with_path(dir.path().join("meta.db")).unwrap();
        (dir, db)
    }

    #[test]
    fn nuke_drive_clears_all_drive_scoped_tables() {
        let (_dir, db) = test_db();
        let drive_a = Uuid::new_v4().to_string();
        let drive_b = Uuid::new_v4().to_string();

        for drive in [&drive_a, &drive_b] {
            db.insert(&MetadataEntry::new(
                Uuid::parse_str(drive).unwrap(),
                format!("{drive}/file.txt"),
                false,
            ))
            .unwrap();
            db.insert_task_if_not_exist(&NewTaskRecord::new(
                format!("task-{drive}"),
                drive.clone(),
                "upload",
                format!("{drive}/file.txt"),
            ))
            .unwrap();
            db.upsert_drive_props(drive, DrivePropsUpdate {
                capacity: Some(None),
                ..Default::default()
            })
            .unwrap();
        }

        db.nuke_drive(&drive_a).unwrap();

        // Drive A: everything gone
        assert!(db
            .query_by_path(&format!("{drive_a}/file.txt"))
            .unwrap()
            .is_none());
        assert!(db
            .list_tasks(Some(&drive_a), None)
            .unwrap()
            .is_empty());
        assert!(!db.has_drive_props(&drive_a).unwrap());

        // Drive B: untouched
        assert!(db
            .query_by_path(&format!("{drive_b}/file.txt"))
            .unwrap()
            .is_some());
        assert_eq!(
            db.list_tasks(Some(&drive_b), None)
                .unwrap()
                .len(),
            1
        );
        assert!(db.has_drive_props(&drive_b).unwrap());
    }

    #[test]
    fn query_children_returns_direct_children_only() {
        let (_dir, db) = test_db();
        let drive = Uuid::new_v4().to_string();
        let root = "/store/dir";

        for (path, folder) in [
            ("/store/dir/a.txt", false),
            ("/store/dir/sub", true),
            ("/store/dir/sub/deep.txt", false),
            ("/store/other.txt", false),
        ] {
            db.insert(&MetadataEntry::new(
                Uuid::parse_str(&drive).unwrap(),
                path.to_string(),
                folder,
            ))
            .unwrap();
        }

        let children = db.query_children(&drive, root).unwrap();
        let mut names: Vec<String> = children
            .iter()
            .map(|m| m.local_path.clone())
            .collect();
        names.sort();
        assert_eq!(names, vec!["/store/dir/a.txt", "/store/dir/sub"]);
    }

    #[test]
    fn query_children_does_not_confuse_like_wildcards() {
        let (_dir, db) = test_db();
        let drive = Uuid::new_v4().to_string();

        // "a_b" contains a LIKE single-char wildcard; "aXb" must not be
        // absorbed as a child of "a_b".
        for path in ["/store/a_b/real.txt", "/store/aXb/phantom.txt"] {
            db.insert(&MetadataEntry::new(
                Uuid::parse_str(&drive).unwrap(),
                path.to_string(),
                false,
            ))
            .unwrap();
        }

        let children = db.query_children(&drive, "/store/a_b").unwrap();
        assert_eq!(children.len(), 1);
        assert_eq!(children[0].local_path, "/store/a_b/real.txt");
    }

    fn metadata_entry(local_path: &str, etag: &str, size: i64) -> MetadataEntry {
        MetadataEntry::new(Uuid::new_v4(), local_path, false)
            .with_etag(etag)
            .with_size(size)
            .with_created_at(1_700_000_000)
            .with_updated_at(1_700_000_000)
    }

    #[test]
    fn query_conflict_requests_only_returns_external_resolution_states() {
        let (_dir, db) = test_db();
        let drive = Uuid::new_v4().to_string();
        let pending = "/store/pending.txt";
        let override_path = "/store/override.txt";
        let keep_remote = "/store/keep-remote.txt";
        let save_as_new = "/store/save-as-new.txt";
        for path in [pending, override_path, keep_remote, save_as_new] {
            db.insert(&MetadataEntry::new(
                Uuid::parse_str(&drive).unwrap(),
                path.to_string(),
                false,
            ))
            .unwrap();
        }
        db.mark_as_conflicted(pending, Some(ConflictState::Pending))
            .unwrap();
        db.mark_as_conflicted(override_path, Some(ConflictState::Override))
            .unwrap();
        db.mark_as_conflicted(keep_remote, Some(ConflictState::KeepRemote))
            .unwrap();
        db.mark_as_conflicted(save_as_new, Some(ConflictState::SaveAsNew))
            .unwrap();

        let requests = db.query_conflict_requests(Some(&drive)).unwrap();
        let mut paths: Vec<String> = requests.into_iter().map(|m| m.local_path).collect();
        paths.sort();
        let mut expected = vec![
            keep_remote.to_string(),
            override_path.to_string(),
            save_as_new.to_string(),
        ];
        expected.sort();
        assert_eq!(paths, expected);
    }

    #[test]
    fn requeue_task_resets_failed_and_cancelled_tasks_to_pending() {
        let (_dir, db) = test_db();
        let drive = Uuid::new_v4().to_string();
        db.insert_task_if_not_exist(&NewTaskRecord::new(
            "task-failed",
            drive.clone(),
            "upload",
            "/store/a.bin",
        ))
        .unwrap();
        db.update_task(
            "task-failed",
            crate::inventory::TaskUpdate {
                status: Some(crate::inventory::TaskStatus::Failed),
                progress: Some(0.5),
                processed_bytes: Some(10),
                error: Some(Some("boom".to_string())),
                ..Default::default()
            },
        )
        .unwrap();

        assert!(db.requeue_task("task-failed").unwrap());
        let task = db
            .list_tasks_by_ids(&["task-failed".to_string()])
            .unwrap()
            .pop()
            .unwrap();
        assert_eq!(task.status, crate::inventory::TaskStatus::Pending);
        assert_eq!(task.progress, 0.0);
        assert_eq!(task.processed_bytes, 0);
        assert_eq!(task.error, None);
        assert!(!db.requeue_task("task-failed").unwrap());
    }

    #[test]
    fn batch_insert_refreshes_existing_paths_instead_of_failing() {
        let (_dir, db) = test_db();
        let path = r"C:\drive\个人\软件\linux\wps";

        db.batch_insert(&[
            metadata_entry(path, "etag-1", 10),
            metadata_entry(r"C:\drive\个人", "etag-1", 0),
        ])
        .unwrap();

        // Re-enumerating a folder that is already known must refresh the entry instead of
        // aborting the batch, which is what used to happen on the second enumeration.
        db.batch_insert(&[metadata_entry(path, "etag-2", 42)])
            .unwrap();

        let row = db.query_by_path(path).unwrap().expect("row must exist");
        assert_eq!(row.etag, "etag-2");
        assert_eq!(row.size, 42);
        assert_eq!(row.created_at, 1_700_000_000, "created_at is preserved");
        assert_eq!(db.count().unwrap(), 2, "no duplicate rows");
    }

    #[test]
    fn batch_insert_keeps_pending_conflict_state() {
        let (_dir, db) = test_db();
        let path = r"C:\drive\doc.txt";

        db.batch_insert(&[metadata_entry(path, "etag-1", 10)])
            .unwrap();
        db.mark_as_conflicted(path, Some(ConflictState::Pending))
            .unwrap();

        db.batch_insert(&[metadata_entry(path, "etag-2", 11)])
            .unwrap();

        let row = db.query_by_path(path).unwrap().unwrap();
        assert_eq!(row.etag, "etag-2");
        assert_eq!(row.conflict_state, Some(ConflictState::Pending));
    }

    #[test]
    fn rename_path_replaces_existing_destination_and_descendants() {
        let (_dir, db) = test_db();
        let drive = Uuid::new_v4();
        let sep = std::path::MAIN_SEPARATOR;
        let source = format!("{sep}store{sep}source");
        let source_child = format!("{source}{sep}child.txt");
        let target = format!("{sep}store{sep}target");
        let target_child = format!("{target}{sep}child.txt");
        for (path, etag) in [
            (source.as_str(), "source-dir"),
            (source_child.as_str(), "source-child"),
            (target.as_str(), "target-dir"),
            (target_child.as_str(), "target-child"),
        ] {
            db.insert(&MetadataEntry::new(drive, path, true).with_etag(etag))
                .unwrap();
        }

        let moved = db.rename_path(&source, &target).unwrap();

        assert_eq!(moved, 2);
        assert!(db.query_by_path(&source).unwrap().is_none());
        assert!(db.query_by_path(&source_child).unwrap().is_none());
        assert_eq!(
            db.query_by_path(&target).unwrap().unwrap().etag,
            "source-dir"
        );
        assert_eq!(
            db.query_by_path(&target_child).unwrap().unwrap().etag,
            "source-child"
        );
        assert_eq!(db.count().unwrap(), 2);
    }

    #[test]
    fn rename_path_from_untracked_source_preserves_destination_version() {
        let (_dir, db) = test_db();
        let drive = Uuid::new_v4();
        let sep = std::path::MAIN_SEPARATOR;
        let source = format!("{sep}store{sep}source");
        let target = format!("{sep}store{sep}target");
        db.insert(&MetadataEntry::new(drive, &target, false).with_etag("target"))
            .unwrap();

        let moved = db.rename_path(&source, &target).unwrap();

        assert_eq!(moved, 0);
        assert_eq!(
            db.query_by_path(&target).unwrap().unwrap().etag,
            "target"
        );
    }
}
