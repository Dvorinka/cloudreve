use crate::{
    cfapi::{
        filter::ticket,
        placeholder::{LocalFileInfo, OpenOptions, PinState, exclude_from_sync},
    },
    drive::{
        ignore::{self, IgnoreMatcher},
        mounts::Mount,
        placeholder::CrPlaceholder,
        sync::{GroupedFsEvents, SyncMode, local_snapshot_differs},
        utils::{local_path_to_cr_uri, notify_shell_change},
    },
    inventory::ConflictState,
    tasks::TaskPayload,
    utils::toast,
};
#[cfg(windows)]
use crate::cfapi::utility::WriteAt;
use anyhow::{Context, Result};
use bytes::Bytes;
use cloudreve_api::{
    ApiError,
    api::{AclApi, ActivityApi, ExplorerApi, ShareApi, explorer::ExplorerApiExt},
    error::ErrorCode,
    models::{
        explorer::{
            DeleteFileService, FileResponse, FileURLService, GetFileInfoService,
            ListFileService, ListResponse, MoveFileService, RenameFileService, metadata,
        },
        share::ShareCreateService,
        uri::CrUri,
        user::Token,
    },
};
use notify_debouncer_full::notify::{
    Event, EventKind,
    event::{CreateKind, ModifyKind, RemoveKind, RenameMode},
};
use std::{
    collections::{HashMap, HashSet, VecDeque},
    ops::Range,
    path::{Path, PathBuf},
    time::Duration,
};
use tokio::sync::oneshot::Sender;
use uuid::Uuid;
#[cfg(windows)]
use windows::Win32::UI::Shell::SHCNE_ATTRIBUTES;
#[cfg(not(windows))]
const SHCNE_ATTRIBUTES: u32 = 0;
const PAGE_SIZE: i32 = 1000;

/// Generate a unique filename by appending a counter suffix before the extension.
/// For example: "document.txt" -> "document (1).txt", "document (2).txt", etc.
/// For files without extension: "README" -> "README (1)", "README (2)", etc.
fn generate_unique_filename(original_path: &Path) -> PathBuf {
    let parent = original_path.parent().unwrap_or(Path::new(""));
    let stem = original_path
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("file");
    let extension = original_path.extension().and_then(|e| e.to_str());

    let mut counter = 1;
    loop {
        let new_name = match extension {
            Some(ext) => format!("{} ({}).{}", stem, counter, ext),
            None => format!("{} ({})", stem, counter),
        };
        let new_path = parent.join(&new_name);
        if !new_path.exists() {
            return new_path;
        }
        counter += 1;
        // Safety limit to prevent infinite loop
        if counter > 10000 {
            // Fallback to timestamp-based name
            let timestamp = std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .map(|d| d.as_millis())
                .unwrap_or(0);
            let fallback_name = match extension {
                Some(ext) => format!("{}_{}.{}", stem, timestamp, ext),
                None => format!("{}_{}", stem, timestamp),
            };
            return parent.join(fallback_name);
        }
    }
}

#[derive(Debug, Clone)]
pub struct GetPlacehodlerResult {
    pub files: Vec<FileResponse>,
    pub local_path: PathBuf,
    pub remote_path: CrUri,
}

/// Messages sent from OS threads (SyncFilter callbacks) to the async processing task
///
/// # Safety
/// This is safe because Windows CFAPI callbacks are designed to be invoked from arbitrary threads
/// and the data contained in Request, ticket, and info types are meant to be passed between threads
/// during the callback's lifetime.
#[derive(Debug)]
pub enum MountCommand {
    FetchPlaceholders {
        path: PathBuf,
        response: Sender<Result<GetPlacehodlerResult>>,
    },
    RefreshCredentials {
        credentials: Token,
    },
    /// Credential has become invalid (401, 40020, 40089 errors)
    CredentialInvalid,
    FetchData {
        path: PathBuf,
        ticket: ticket::FetchData,
        range: Range<u64>,
        response: Sender<Result<()>>,
    },
    ProcessFsEvents {
        events: GroupedFsEvents,
    },
    Sync {
        local_paths: Vec<PathBuf>,
        mode: SyncMode,
        user_initiated: bool,
    },
    Rename {
        source: PathBuf,
        target: PathBuf,
        response: Sender<Result<()>>,
    },
    Renamed {
        source: PathBuf,
        destination: PathBuf,
    },
    /// Restart the remote event listener with a fresh backoff and kick a
    /// full-hierarchy sync. User-triggered recovery for a lost connection.
    Reconnect,
}

// SAFETY: Windows CFAPI is designed to allow callbacks from arbitrary threads.
// The Request, ticket, and info types contain data that is valid for the duration
// of the callback and can be safely transferred between threads.
unsafe impl Send for MountCommand {}

/// Commands for the DriveManager
/// These can be sent from external sources like context menus or other UI components
#[derive(Debug)]
pub enum ManagerCommand {
    /// View a file or folder online in the web interface
    ViewOnline {
        path: PathBuf,
    },
    /// Create a public share link for a file or folder and copy it to the clipboard
    CopyShareLink {
        path: PathBuf,
    },
    /// Open the share dialog for a file or folder
    ShareLink {
        path: PathBuf,
    },
    PersistConfig,
    GenerateThumbnail {
        path: PathBuf,
        response: Sender<Result<Bytes>>,
    },
    SyncNow {
        paths: Vec<PathBuf>,
        mode: SyncMode,
    },
    ResolveConflict {
        drive_id: String,
        file_id: i64,
        path: String,
        action: ConflictAction,
    },
    /// Show conflict resolution toast for a file
    ShowConflictToast {
        path: PathBuf,
    },
    /// Get drive status UI by sync root ID
    GetDriveStatusUI {
        syncroot_id: String,
        response: Sender<Result<Option<crate::drive::manager::DriveStatusUI>>>,
    },
    /// Open user profile URL in browser
    OpenProfileUrl {
        syncroot_id: String,
    },
    /// Open storage/capacity details URL in browser
    OpenStorageDetailsUrl {
        syncroot_id: String,
    },
    /// Request to open the sync status window in the UI
    OpenSyncStatusWindow,
    /// Request to open the settings window in the UI
    OpenSettingsWindow,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ConflictAction {
    KeepRemote,
    OverwriteRemote,
    SaveAsNew,
}

impl ConflictAction {
    pub fn from_str(action: &str) -> Option<Self> {
        match action {
            "keep_remote" => Some(Self::KeepRemote),
            "overwrite_remote" => Some(Self::OverwriteRemote),
            "save_as_new" => Some(Self::SaveAsNew),
            _ => None,
        }
    }
}

impl Mount {
    pub async fn fetch_data(
        &self,
        path: PathBuf,
        ticket: ticket::FetchData,
        range: Range<u64>,
    ) -> Result<()> {
        let config = self.config.read().await;
        let remote_base = config.remote_path.clone();
        let sync_path = config.data_root();
        drop(config);

        let uri = local_path_to_cr_uri(path.clone(), sync_path, remote_base)
            .context("failed to convert local path to cloudreve uri")?;

        let file_meta = self
            .inventory
            .query_by_path(path.to_str().unwrap_or(""))
            .context("failed to query metadata by path")?;

        let mut request: FileURLService = FileURLService::default();
        request.uris.push(uri.to_string());
        if let Some(meta) = file_meta {
            if !meta.etag.is_empty() {
                request.entity = Some(meta.etag.clone());
            }
        }
        let entity_url_res = match self.cr_client.get_file_url(&request).await {
            Err(e) if e.is_entity_not_exist() && request.entity.is_some() => {
                // The entity id cached in local inventory can go stale when the
                // remote file is re-uploaded or migrated; retry letting the
                // server pick the primary entity.
                tracing::info!(target: "drive::commands", path = %path.display(), "Preferred entity no longer exists, retrying without it");
                let mut retry = request.clone();
                retry.entity = None;
                self.cr_client
                    .get_file_url(&retry)
                    .await
                    .context("failed to get file url")?
            }
            res => res.context("failed to get file url")?,
        };

        // Get the download URL from the response
        let download_url = entity_url_res
            .urls
            .first()
            .context("no download URL in response")?
            .url
            .clone();

        tracing::debug!(target: "drive::commands", download_url = %download_url, "Download URL");

        // Calculate total bytes to fetch
        let total_bytes = range.end - range.start;

        // 4KB chunk size (required by Windows CFAPI)
        const CHUNK_SIZE: usize = 4096;
        // 64KB buffer for reading from network
        const BUFFER_SIZE: usize = 65536;

        // Create HTTP client and make a single range request
        let client = crate::utils::http::bounded_download_client();
        let range_header = format!("bytes={}-{}", range.start, range.end - 1);

        let response = client
            .get(&download_url)
            .header("Range", range_header)
            .send()
            .await
            .context("failed to send HTTP range request")?;

        if !response.status().is_success() && response.status().as_u16() != 206 {
            anyhow::bail!("HTTP request failed with status: {}", response.status());
        }

        let transfer_started = std::time::Instant::now();
        // Stream the response and write in 4KB-aligned chunks
        let mut stream = response.bytes_stream();
        let mut current_offset = range.start;
        let mut bytes_transferred = 0u64;
        let mut accumulator: Vec<u8> = Vec::with_capacity(BUFFER_SIZE);

        use futures::StreamExt;

        while let Some(chunk_result) = stream.next().await {
            let chunk = chunk_result.context("failed to read chunk from stream")?;
            accumulator.extend_from_slice(&chunk);

            // Write out all aligned chunks at once if we have enough data
            if accumulator.len() >= CHUNK_SIZE {
                // Calculate how many complete aligned chunks we can write
                let aligned_size = (accumulator.len() / CHUNK_SIZE) * CHUNK_SIZE;
                let write_data = accumulator.drain(..aligned_size).collect::<Vec<u8>>();

                ticket.write_at(&write_data, current_offset).map_err(|e| {
                    anyhow::anyhow!("failed to write data at offset {}: {:?}", current_offset, e)
                })?;

                bytes_transferred += write_data.len() as u64;
                current_offset += write_data.len() as u64;

                // Report progress to Windows
                ticket
                    .report_progress(total_bytes, bytes_transferred)
                    .map_err(|e| anyhow::anyhow!("failed to report progress: {:?}", e))?;
            }
        }

        // Write any remaining data (last chunk, may be less than 4KB)
        if !accumulator.is_empty() {
            ticket.write_at(&accumulator, current_offset).map_err(|e| {
                anyhow::anyhow!("failed to write data at offset {}: {:?}", current_offset, e)
            })?;

            bytes_transferred += accumulator.len() as u64;
            // current_offset += accumulator.len() as u64;

            // Final progress report
            ticket
                .report_progress(total_bytes, bytes_transferred)
                .map_err(|e| anyhow::anyhow!("failed to report progress: {:?}", e))?;
        }

        tracing::debug!(
            target: "drive::commands",
            bytes_transferred = bytes_transferred,
            total = total_bytes,
            "Fetch data progress"
        );

        self.endpoint_router.record_transfer_sample(
            &self.cr_client.base_url(),
            bytes_transferred,
            transfer_started.elapsed().as_millis() as u64,
        );

        tracing::info!(
            target: "drive::commands",
            path = %path.display(),
            bytes = total_bytes,
            "Fetch data completed"
        );

        Ok(())
    }
    pub async fn fetch_placeholders(&self, path: PathBuf) -> Result<GetPlacehodlerResult> {
        let config = self.config.read().await;
        let remote_base = config.remote_path.clone();
        let sync_path = config.data_root();
        drop(config);

        let uri = local_path_to_cr_uri(path.clone(), sync_path, remote_base)
            .context("failed to convert local path to cloudreve uri")?;
        let mut placehodlers: Vec<FileResponse> = Vec::new();

        let mut previous_response = None;
        loop {
            let response = self
                .cr_client
                .list_files_all(previous_response.as_ref(), &uri.to_string(), PAGE_SIZE)
                .await?;

            for file in &response.res.files {
                tracing::debug!(target: "drive::mounts", file = %file.name, "Server file");
            }

            placehodlers.extend(response.res.files.clone());
            let has_more: bool = response.more;
            previous_response = Some(response);

            if !has_more {
                break;
            }
        }

        tracing::debug!(target: "drive::mounts", uri = %uri.to_string(), "Fetch file list from cloudreve");

        // Filter out files matching ignore patterns
        let matcher = self.ignore_matcher.read().await;
        if !matcher.is_empty() {
            placehodlers.retain(|file| {
                let local_file_path = path.join(&file.name);
                let ignored = matcher.is_match(&local_file_path);
                if ignored {
                    tracing::trace!(
                        target: "drive::commands",
                        path = %local_file_path.display(),
                        "Filtering ignored file from placeholders"
                    );
                }
                !ignored
            });
        }
        drop(matcher);

        Ok(GetPlacehodlerResult {
            files: placehodlers,
            local_path: path.clone(),
            remote_path: uri.clone(),
        })
    }

    pub async fn generate_thumbnail(&self, path: PathBuf) -> Result<Bytes> {
        // `path` arrives in mount space (user-facing); inventory rows are keyed
        // by store path in on-demand mode.
        let store_path = self.config.read().await.mount_to_store(&path);
        let file_meta = self
            .inventory
            .query_by_path(store_path.to_str().unwrap_or(""))
            .context("failed to query metadata by path")?
            .ok_or_else(|| anyhow::anyhow!("no metadata found for path: {:?}", path))?;

        if file_meta.is_folder
            || file_meta
                .metadata
                .get(metadata::THUMBNAIL_DISABLED)
                .is_some()
        {
            return Err(anyhow::anyhow!("thumbnail disabled for path: {:?}", path));
        }

        let (sync_path, remote_base) = {
            let config = self.config.read().await;
            (config.sync_path.clone(), config.remote_path.to_string())
        };
        let uri = local_path_to_cr_uri(path.clone(), sync_path, remote_base)
            .context("failed to convert local path to cloudreve uri")?
            .to_string();
        let thumb_res = self.cr_client.get_file_thumb(uri.as_str(), None).await?;

        // Download the thumbnail
        let thumb_url = thumb_res.url;
        tracing::trace!(target: "drive::commands", thumb_url = %thumb_url, "Thumbnail URL");
        let thumb_response = crate::utils::http::bounded_download_client()
            .get(thumb_url)
            .send()
            .await?;
        // Make sure the response is successful
        if !thumb_response.status().is_success() {
            return Err(anyhow::anyhow!(
                "failed to download thumbnail: {:?}",
                thumb_response.status()
            ));
        }
        Ok(thumb_response.bytes().await?)
    }

    /// Resolve a mount-space local path to its cloudreve URI.
    pub async fn share_uri(&self, path: PathBuf) -> Result<String> {
        // `path` arrives in mount space from the file manager, so the URI root
        // is `sync_path` — mount and store share the same relative layout.
        let (sync_path, remote_base) = {
            let config = self.config.read().await;
            (config.sync_path.clone(), config.remote_path.to_string())
        };
        let uri = local_path_to_cr_uri(path, sync_path, remote_base)
            .context("failed to convert local path to cloudreve uri")?
            .to_string();
        Ok(uri)
    }

    /// Create a share link for the file or folder at `path`,
    /// returning the share URL.
    pub async fn create_share_link(&self, path: PathBuf) -> Result<String> {
        let uri = self.share_uri(path).await?;
        self.create_share(ShareCreateService {
            uri,
            ..Default::default()
        })
        .await
    }

    /// Create a share link from a full share request, returning the share URL.
    pub async fn create_share(&self, request: ShareCreateService) -> Result<String> {
        Ok(self.cr_client.create_share(&request).await?)
    }

    /// Fetch the existing share for a cloudreve URI, if one exists.
    /// The file info `extended` payload carries `shares` for the file.
    pub async fn get_share_for_uri(&self, uri: &str) -> Result<Option<cloudreve_api::models::explorer::Share>> {
        let info = self
            .cr_client
            .get_file_info(&GetFileInfoService {
                uri: Some(uri.to_string()),
                id: None,
                extended: Some(true),
                folder_summary: None,
            })
            .await?;
        Ok(info
            .extended_info
            .and_then(|e| e.shares)
            .and_then(|s| s.into_iter().next()))
    }

    /// Edit an existing share, returning the share URL.
    pub async fn update_share(&self, id: &str, request: ShareCreateService) -> Result<String> {
        Ok(self.cr_client.update_share(id, &request).await?)
    }

    /// List ACL entries (selected users/groups) on the shared file.
    pub async fn list_acl(&self, uri: &str) -> Result<Vec<cloudreve_api::models::acl::AclEntry>> {
        Ok(self.cr_client.list_acl(uri).await?)
    }

    /// Search users/groups selectable as ACL subjects.
    pub async fn search_acl_subjects(
        &self,
        keyword: &str,
    ) -> Result<Vec<cloudreve_api::models::acl::AclSubject>> {
        Ok(self.cr_client.search_acl_subjects(keyword).await?)
    }

    /// Create or update an ACL entry on the shared file.
    pub async fn upsert_acl(
        &self,
        request: cloudreve_api::models::acl::AclUpsertService,
    ) -> Result<cloudreve_api::models::acl::AclEntry> {
        Ok(self.cr_client.upsert_acl(&request).await?)
    }

    /// Remove an ACL entry by id.
    pub async fn delete_acl(&self, uri: &str, id: i64) -> Result<()> {
        Ok(self.cr_client.delete_acl(uri, id).await?)
    }

    /// List audit events for a file; `share_id` narrows the feed to one
    /// share's history.
    pub async fn list_file_activity(
        &self,
        uri: &str,
        page: u32,
        page_size: u32,
        share_id: Option<&str>,
    ) -> Result<cloudreve_api::models::activity::FileActivityResponse> {
        Ok(self
            .cr_client
            .list_file_activity(uri, page, page_size, share_id)
            .await?)
    }

    /// Delete a share by id.
    pub async fn delete_share(&self, id: &str) -> Result<()> {
        self.cr_client.delete_share(id).await?;
        Ok(())
    }

    /// List files currently in the drive's trash.
    pub async fn list_trash(
        &self,
        page: i32,
        page_size: i32,
    ) -> Result<ListResponse> {
        Ok(self
            .cr_client
            .list_files(&ListFileService {
                uri: "cloudreve://trash".to_string(),
                page: Some(page),
                page_size: Some(page_size),
                order_by: None,
                order_direction: None,
                next_page_token: None,
                prefer_view: None,
            })
            .await?)
    }

    /// Restore trashed files to their original locations.
    pub async fn restore_files(&self, uris: Vec<String>) -> Result<()> {
        Ok(self
            .cr_client
            .restore_files(&DeleteFileService {
                uris,
                unlink: None,
                skip_soft_delete: Some(true),
            })
            .await?)
    }

    /// Permanently delete files, bypassing the trash.
    pub async fn delete_files_permanently(&self, uris: Vec<String>) -> Result<()> {
        Ok(self
            .cr_client
            .delete_files(&DeleteFileService {
                uris,
                unlink: None,
                skip_soft_delete: Some(true),
            })
            .await?)
    }

    /// Empty the trash bin, hard-deleting every trashed item.
    pub async fn empty_trash(&self) -> Result<()> {
        Ok(self.cr_client.empty_trash().await?)
    }

    pub async fn rename_completed(&self, source: PathBuf, destination: PathBuf) -> Result<()> {
        let (source_ignored, destination_ignored) = {
            let matcher = self.ignore_matcher.read().await;
            (matcher.is_match(&source), matcher.is_match(&destination))
        };

        if destination_ignored {
            tracing::debug!(target: "drive::commands", source = %source.display(), destination = %destination.display(), "Ignoring rename to ignored destination");
            self.handle_ignored_path(&destination).await;
            if !source_ignored {
                if let Some(source_str) = source.to_str() {
                    let _ = self.inventory.batch_delete_by_path(vec![source_str]);
                }
            }
            return Ok(());
        }

        let sync_root = self.config.read().await.data_root();
        if source_ignored {
            // An ignored temp file renamed over a tracked destination must not
            // replace or drop the destination's inventory row; reconcile instead.
            tracing::info!(
                target: "drive::commands",
                source = %source.display(),
                destination = %destination.display(),
                "Rename from ignored source onto tracked destination; reconciling destination"
            );
            if destination.starts_with(&sync_root) {
                self.command_tx
                    .send(MountCommand::Sync {
                        local_paths: vec![destination],
                        mode: SyncMode::FullHierarchy,
                        user_initiated: false,
                    })
                    .context("failed to send sync command")?;
            }
            return Ok(());
        }

        let source_path = source
            .to_str()
            .context("failed to convert source path to string")?;
        let destination_path = destination
            .to_str()
            .context("failed to convert destination path to string")?;

        // A rename preserves the moved file's content and timestamps. Capture
        // whether that content was already dirty (including a cleared CFAPI
        // IN_SYNC flag whose write event has not been processed yet) or
        // untracked inside the sync root before moving the inventory row, so
        // replacing a file cannot be mistaken for a clean remote move.
        let needs_reconcile = match self.inventory.query_by_path(source_path)? {
            Some(metadata) => LocalFileInfo::from_path(&destination)
                .map(|local| crate::drive::sync::local_has_changes(&local, Some(&metadata)))
                .unwrap_or_else(|_| destination.starts_with(&sync_root)),
            None => destination.starts_with(&sync_root),
        };

        // Commit rename in inventory
        self.inventory
            .rename_path(source_path, destination_path)
            .context("failed to rename path in inventory")?;

        // Cancel ongoing/pending tasks
        match self.task_queue.cancel_by_path(source.clone()).await {
            Ok(0) => {
                if needs_reconcile {
                    tracing::info!(
                        target: "drive::commands",
                        path = %destination.display(),
                        "Renamed file has unsynchronized content; reconciling instead of marking in-sync"
                    );
                    self.command_tx
                        .send(MountCommand::Sync {
                            local_paths: vec![destination.clone()],
                            mode: SyncMode::FullHierarchy,
                            user_initiated: false,
                        })
                        .context("failed to send sync command")?;
                    return Ok(());
                }

                // Mark file as in-sync
                tracing::trace!(target: "drive::commands", path = %destination.display(), "Marking file as in-sync: OPEN");
                match OpenOptions::new()
                    .write_access()
                    .exclusive()
                    .open_with_retry(&destination)
                    .await
                {
                    Ok(mut handle) => {
                        tracing::trace!(target: "drive::commands", path = %destination.display(), "Marking file as in-sync");
                        if let Err(e) = handle.mark_in_sync(true, None) {
                            tracing::error!(target: "drive::commands", error = %e, "Failed to mark as in-sync");
                            return Err(e.into());
                        }
                        tracing::trace!(target: "drive::commands", path = %destination.display(), "Marked file as in-sync: complete");
                        Ok(())
                    }
                    Err(e) => {
                        tracing::error!(target: "drive::commands", error = %e, "Failed to open file after retries");
                        Err(e.into())
                    }
                }
            }
            Ok(count) => {
                tracing::info!(target: "drive::commands", path = %source.display(), count = count, "Cancelled tasks");
                // We have tasks canceled, we need to trigger sync on the moved file
                self.command_tx
                    .send(MountCommand::Sync {
                        local_paths: vec![destination.clone()],
                        mode: SyncMode::FullHierarchy,
                        user_initiated: false,
                    })
                    .context("failed to send sync command")?;
                Ok(())
            }
            Err(e) => {
                tracing::error!(target: "drive::commands", error = %e, "Failed to cancel tasks");
                Err(e.into())
            }
        }
    }

    pub async fn rename(&self, source: PathBuf, target: PathBuf) -> Result<()> {
        let (sync_path, remote_path) = {
            let config = self.config.read().await;
            (config.data_root(), config.remote_path.to_string())
        };

        // if target or source is not under sync root, do nothing
        if !target.starts_with(&sync_path) {
            // Source is being moved out of sync root
            //self.event_blocker
            //    .register_once(&EventKind::Remove(RemoveKind::Any), source.clone());
            return Ok(());
        }

        // If source or target is ignored, do nothing
        let matcher = self.ignore_matcher.read().await;
        if matcher.is_match(&source) || matcher.is_match(&target) {
            tracing::debug!(target: "drive::commands", source = %source.display(), target = %target.display(), "Ignoring rename operation");
            return Ok(());
        }
        drop(matcher);

        if !source.starts_with(&sync_path) {
            // Target is being moved into sync root - block the create event
            self.event_blocker
                .register_once(&EventKind::Create(CreateKind::Any), target.clone());
            return Ok(());
        }

        // Only rename/move remotely when the source is tracked in inventory;
        // untracked sources do not exist on the server yet and are reconciled
        // in rename_completed.
        let source_tracked = source
            .to_str()
            .and_then(|s| self.inventory.query_by_path(s).ok().flatten())
            .is_some();
        if !source_tracked {
            tracing::debug!(
                target: "drive::commands",
                source = %source.display(),
                target = %target.display(),
                "Skipping remote rename for untracked source"
            );
            return Ok(());
        }

        // If the source is a directory, the OS emits Remove/Create events for
        // every descendant in addition to the directory's own events. Suppress
        // the subtree for a short window — registered before the remote call so
        // events racing the in-flight move are covered as well — so child
        // events are not propagated as remote deletes/creates.
        if source.is_dir() {
            let ttl = Duration::from_secs(15);
            self.event_blocker
                .register_prefix(&EventKind::Remove(RemoveKind::Any), source.clone(), ttl);
            self.event_blocker
                .register_prefix(&EventKind::Create(CreateKind::Any), target.clone(), ttl);
        }

        // if target and src under the same dir, trigger rename call
        let target_parent = target.parent().context("root cannot be moved")?;
        let source_parent = source.parent().context("root cannot be moved")?;
        if target_parent == source_parent {
            let rename_req = RenameFileService {
                uri: local_path_to_cr_uri(source.clone(), sync_path.clone(), remote_path.clone())?
                    .to_string(),
                new_name: target
                    .file_name()
                    .context("target cannot be moved")?
                    .to_string_lossy()
                    .to_string(),
            };
            match self.cr_client.rename_file(&rename_req).await {
                Ok(_) => {
                    // Block the modify name events for rename (From for source, To for target)
                    self.event_blocker.register_once(
                        &EventKind::Modify(ModifyKind::Name(RenameMode::From)),
                        source.clone(),
                    );
                    return Ok(());
                }
                Err(ApiError::ApiError { code, .. })
                    if code == ErrorCode::ObjectExisted as i32
                        && !source.is_dir()
                        && !target.is_dir() =>
                {
                    tracing::info!(
                        target: "drive::commands",
                        source = %source.display(),
                        target = %target.display(),
                        "Same-directory rename collided with existing remote file; deleting target before retry"
                    );
                    let target_uri = local_path_to_cr_uri(target.clone(), sync_path, remote_path)?
                        .to_string();
                    self.cr_client
                        .delete_files(&DeleteFileService {
                            uris: vec![target_uri],
                            unlink: None,
                            skip_soft_delete: None,
                        })
                        .await?;
                    if let Err(retry_err) = self.cr_client.rename_file(&rename_req).await {
                        tracing::error!(target: "drive::commands", error = %retry_err, "Failed to rename file after removing colliding target");
                        return Err(retry_err.into());
                    }
                    self.event_blocker.register_once(
                        &EventKind::Modify(ModifyKind::Name(RenameMode::From)),
                        source.clone(),
                    );
                    return Ok(());
                }
                Err(e) => {
                    tracing::error!(target: "drive::commands", error = %e, "Failed to rename file");
                    return Err(e.into());
                }
            }
        }

        // Process move call
        match self
            .cr_client
            .move_files(&MoveFileService {
                uris: vec![
                    local_path_to_cr_uri(source.clone(), sync_path.clone(), remote_path.clone())?
                        .to_string(),
                ],
                dst: local_path_to_cr_uri(
                    target_parent.to_path_buf(),
                    sync_path.clone(),
                    remote_path.clone(),
                )?
                .to_string(),
                copy: None,
                // The OS already resolved local naming before emitting the
                // rename (Explorer prompts replace/skip; skip produces no
                // event), so a remote name collision at the destination is a
                // stale remote entity and must be overwritten.
                on_conflict: Some("overwrite".to_string()),
            })
            .await
        {
            Ok(_) => {

                // Block remove event for source and create event for target
                self.event_blocker
                    .register_once(&EventKind::Remove(RemoveKind::Any), source.clone());
                self.event_blocker
                    .register_once(&EventKind::Create(CreateKind::Any), target.clone());
                return Ok(());
            }
            Err(e) => {
                tracing::error!(target: "drive::commands", error = %e, "Failed to move file");
                return Err(e.into());
            }
        }
    }

    pub async fn process_fs_events(&self, events: GroupedFsEvents) -> Result<()> {
        // Hot-reload ignore rules when an ignore file was touched in this
        // batch, so the new rules apply to the events that follow.
        let ignore_file_touched = events.values().flatten().any(|event| {
            event.paths.iter().any(|path| {
                path.file_name()
                    .and_then(|name| name.to_str())
                    .is_some_and(ignore::is_ignore_file_name)
            })
        });
        if ignore_file_touched {
            if let Err(err) = self.reload_ignore_patterns().await {
                tracing::warn!(
                    target: "drive::commands",
                    error = %err,
                    "Failed to reload ignore patterns"
                );
            }
        }

        // Process groups in a deterministic order: renames/moves first, then
        // creates and modifications, removes last. A directory move can emit
        // per-descendant remove events in the same batch; committing the move
        // remotely before handling removes prevents child URIs from being
        // deleted on the server.
        let mut groups: Vec<(EventKind, Vec<Event>)> = events.into_iter().collect();
        groups.sort_by_key(|(kind, _)| match kind {
            EventKind::Modify(ModifyKind::Name(_)) => 0,
            EventKind::Create(_) => 1,
            EventKind::Modify(_) => 2,
            EventKind::Remove(_) => 3,
            _ => 4,
        });

        for (event_kind, events) in groups {
            // Filter out events that were pre-registered by rename operations
            let filtered_events = self.event_blocker.filter_events(events, &event_kind);

            // Filter out events that are ignored. For two-path renames, keep the
            // event when either endpoint is tracked so an atomic save from an
            // ignored temp file onto a tracked destination still reconciles.
            let mut ignored_paths: Vec<PathBuf> = Vec::new();
            let matcher = self.ignore_matcher.read().await;
            let filtered_events: Vec<Event> = filtered_events
                .into_iter()
                .filter(|event| {
                    let Some(first_path) = event.paths.first() else {
                        return false;
                    };
                    let is_ignored = match &event_kind {
                        EventKind::Modify(ModifyKind::Name(RenameMode::Both))
                            if event.paths.len() >= 2 =>
                        {
                            matcher.is_match(first_path) && matcher.is_match(&event.paths[1])
                        }
                        _ => matcher.is_match(first_path),
                    };
                    if is_ignored {
                        tracing::trace!(
                            target: "drive::commands",
                            path = %first_path.display(),
                            "Ignoring event for path matching ignore pattern"
                        );
                        match &event_kind {
                            EventKind::Modify(ModifyKind::Name(RenameMode::Both))
                                if event.paths.len() >= 2 =>
                            {
                                ignored_paths.push(first_path.clone());
                                ignored_paths.push(event.paths[1].clone());
                            }
                            _ => ignored_paths.push(first_path.clone()),
                        }
                    }
                    !is_ignored
                })
                .collect();
            drop(matcher);

            for ignored_path in ignored_paths {
                self.handle_ignored_path(&ignored_path).await;
            }

            if filtered_events.is_empty() {
                continue;
            }

            // Extract configuration once to avoid repeated lock acquisition
            let (sync_path, remote_base) = {
                let config = self.config.read().await;
                (config.data_root(), config.remote_path.to_string())
            };

            let path_uri_mappings =
                self.build_path_uri_mappings(&filtered_events, &sync_path, &remote_base);

            if path_uri_mappings.is_empty() {
                tracing::warn!(target: "drive::commands", "No valid URIs to process");
                continue;
            }

            match event_kind {
                EventKind::Remove(_) => {
                    self.process_fs_delete_events(path_uri_mappings, sync_path, remote_base)
                        .await?
                }
                EventKind::Create(_) => {
                    self.process_fs_create_events(path_uri_mappings, sync_path, remote_base)
                        .await?
                }
                EventKind::Modify(ModifyKind::Name(RenameMode::Both)) => {
                    self.process_fs_modify_name_event(filtered_events).await?
                }
                EventKind::Modify(_) => {
                    self.process_fs_modify_events(path_uri_mappings, sync_path, remote_base)
                        .await?
                }
                _ => (),
            }
        }
        Ok(())
    }

    pub async fn resolve_conflict(
        &self,
        action: ConflictAction,
        file_id: i64,
        path: String,
    ) -> Result<()> {
        let (local_path, conflict_state) = match file_id {
            0 => (path, None),
            _ => {
                let file_meta = self
                    .inventory
                    .query_by_id(file_id)
                    .context("failed to query file by ID")?
                    .ok_or_else(|| anyhow::anyhow!("file not found in inventory"))?;
                (file_meta.local_path, file_meta.conflict_state)
            }
        };

        if file_id > 0 && conflict_state.is_none() {
            return Err(anyhow::anyhow!("file is not conflicted"));
        }

        let (sync_root, drive_id) = {
            let config = self.config.read().await;
            (
                config.data_root(),
                Uuid::parse_str(&config.id).context("invalid drive ID")?,
            )
        };

        match action {
            ConflictAction::KeepRemote => {
                // Delete local file and trigger sync on origin path
                let cr_placeholder =
                    CrPlaceholder::new(local_path.clone(), sync_root.clone(), drive_id.clone());
                cr_placeholder
                    .delete_placeholder(self.inventory.clone())
                    .context("failed to delete local placeholder")?;
                self.event_blocker.register_once(
                    &EventKind::Remove(RemoveKind::Any),
                    local_path.clone().into(),
                );
                let command = MountCommand::Sync {
                    local_paths: vec![local_path.clone().into()],
                    mode: SyncMode::PathOnly,
                    user_initiated: false,
                };
                if let Err(e) = self.command_tx.send(command) {
                    tracing::error!(target: "drive::commands", error = %e, "Failed to send Sync command");
                }
            }
            ConflictAction::OverwriteRemote => {
                if file_id > 0 {
                    // Update conflict state with overwrite and trigger upload
                    self.inventory
                        .mark_as_conflicted(&local_path, Some(ConflictState::Override))
                        .context("failed to mark file as conflicted")?;
                    if conflict_state.unwrap() != ConflictState::Pending {
                        return Err(anyhow::anyhow!("file is not pending conflict resolution"));
                    }
                }

                tracing::info!(
                    target: "drive::sync",
                    id = %self.id,
                    path = %local_path,
                    "Queueing upload task"
                );

                if let Err(err) = self
                    .task_queue
                    .enqueue(TaskPayload::upload(local_path.clone()).with_force_override(true))
                    .await
                {
                    tracing::error!(
                        target: "drive::sync",
                        id = %self.id,
                        path = %local_path,
                        error = ?err,
                        "Failed to enqueue upload task"
                    );
                    return Err(err.into());
                }
            }
            ConflictAction::SaveAsNew => {
                // Generate a unique new filename for the conflicted local file
                let local_path_buf: PathBuf = local_path.clone().into();
                let new_path = generate_unique_filename(&local_path_buf);

                // Copy the local file to the new name
                std::fs::copy(&local_path_buf, &new_path)
                    .context("failed to copy file to new name")?;

                tracing::info!(
                    target: "drive::commands",
                    original = %local_path,
                    new = %new_path.display(),
                    "Copied conflicted file to new name"
                );

                // Delete local file and trigger sync on origin path (same as KeepRemote)
                let cr_placeholder =
                    CrPlaceholder::new(local_path.clone(), sync_root.clone(), drive_id.clone());
                cr_placeholder
                    .delete_placeholder(self.inventory.clone())
                    .context("failed to delete local placeholder")?;
                self.event_blocker.register_once(
                    &EventKind::Remove(RemoveKind::Any),
                    local_path.clone().into(),
                );

                // Trigger sync to restore the remote version at original path
                let command = MountCommand::Sync {
                    local_paths: vec![local_path.clone().into()],
                    mode: SyncMode::PathOnly,
                    user_initiated: false,
                };
                if let Err(e) = self.command_tx.send(command) {
                    tracing::error!(target: "drive::commands", error = %e, "Failed to send Sync command");
                }

                toast::send_general_text_toast(
                    &t!("conflictRenamed"),
                    &t!("newName","name" => new_path.
                file_name().unwrap_or_default().to_string_lossy().to_string()),
                );
            }
        }

        Ok(())
    }

    pub async fn resolve_all_conflicts(&self, action: ConflictAction) -> Result<(usize, usize)> {
        let pending = self
            .inventory
            .query_pending_conflicts(Some(&self.id))
            .context("failed to query pending conflicts")?;

        let mut success = 0usize;
        let mut failed = 0usize;

        for conflict in pending {
            let path = conflict.local_path.clone();
            let file_id = conflict.id;
            if let Err(e) = self.resolve_conflict(action, file_id, path).await {
                tracing::error!(
                    target: "drive::commands",
                    id = %self.id,
                    path = %conflict.local_path,
                    error = %e,
                    "Failed to resolve conflict during batch operation"
                );
                failed += 1;
            } else {
                success += 1;
            }
        }

        Ok((success, failed))
    }

    async fn process_fs_modify_name_event(&self, events: Vec<Event>) -> Result<()> {
        tracing::trace!(target: "drive::commands", count=events.len(), "Processing filesystem modify name event");
        for event in events {
            if event.paths.len() != 2 {
                tracing::error!(target: "drive::commands", count=event.paths.len(), "Invalid modify name event: not 2 paths");
                continue;
            }

            let (source_ignored, target_ignored) = {
                let matcher = self.ignore_matcher.read().await;
                (
                    matcher.is_match(&event.paths[0]),
                    matcher.is_match(&event.paths[1]),
                )
            };

            if target_ignored {
                if !source_ignored {
                    if let Err(e) = self.task_queue.cancel_by_path(event.paths[0].clone()).await {
                        tracing::error!(target: "drive::commands", path = %event.paths[0].display(), error = %e, "Failed to cancel tasks");
                    }
                }
                continue;
            }

            if source_ignored {
                tracing::info!(
                    target: "drive::commands",
                    source = %event.paths[0].display(),
                    target = %event.paths[1].display(),
                    "Atomic save from ignored temp file onto tracked path; reconciling target"
                );
                self.enqueue_upload_for_existing_file(&event.paths[1]).await;
                continue;
            }

            let to_file_info = match LocalFileInfo::from_path(event.paths[1].as_path()) {
                Ok(info) => info,
                Err(e) => {
                    tracing::error!(target: "drive::commands", path = %event.paths[1].display(), error = %e, "Failed to get local file info");
                    continue;
                }
            };

            if to_file_info.is_placeholder() {
                tracing::debug!(target: "drive::commands", path = %event.paths[1].display(), "Skip for placeholder rename event");
                continue;
            }

            // Cancel ongoing/pending tasks
            let result = self.task_queue.cancel_by_path(event.paths[0].clone()).await;
            match (result, to_file_info.in_sync()) {
                (Ok(0), true) => {
                    tracing::debug!(target: "drive::commands", path = %event.paths[0].display(), "No ongoing/pending tasks");
                }
                (Ok(count), _) => {
                    // Trigger sync on the moved file
                    self.command_tx
                        .send(MountCommand::Sync {
                            local_paths: vec![event.paths[1].clone()],
                            mode: SyncMode::FullHierarchy,
                            user_initiated: false,
                        })
                        .context("failed to send sync command")?;
                    tracing::info!(target: "drive::commands", path = %event.paths[0].display(), count = count, "Cancelled tasks");
                }
                (Err(e), _) => {
                    tracing::error!(target: "drive::commands", path = %event.paths[0].display(), error = %e, "Failed to cancel tasks");
                    continue;
                }
            }
        }
        Ok(())
    }

    async fn process_fs_modify_events(
        &self,
        path_uri_mappings: HashMap<String, PathBuf>,
        _sync_path: PathBuf,
        _remote_base: String,
    ) -> Result<()> {
        tracing::debug!(
            target: "drive::commands",
            uri_count = path_uri_mappings.len(),
            uris = ?path_uri_mappings,
            "Processing filesystem modify events"
        );

        for (_, path) in path_uri_mappings {
            let placeholder_info = match LocalFileInfo::from_path(path.as_path()) {
                Ok(info) => info,
                Err(e) => {
                    tracing::error!(target: "drive::commands", path = %path.display(), error = %e, "Failed to get local file info");
                    continue;
                }
            };
            if !placeholder_info.exists {
                continue;
            }
            if placeholder_info.is_directory() {
                #[cfg(not(windows))]
                {
                    // Windows receives richer CFAPI callbacks for directory
                    // hydration and placeholder population. Non-Windows full
                    // sync only has filesystem watcher events, so a directory
                    // modify event must rescan the directory's first layer to
                    // discover newly-created children.
                    tracing::debug!(
                        target: "drive::commands",
                        path = %path.display(),
                        "Syncing directory after filesystem modify event"
                    );
                    if let Err(err) = self
                        .sync_paths(vec![path.clone()], SyncMode::PathAndFirstLayer)
                        .await
                    {
                        tracing::error!(
                            target: "drive::commands",
                            path = %path.display(),
                            error = %err,
                            "Failed to sync directory after filesystem modify event"
                        );
                    }
                }
                continue;
            }

            let meta = match path.to_str() {
                Some(path_str) => self.inventory.query_by_path(path_str).ok().flatten(),
                None => None,
            };
            let snapshot_differs = meta
                .as_ref()
                .is_some_and(|m| local_snapshot_differs(m, &placeholder_info));
            // in_sync() is always false off Windows, so a matching recorded
            // snapshot is the authoritative "no local change" signal there —
            // it keeps engine writes (downloads, FUSE hydration) from
            // boomeranging back as uploads.
            let snapshot_matches = meta.as_ref().is_some_and(|m| {
                m.local_updated_at.is_some() && m.local_size.is_some()
            }) && !snapshot_differs;

            // For pinned file but not on disk, hydrate it
            let pin_state = placeholder_info.pinned();
            if pin_state == PinState::Pinned && placeholder_info.partial_on_disk() {
                tracing::debug!(target: "drive::commands", path = %path.display(), "Hydrate pinned not on disk placeholder");
                let mut placeholder = match OpenOptions::new().open_win32(path.as_path()) {
                    Ok(p) => p,
                    Err(e) => {
                        tracing::error!(target: "drive::commands", path = %path.display(), error = %e, "Failed to open win32 file");
                        continue;
                    }
                };
                if let Err(e) = placeholder.hydrate(0..) {
                    tracing::error!(target: "drive::commands", path = %path.display(), error = %e, "Failed to hydrate placeholder");
                    continue;
                }
                tracing::trace!(target: "drive::commands", path = %path.display(), "Hydration complete");
                _ = notify_shell_change(&path, SHCNE_ATTRIBUTES);
                continue;
            } else if pin_state == PinState::Unpinned
                && should_dehydrate_unpinned(
                    placeholder_info.is_placeholder(),
                    placeholder_info.in_sync(),
                    snapshot_differs,
                )
            {
                tracing::debug!(target: "drive::commands", path = %path.display(), "Dehydrate unpinned file");

                let mut placeholder = match OpenOptions::new()
                    .open_win32_with_retry(path.as_path())
                    .await
                {
                    Ok(p) => p,
                    Err(e) => {
                        tracing::error!(
                            target: "drive::commands",
                            path = %path.display(),
                            error = %e,
                            "Failed to open win32 file for dehydration after retries"
                        );
                        continue;
                    }
                };

                match placeholder.dehydrate(0..) {
                    Ok(_) => {
                        tracing::trace!(target: "drive::commands", path = %path.display(), "Dehydration complete");
                        _ = notify_shell_change(&path, SHCNE_ATTRIBUTES);
                        continue;
                    }
                    Err(e) => {
                        tracing::error!(
                            target: "drive::commands",
                            path = %path.display(),
                            error = %e,
                            "Failed to dehydrate placeholder"
                        );
                    }
                }
            }

            // General modification, queue an upload task if not exist.
            // Also queue when the recorded local snapshot no longer matches
            // the on-disk state even though the IN_SYNC flag looks set - the
            // flag may be stale after a race with a metadata refresh.
            if snapshot_differs || (!placeholder_info.in_sync() && !snapshot_matches) {
                tracing::debug!(target: "drive::commands", path = %path.display(), "Queuing upload task for modified file");
                let payload = TaskPayload::upload(path.clone());
                match self.task_queue.enqueue_if_absent(payload).await {
                    Ok(Some(_)) => {}
                    Ok(None) => {
                        tracing::debug!(target: "drive::commands", path = %path.display(), "Upload task already active for modified file");
                    }
                    Err(e) => {
                        tracing::error!(target: "drive::commands", path = %path.display(), error = %e, "Failed to enqueue upload task");
                    }
                }
                continue;
            }
        }

        Ok(())
    }

    async fn enqueue_upload_for_existing_file(&self, path: &Path) {
        let local_info = match LocalFileInfo::from_path(path) {
            Ok(info) if info.exists => info,
            Ok(_) => return,
            Err(e) => {
                tracing::error!(
                    target: "drive::commands",
                    path = %path.display(),
                    error = %e,
                    "Failed to get local file info"
                );
                return;
            }
        };

        if local_info.is_directory() {
            if let Err(e) = self.command_tx.send(MountCommand::Sync {
                local_paths: vec![path.to_path_buf()],
                mode: SyncMode::PathOnly,
                user_initiated: false,
            }) {
                tracing::error!(
                    target: "drive::commands",
                    path = %path.display(),
                    error = %e,
                    "Failed to send Sync command for existing directory"
                );
            }
            return;
        }

        let meta = path
            .to_str()
            .and_then(|p| self.inventory.query_by_path(p).ok().flatten());
        let snapshot_differs = meta
            .as_ref()
            .is_some_and(|m| local_snapshot_differs(m, &local_info));

        let already_synced = if local_info.is_placeholder() {
            local_info.in_sync() && !snapshot_differs
        } else {
            #[cfg(windows)]
            {
                false
            }
            #[cfg(not(windows))]
            {
                meta.as_ref()
                    .is_some_and(|m| m.local_updated_at.is_some() && m.local_size.is_some())
                    && !snapshot_differs
            }
        };
        if already_synced {
            return;
        }

        let payload = TaskPayload::upload(path.to_path_buf());
        match self.task_queue.enqueue_if_absent(payload).await {
            Ok(Some(_)) => {}
            Ok(None) => {
                tracing::debug!(
                    target: "drive::commands",
                    path = %path.display(),
                    "Upload task already queued for path"
                );
            }
            Err(e) => {
                tracing::error!(
                    target: "drive::commands",
                    path = %path.display(),
                    error = %e,
                    "Failed to enqueue upload task"
                );
            }
        }
    }

    async fn handle_ignored_path(&self, path: &Path) {
        if std::fs::symlink_metadata(path).is_ok() {
            if let Err(err) = exclude_from_sync(path) {
                tracing::warn!(
                    target: "drive::commands",
                    path = %path.display(),
                    error = %err,
                    "Failed to exclude ignored path from sync"
                );
            } else {
                _ = notify_shell_change(&path.to_path_buf(), SHCNE_ATTRIBUTES);
            }
        }
        if let Some(path_str) = path.to_str() {
            if let Err(err) = self.inventory.batch_delete_by_path(vec![path_str]) {
                tracing::warn!(
                    target: "drive::commands",
                    path = %path.display(),
                    error = %err,
                    "Failed to clear stale inventory entry for ignored path"
                );
            }
        }
    }

    async fn process_fs_create_events(
        &self,
        path_uri_mappings: HashMap<String, PathBuf>,
        _sync_path: PathBuf,
        _remote_base: String,
    ) -> Result<()> {
        tracing::debug!(
            target: "drive::commands",
            uri_count = path_uri_mappings.len(),
            uris = ?path_uri_mappings,
            "Processing filesystem create events"
        );

        let expanded_paths = {
            let matcher = self.ignore_matcher.read().await;
            let mut seen = HashSet::new();
            let mut ordered = Vec::new();
            // Sort root paths deterministically (shorter/parent paths first)
            let mut roots: Vec<PathBuf> = path_uri_mappings.into_values().collect();
            roots.sort();
            for root in roots {
                for p in collect_create_upload_paths(&root, &matcher) {
                    if seen.insert(p.clone()) {
                        ordered.push(p);
                    }
                }
            }
            ordered
        };

        for path in expanded_paths {
            let meta = match std::fs::symlink_metadata(&path) {
                Ok(m) => m,
                Err(err) if err.kind() == std::io::ErrorKind::NotFound => continue,
                Err(_) => continue,
            };

            // Skip creates produced by engine IO (downloads, FUSE hydration
            // moves a file in): an inventory snapshot matching the on-disk
            // state means the content is already the synced version.
            let already_synced = !meta.is_dir()
                && path
                    .to_str()
                    .and_then(|p| self.inventory.query_by_path(p).ok().flatten())
                    .filter(|meta| meta.local_updated_at.is_some() && meta.local_size.is_some())
                    .and_then(|meta| {
                        LocalFileInfo::from_path(path.as_path())
                            .ok()
                            .map(|info| !local_snapshot_differs(&meta, &info))
                    })
                    .unwrap_or(false);
            if already_synced {
                continue;
            }

            let payload = TaskPayload::upload(path.clone());
            match self.task_queue.enqueue_if_absent(payload).await {
                Ok(Some(_)) => {}
                Ok(None) => {
                    tracing::debug!(
                        target: "drive::commands",
                        path = %path.display(),
                        "Upload task already active for created path"
                    );
                }
                Err(err) => {
                    tracing::error!(
                        target: "drive::commands",
                        path = %path.display(),
                        error = %err,
                        "Failed to enqueue upload task for created path"
                    );
                }
            }
        }

        Ok(())
    }

    /// Process filesystem delete events by synchronizing deletions with the remote server
    /// and updating the local inventory.
    ///
    /// This function:
    /// 1. Verifies each candidate path is actually absent on disk (so overwrite
    ///    batches containing Remove + Create/Rename never delete the replacement)
    /// 2. Cancels tasks and sends batch delete for truly missing paths
    /// 3. Handles partial failures in batch operations
    /// 4. Updates local inventory for successfully deleted files
    async fn process_fs_delete_events(
        &self,
        path_uri_mappings: HashMap<String, PathBuf>,
        _sync_path: PathBuf,
        _remote_base: String,
    ) -> Result<()> {
        tracing::debug!(
            target: "drive::commands",
            uri_count = path_uri_mappings.len(),
            uris = ?path_uri_mappings,
            "Processing filesystem delete events"
        );

        let mut deleted_mappings: HashMap<String, PathBuf> = HashMap::new();
        let mut existing_paths: Vec<PathBuf> = Vec::new();
        let mut resync_paths: Vec<PathBuf> = Vec::new();

        for (uri, path) in path_uri_mappings {
            match std::fs::symlink_metadata(&path) {
                Err(err) if err.kind() == std::io::ErrorKind::NotFound => {
                    deleted_mappings.insert(uri, path);
                }
                Ok(_) => {
                    existing_paths.push(path);
                }
                Err(err) => {
                    tracing::warn!(
                        target: "drive::commands",
                        path = %path.display(),
                        error = %err,
                        "Failed to inspect deleted path on disk; skipping remote delete and scheduling reconcile"
                    );
                    resync_paths.push(path);
                }
            }
        }

        for path in existing_paths {
            tracing::info!(
                target: "drive::commands",
                path = %path.display(),
                "Skipping remote delete for path that still exists on disk; scheduling upload/reconcile"
            );
            if path.is_dir() {
                resync_paths.push(path);
            } else {
                self.enqueue_upload_for_existing_file(&path).await;
            }
        }

        if !resync_paths.is_empty() {
            if let Err(err) = self.command_tx.send(MountCommand::Sync {
                local_paths: resync_paths,
                mode: SyncMode::PathOnly,
                user_initiated: false,
            }) {
                tracing::error!(
                    target: "drive::commands",
                    error = %err,
                    "Failed to send Sync command for surviving paths"
                );
            }
        }

        if deleted_mappings.is_empty() {
            return Ok(());
        }

        let uris: Vec<String> = deleted_mappings.keys().cloned().collect();

        // cancel related tasks
        for path in deleted_mappings.values() {
            let result = self.task_queue.cancel_by_path(path.as_path()).await;
            match result {
                Ok(count) => {
                    tracing::info!(target: "drive::commands", path = %path.display(), count = count, "Cancelled tasks");
                }
                Err(e) => {
                    tracing::error!(target: "drive::commands", path = %path.display(), error = %e, "Failed to cancel tasks");
                    continue;
                }
            }
        }

        tracing::info!(
            target: "drive::commands",
            uri_count = uris.len(),
            "Sending batch delete request to server"
        );

        // Attempt to delete files on the remote server
        let delete_result = self
            .cr_client
            .delete_files(&DeleteFileService {
                uris: uris.clone(),
                unlink: None,
                skip_soft_delete: None,
            })
            .await;

        // Determine which files were successfully deleted
        let successful_paths = match delete_result {
            Ok(_) => {
                tracing::info!(
                    target: "drive::commands",
                    count = uris.len(),
                    "Successfully deleted all files from server"
                );
                // All deletions succeeded
                deleted_mappings.values().cloned().collect()
            }
            Err(e) => {
                tracing::error!(
                    target: "drive::commands",
                    error = %e,
                    "Batch delete operation failed"
                );
                self.handle_delete_error(e, &deleted_mappings).await?
            }
        };

        if !successful_paths.is_empty() {
            // Update local inventory to reflect successful deletions
            self.update_inventory_for_deletions(&successful_paths)
                .context("Failed to update local inventory after deletions")?;
        }

        Ok(())
    }

    /// Build a mapping from remote URIs to local paths for the given events.
    /// Logs warnings for any paths that cannot be converted to URIs.
    fn build_path_uri_mappings(
        &self,
        events: &[Event],
        sync_path: &Path,
        remote_base: &str,
    ) -> HashMap<String, PathBuf> {
        events
            .iter()
            .flat_map(|event| &event.paths)
            .filter_map(|path| {
                match local_path_to_cr_uri(
                    path.clone(),
                    sync_path.to_path_buf(),
                    remote_base.to_string(),
                ) {
                    Ok(uri) => Some((uri.to_string(), path.clone())),
                    Err(e) => {
                        tracing::warn!(
                            target: "drive::commands",
                            path = %path.display(),
                            error = %e,
                            "Failed to convert local path to remote URI"
                        );
                        None
                    }
                }
            })
            .collect()
    }

    /// Handle deletion errors and determine which paths were successfully deleted.
    /// Returns the list of paths that were successfully deleted despite partial failures.
    async fn handle_delete_error(
        &self,
        error: ApiError,
        path_uri_mappings: &HashMap<String, PathBuf>,
    ) -> Result<Vec<PathBuf>> {
        match error {
            ApiError::BatchError {
                message: _,
                aggregated_errors: Some(errors),
            } => {
                // Collect failed URIs
                let failed_uris: std::collections::HashSet<_> = errors.keys().cloned().collect();

                tracing::warn!(
                    target: "drive::commands",
                    failed_count = failed_uris.len(),
                    total_count = path_uri_mappings.len(),
                    "Partial batch delete failure"
                );

                let mut successful_paths = Vec::new();
                let mut failed_paths = Vec::new();

                for (uri, path) in path_uri_mappings {
                    if failed_uris.contains(uri) {
                        failed_paths.push(path.clone());
                    } else {
                        successful_paths.push(path.clone());
                    }
                }

                if !failed_paths.is_empty() {
                    tracing::info!(
                        target: "drive::commands",
                        failed_count = failed_paths.len(),
                        "Scheduling resync for failed deletions"
                    );
                    let command = MountCommand::Sync {
                        local_paths: failed_paths.clone(),
                        mode: SyncMode::PathOnly,
                        user_initiated: false,
                    };
                    if let Err(e) = self.command_tx.send(command) {
                        tracing::error!(
                            target: "drive::commands",
                            error = %e,
                            "Failed to send Sync command"
                        );
                    }
                }

                Ok(successful_paths)
            }
            _ => {
                // For non-batch errors, all operations failed
                tracing::error!(
                    target: "drive::commands",
                    error = %error,
                    "Complete batch delete failure - no files were deleted"
                );
                let command = MountCommand::Sync {
                    local_paths: path_uri_mappings.values().cloned().collect(),
                    mode: SyncMode::PathOnly,
                    user_initiated: false,
                };
                if let Err(e) = self.command_tx.send(command) {
                    tracing::error!(target: "drive::commands", error = %e, "Failed to send Sync command");
                }
                Ok(Vec::new())
            }
        }
    }

    /// Update the local inventory to remove entries for successfully deleted paths.
    fn update_inventory_for_deletions(&self, paths: &[PathBuf]) -> Result<()> {
        let path_strs: Vec<&str> = paths
            .iter()
            .filter_map(|path| {
                path.to_str().or_else(|| {
                    tracing::warn!(
                        target: "drive::commands",
                        path = ?path,
                        "Cannot convert path to string for inventory update"
                    );
                    None
                })
            })
            .collect();

        if !path_strs.is_empty() {
            let count = path_strs.len();
            self.inventory.batch_delete_by_path(path_strs)?;
            tracing::debug!(
                target: "drive::commands",
                count = count,
                "Updated local inventory after deletions"
            );
        }

        Ok(())
    }
}

fn should_dehydrate_unpinned(is_placeholder: bool, in_sync: bool, snapshot_differs: bool) -> bool {
    is_placeholder && in_sync && !snapshot_differs
}

fn collect_create_upload_paths(root: &Path, matcher: &IgnoreMatcher) -> Vec<PathBuf> {
    let Ok(root_meta) = std::fs::symlink_metadata(root) else {
        return Vec::new();
    };
    if root_meta.file_type().is_symlink() || matcher.is_match(root) {
        return Vec::new();
    }

    let mut result = vec![root.to_path_buf()];
    if !root_meta.is_dir() {
        return result;
    }

    let mut queue = VecDeque::new();
    queue.push_back(root.to_path_buf());

    while let Some(dir) = queue.pop_front() {
        let Ok(entries) = std::fs::read_dir(&dir) else {
            continue;
        };
        let mut dirs = Vec::new();
        let mut files = Vec::new();
        for entry in entries.flatten() {
            let entry_path = entry.path();
            let Ok(meta) = std::fs::symlink_metadata(&entry_path) else {
                continue;
            };
            if meta.file_type().is_symlink() || matcher.is_match(&entry_path) {
                continue;
            }
            if meta.is_dir() {
                dirs.push(entry_path);
            } else {
                files.push(entry_path);
            }
        }
        dirs.sort();
        files.sort();
        for d in dirs {
            result.push(d.clone());
            queue.push_back(d);
        }
        result.extend(files);
    }

    result
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::drive::mounts::{Credentials, DriveConfig, DriveSyncMode};
    use crate::inventory::{InventoryDb, MetadataEntry, TaskStatus};
    use axum::{
        Router,
        body::Body,
        extract::State,
        http::{Method, Request, StatusCode},
        response::IntoResponse,
        routing::any,
    };
    use std::sync::{Arc, Mutex};
    use tempfile::TempDir;
    use tokio::sync::mpsc;

    #[derive(Debug, Clone)]
    struct RecordedRequest {
        method: Method,
        path: String,
        body: String,
    }

    #[derive(Clone)]
    struct MockServerState {
        requests: Arc<Mutex<Vec<RecordedRequest>>>,
        rename_attempt: Arc<Mutex<usize>>,
        collide_first_rename: bool,
    }

    impl MockServerState {
        fn new(collide_first_rename: bool) -> Self {
            Self {
                requests: Arc::new(Mutex::new(Vec::new())),
                rename_attempt: Arc::new(Mutex::new(0)),
                collide_first_rename,
            }
        }
    }

    async fn mock_handler(
        State(state): State<MockServerState>,
        req: Request<Body>,
    ) -> impl IntoResponse {
        let method = req.method().clone();
        let path = req.uri().path().to_string();
        let bytes = axum::body::to_bytes(req.into_body(), 1024 * 1024)
            .await
            .unwrap_or_default();
        let body = String::from_utf8_lossy(&bytes).to_string();

        state.requests.lock().unwrap().push(RecordedRequest {
            method: method.clone(),
            path: path.clone(),
            body,
        });

        if method == Method::POST && path == "/api/v4/file/rename" {
            let mut attempt = state.rename_attempt.lock().unwrap();
            *attempt += 1;
            if state.collide_first_rename && *attempt == 1 {
                return (
                    StatusCode::OK,
                    axum::Json(serde_json::json!({
                        "code": ErrorCode::ObjectExisted as i32,
                        "msg": "object existed"
                    })),
                );
            }
            return (
                StatusCode::OK,
                axum::Json(serde_json::json!({
                    "code": 0,
                    "msg": "ok",
                    "data": {
                        "type": 0,
                        "id": "file-1",
                        "name": "target.txt",
                        "created_at": "2026-01-01T00:00:00Z",
                        "updated_at": "2026-01-01T00:00:00Z",
                        "size": 12,
                        "path": "cloudreve://my/target.txt"
                    }
                })),
            );
        }

        if method == Method::DELETE && path == "/api/v4/file" {
            return (
                StatusCode::OK,
                axum::Json(serde_json::json!({
                    "code": 0,
                    "msg": "ok"
                })),
            );
        }

        (
            StatusCode::NOT_FOUND,
            axum::Json(serde_json::json!({
                "code": 404,
                "msg": "not found"
            })),
        )
    }

    async fn spawn_mock_server(
        collide_first_rename: bool,
    ) -> (String, MockServerState, tokio::task::JoinHandle<()>) {
        let state = MockServerState::new(collide_first_rename);
        let app = Router::new()
            .fallback(any(mock_handler))
            .with_state(state.clone());
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let handle = tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });
        (format!("http://{}", addr), state, handle)
    }

    async fn create_mount_with_server(
        temp_dir: &TempDir,
        base_url: String,
    ) -> (Arc<Mount>, Uuid, PathBuf) {
        let db_path = temp_dir.path().join("inventory.db");
        let inventory = Arc::new(InventoryDb::with_path(db_path).unwrap());
        let sync_path = temp_dir.path().join("sync");
        std::fs::create_dir_all(&sync_path).unwrap();
        let drive_uuid = Uuid::new_v4();

        // Valid dummy JWT carrying a non-empty `scopes` array so Client::set_tokens_with_expiry accepts it.
        let jwt = "eyJhbGciOiJub25lIn0.eyJzY29wZXMiOlsiKiJdfQ.sig".to_string();
        let config = DriveConfig {
            id: drive_uuid.to_string(),
            name: "Test Drive".to_string(),
            instance_url: base_url,
            remote_path: "cloudreve://my".to_string(),
            credentials: Credentials {
                access_token: Some(jwt),
                refresh_token: "refresh".to_string(),
                refresh_expires: "2099-01-01T00:00:00Z".to_string(),
                access_expires: Some("2099-01-01T00:00:00Z".to_string()),
            },
            sync_path: sync_path.clone(),
            icon_path: None,
            raw_icon_path: None,
            enabled: true,
            user_id: "user".to_string(),
            sync_mode: DriveSyncMode::Full,
            sync_root_id: None,
            package_identity_registered: false,
            ignore_patterns: vec![],
            alternate_urls: vec![],
            routing_mode: cloudreve_api::RoutingMode::Auto,
            pinned_instance_id: None,
            accent_color: None,
            active_endpoint: None,
            route_kind: String::new(),
            active_rtt_ms: None,
            extra: HashMap::new(),
        };

        let (manager_tx, _manager_rx) = mpsc::unbounded_channel();
        let mount = Arc::new(Mount::new(config, inventory, manager_tx).await);
        (mount, drive_uuid, sync_path)
    }

    #[tokio::test]
    async fn delete_event_for_existing_file_preserves_remote_and_enqueues_upload() {
        let temp_dir = TempDir::new().unwrap();
        let (url, state, server) = spawn_mock_server(false).await;
        let (mount, drive_uuid, sync_path) = create_mount_with_server(&temp_dir, url).await;

        let file_path = sync_path.join("photo.png");
        std::fs::write(&file_path, b"updated-image-bytes").unwrap();
        mount
            .inventory
            .insert(
                &MetadataEntry::new(drive_uuid, file_path.to_str().unwrap(), false)
                    .with_etag("v1")
                    .with_local_snapshot(1_000, 3),
            )
            .unwrap();

        let mut events: GroupedFsEvents = HashMap::new();
        events.insert(
            EventKind::Create(CreateKind::Any),
            vec![Event::new(EventKind::Create(CreateKind::File)).add_path(file_path.clone())],
        );
        events.insert(
            EventKind::Modify(ModifyKind::Any),
            vec![Event::new(EventKind::Modify(ModifyKind::Data(
                notify_debouncer_full::notify::event::DataChange::Content,
            )))
            .add_path(file_path.clone())],
        );
        events.insert(
            EventKind::Remove(RemoveKind::Any),
            vec![Event::new(EventKind::Remove(RemoveKind::File)).add_path(file_path.clone())],
        );

        mount.process_fs_events(events).await.unwrap();

        let recorded = state.requests.lock().unwrap().clone();
        assert!(
            !recorded
                .iter()
                .any(|r| r.method == Method::DELETE && r.path == "/api/v4/file"),
            "unexpected remote delete for surviving file: {:?}",
            recorded
        );
        let entry = mount
            .inventory
            .query_by_path(file_path.to_str().unwrap())
            .unwrap()
            .expect("inventory row must be preserved");
        assert_eq!(entry.etag, "v1");

        let tasks = mount.inventory.list_tasks(Some(&mount.id), None).unwrap();
        assert!(
            tasks
                .iter()
                .any(|t| t.local_path == file_path.to_string_lossy()
                    && t.task_type == "upload"
                    && t.status != TaskStatus::Cancelled),
            "expected non-cancelled upload task, got: {:?}",
            tasks
        );

        mount.shutdown().await;
        server.abort();
    }

    #[tokio::test]
    async fn delete_event_only_for_existing_file_enqueues_upload_without_deleting_remote() {
        let temp_dir = TempDir::new().unwrap();
        let (url, state, server) = spawn_mock_server(false).await;
        let (mount, drive_uuid, sync_path) = create_mount_with_server(&temp_dir, url).await;

        let file_path = sync_path.join("report.pdf");
        std::fs::write(&file_path, b"replacement-content").unwrap();
        mount
            .inventory
            .insert(
                &MetadataEntry::new(drive_uuid, file_path.to_str().unwrap(), false)
                    .with_etag("v1")
                    .with_local_snapshot(1_000, 5),
            )
            .unwrap();

        let mut events: GroupedFsEvents = HashMap::new();
        events.insert(
            EventKind::Remove(RemoveKind::Any),
            vec![Event::new(EventKind::Remove(RemoveKind::File)).add_path(file_path.clone())],
        );

        mount.process_fs_events(events).await.unwrap();

        let recorded = state.requests.lock().unwrap().clone();
        assert!(
            !recorded
                .iter()
                .any(|r| r.method == Method::DELETE && r.path == "/api/v4/file"),
            "unexpected remote delete: {:?}",
            recorded
        );
        let entry = mount
            .inventory
            .query_by_path(file_path.to_str().unwrap())
            .unwrap()
            .expect("inventory row must be preserved");
        assert_eq!(entry.etag, "v1");

        let tasks = mount.inventory.list_tasks(Some(&mount.id), None).unwrap();
        assert!(
            tasks
                .iter()
                .any(|t| t.local_path == file_path.to_string_lossy()
                    && t.task_type == "upload"
                    && t.status != TaskStatus::Cancelled),
            "expected upload task for surviving file, got: {:?}",
            tasks
        );

        mount.shutdown().await;
        server.abort();
    }

    #[tokio::test]
    async fn delete_event_for_missing_file_deletes_remote_and_inventory() {
        let temp_dir = TempDir::new().unwrap();
        let (url, state, server) = spawn_mock_server(false).await;
        let (mount, drive_uuid, sync_path) = create_mount_with_server(&temp_dir, url).await;

        let missing_path = sync_path.join("gone.txt");
        mount
            .inventory
            .insert(
                &MetadataEntry::new(drive_uuid, missing_path.to_str().unwrap(), false)
                    .with_etag("v1"),
            )
            .unwrap();

        let mut events: GroupedFsEvents = HashMap::new();
        events.insert(
            EventKind::Remove(RemoveKind::Any),
            vec![Event::new(EventKind::Remove(RemoveKind::File)).add_path(missing_path.clone())],
        );

        mount.process_fs_events(events).await.unwrap();

        let recorded = state.requests.lock().unwrap().clone();
        assert_eq!(recorded.len(), 1);
        assert_eq!(recorded[0].method, Method::DELETE);
        assert_eq!(recorded[0].path, "/api/v4/file");
        assert!(recorded[0].body.contains("cloudreve://my/gone.txt"));
        assert!(
            mount
                .inventory
                .query_by_path(missing_path.to_str().unwrap())
                .unwrap()
                .is_none()
        );

        mount.shutdown().await;
        server.abort();
    }

    #[tokio::test]
    async fn mixed_delete_batch_deletes_only_missing_files() {
        let temp_dir = TempDir::new().unwrap();
        let (url, state, server) = spawn_mock_server(false).await;
        let (mount, drive_uuid, sync_path) = create_mount_with_server(&temp_dir, url).await;

        let missing_path = sync_path.join("removed.png");
        let surviving_path = sync_path.join("kept.png");
        std::fs::write(&surviving_path, b"new-bytes-on-disk").unwrap();

        mount
            .inventory
            .insert(
                &MetadataEntry::new(drive_uuid, missing_path.to_str().unwrap(), false)
                    .with_etag("v-removed"),
            )
            .unwrap();
        mount
            .inventory
            .insert(
                &MetadataEntry::new(drive_uuid, surviving_path.to_str().unwrap(), false)
                    .with_etag("v-kept")
                    .with_local_snapshot(1_000, 4),
            )
            .unwrap();

        let mut events: GroupedFsEvents = HashMap::new();
        events.insert(
            EventKind::Remove(RemoveKind::Any),
            vec![
                Event::new(EventKind::Remove(RemoveKind::File)).add_path(missing_path.clone()),
                Event::new(EventKind::Remove(RemoveKind::File)).add_path(surviving_path.clone()),
            ],
        );

        mount.process_fs_events(events).await.unwrap();

        let recorded = state.requests.lock().unwrap().clone();
        let deletes: Vec<_> = recorded
            .iter()
            .filter(|r| r.method == Method::DELETE && r.path == "/api/v4/file")
            .collect();
        assert_eq!(deletes.len(), 1);
        assert!(deletes[0].body.contains("cloudreve://my/removed.png"));
        assert!(!deletes[0].body.contains("kept.png"));

        assert!(
            mount
                .inventory
                .query_by_path(missing_path.to_str().unwrap())
                .unwrap()
                .is_none()
        );
        assert_eq!(
            mount
                .inventory
                .query_by_path(surviving_path.to_str().unwrap())
                .unwrap()
                .unwrap()
                .etag,
            "v-kept"
        );

        let tasks = mount.inventory.list_tasks(Some(&mount.id), None).unwrap();
        assert!(
            tasks
                .iter()
                .any(|t| t.local_path == surviving_path.to_string_lossy()
                    && t.task_type == "upload"
                    && t.status != TaskStatus::Cancelled)
        );

        mount.shutdown().await;
        server.abort();
    }

    #[tokio::test]
    async fn ignored_temp_rename_onto_tracked_file_reconciles_without_remote_delete() {
        let temp_dir = TempDir::new().unwrap();
        let (url, state, server) = spawn_mock_server(false).await;
        let (mount, drive_uuid, sync_path) = create_mount_with_server(&temp_dir, url).await;

        let temp_source = sync_path.join("~save123.tmp");
        let target_path = sync_path.join("design.png");
        std::fs::write(&target_path, b"atomic-replacement-bytes").unwrap();
        mount
            .inventory
            .insert(
                &MetadataEntry::new(drive_uuid, target_path.to_str().unwrap(), false)
                    .with_etag("v1")
                    .with_local_snapshot(1_000, 4),
            )
            .unwrap();

        let mut events: GroupedFsEvents = HashMap::new();
        events.insert(
            EventKind::Modify(ModifyKind::Name(RenameMode::Both)),
            vec![
                Event::new(EventKind::Modify(ModifyKind::Name(RenameMode::Both)))
                    .add_path(temp_source)
                    .add_path(target_path.clone()),
            ],
        );
        events.insert(
            EventKind::Remove(RemoveKind::Any),
            vec![Event::new(EventKind::Remove(RemoveKind::File)).add_path(target_path.clone())],
        );

        mount.process_fs_events(events).await.unwrap();

        let recorded = state.requests.lock().unwrap().clone();
        assert!(
            !recorded
                .iter()
                .any(|r| r.method == Method::DELETE && r.path == "/api/v4/file"),
            "unexpected remote delete: {:?}",
            recorded
        );
        assert_eq!(
            mount
                .inventory
                .query_by_path(target_path.to_str().unwrap())
                .unwrap()
                .unwrap()
                .etag,
            "v1"
        );
        let tasks = mount.inventory.list_tasks(Some(&mount.id), None).unwrap();
        assert!(
            tasks
                .iter()
                .any(|t| t.local_path == target_path.to_string_lossy()
                    && t.task_type == "upload"
                    && t.status != TaskStatus::Cancelled),
            "expected upload task for atomic save destination, got: {:?}",
            tasks
        );

        mount.shutdown().await;
        server.abort();
    }

    #[tokio::test]
    async fn same_dir_rename_overwrite_deletes_colliding_target_and_retries() {
        let temp_dir = TempDir::new().unwrap();
        let (url, state, server) = spawn_mock_server(true).await;
        let (mount, drive_uuid, sync_path) = create_mount_with_server(&temp_dir, url).await;

        let source_path = sync_path.join("source.txt");
        let target_path = sync_path.join("target.txt");
        std::fs::write(&source_path, b"new-content").unwrap();
        std::fs::write(&target_path, b"old-content").unwrap();
        mount
            .inventory
            .insert(
                &MetadataEntry::new(drive_uuid, source_path.to_str().unwrap(), false)
                    .with_etag("v-src"),
            )
            .unwrap();

        mount
            .rename(source_path.clone(), target_path.clone())
            .await
            .unwrap();

        let recorded = state.requests.lock().unwrap().clone();
        assert_eq!(recorded.len(), 3, "expected [rename, delete, rename], got: {:?}", recorded);
        assert_eq!(recorded[0].method, Method::POST);
        assert_eq!(recorded[0].path, "/api/v4/file/rename");
        assert_eq!(recorded[1].method, Method::DELETE);
        assert_eq!(recorded[1].path, "/api/v4/file");
        assert!(recorded[1].body.contains("cloudreve://my/target.txt"));
        assert_eq!(recorded[2].method, Method::POST);
        assert_eq!(recorded[2].path, "/api/v4/file/rename");

        mount.shutdown().await;
        server.abort();
    }

    #[tokio::test]
    async fn untracked_source_rename_skips_remote_rename() {
        let temp_dir = TempDir::new().unwrap();
        let (url, state, server) = spawn_mock_server(false).await;
        let (mount, _drive_uuid, sync_path) = create_mount_with_server(&temp_dir, url).await;
        mount
            .update_ignore_patterns(vec!["*.tmp".to_string()])
            .await
            .unwrap();

        let source_path = sync_path.join("untracked-tmp.txt");
        let target_path = sync_path.join("target.txt");
        std::fs::write(&source_path, b"temp").unwrap();

        mount.rename(source_path, target_path).await.unwrap();

        let recorded = state.requests.lock().unwrap().clone();
        assert!(
            recorded.is_empty(),
            "untracked source should not invoke remote rename, got: {:?}",
            recorded
        );

        mount.shutdown().await;
        server.abort();
    }

    #[test]
    fn should_dehydrate_unpinned_cases() {
        assert!(should_dehydrate_unpinned(true, true, false));
        assert!(!should_dehydrate_unpinned(true, true, true));
        assert!(!should_dehydrate_unpinned(true, false, false));
        assert!(!should_dehydrate_unpinned(false, true, false));
        assert!(!should_dehydrate_unpinned(false, false, true));
    }

    #[test]
    fn compute_excluded_attributes_sets_both_pin_bits() {
        use crate::cfapi::placeholder::compute_excluded_attributes;
        let archive = 0x20;
        let dir = 0x10;
        let pinned = 0x0008_0000;
        let unpinned = 0x0010_0000;
        assert_eq!(
            compute_excluded_attributes(archive, pinned, unpinned),
            0x0018_0020
        );
        assert_eq!(
            compute_excluded_attributes(dir, pinned, unpinned),
            0x0018_0010
        );
    }

    #[tokio::test]
    async fn populated_dir_create_enqueues_parent_and_children_in_order() {
        let temp_dir = TempDir::new().unwrap();
        let (url, _state, server) = spawn_mock_server(false).await;
        let (mount, _drive_uuid, sync_path) = create_mount_with_server(&temp_dir, url).await;
        mount
            .update_ignore_patterns(vec!["*.tmp".to_string()])
            .await
            .unwrap();

        let dir_path = sync_path.join("moved_in");
        let sub_dir = dir_path.join("nested");
        let file_a = dir_path.join("alpha.txt");
        let file_b = sub_dir.join("beta.txt");
        let ignored_tmp = dir_path.join("scratch.tmp");
        std::fs::create_dir_all(&sub_dir).unwrap();
        std::fs::write(&file_a, b"alpha").unwrap();
        std::fs::write(&file_b, b"beta").unwrap();
        std::fs::write(&ignored_tmp, b"temp").unwrap();

        let mut events: GroupedFsEvents = HashMap::new();
        events.insert(
            EventKind::Create(CreateKind::Folder),
            vec![Event::new(EventKind::Create(CreateKind::Folder)).add_path(dir_path.clone())],
        );

        mount.process_fs_events(events).await.unwrap();

        let tasks = mount.inventory.list_tasks(Some(&mount.id), None).unwrap();
        let upload_paths: Vec<PathBuf> = tasks
            .iter()
            .filter(|t| t.task_type == "upload" && t.status != TaskStatus::Cancelled)
            .map(|t| PathBuf::from(&t.local_path))
            .collect();

        assert!(upload_paths.contains(&dir_path));
        assert!(upload_paths.contains(&sub_dir));
        assert!(upload_paths.contains(&file_a));
        assert!(upload_paths.contains(&file_b));
        assert!(!upload_paths.contains(&ignored_tmp));

        let pos_dir = upload_paths.iter().position(|p| p == &dir_path).unwrap();
        let pos_sub = upload_paths.iter().position(|p| p == &sub_dir).unwrap();
        let pos_a = upload_paths.iter().position(|p| p == &file_a).unwrap();
        let pos_b = upload_paths.iter().position(|p| p == &file_b).unwrap();
        assert!(pos_dir < pos_sub);
        assert!(pos_dir < pos_a);
        assert!(pos_sub < pos_b);

        mount.shutdown().await;
        server.abort();
    }

    #[tokio::test]
    async fn rename_to_ignored_destination_drops_stale_inventory_and_keeps_local_file() {
        let temp_dir = TempDir::new().unwrap();
        let (url, state, server) = spawn_mock_server(false).await;
        let (mount, drive_uuid, sync_path) = create_mount_with_server(&temp_dir, url).await;
        mount
            .update_ignore_patterns(vec!["*.tmp".to_string()])
            .await
            .unwrap();

        let tracked_path = sync_path.join("doc.txt");
        let ignored_dest = sync_path.join("doc.tmp");
        std::fs::write(&ignored_dest, b"keep-local-bytes").unwrap();
        mount
            .inventory
            .insert(
                &MetadataEntry::new(drive_uuid, tracked_path.to_str().unwrap(), false)
                    .with_etag("v1"),
            )
            .unwrap();
        mount
            .inventory
            .insert(
                &MetadataEntry::new(drive_uuid, ignored_dest.to_str().unwrap(), false)
                    .with_etag("stale"),
            )
            .unwrap();

        mount
            .rename_completed(tracked_path.clone(), ignored_dest.clone())
            .await
            .unwrap();

        assert!(ignored_dest.exists());
        assert!(
            mount
                .inventory
                .query_by_path(tracked_path.to_str().unwrap())
                .unwrap()
                .is_none()
        );
        assert!(
            mount
                .inventory
                .query_by_path(ignored_dest.to_str().unwrap())
                .unwrap()
                .is_none()
        );
        assert!(state.requests.lock().unwrap().is_empty());

        mount.shutdown().await;
        server.abort();
    }

    #[tokio::test]
    async fn process_fs_events_ignored_create_drops_stale_inventory_and_keeps_local_file() {
        let temp_dir = TempDir::new().unwrap();
        let (url, _state, server) = spawn_mock_server(false).await;
        let (mount, drive_uuid, sync_path) = create_mount_with_server(&temp_dir, url).await;
        mount
            .update_ignore_patterns(vec!["*.tmp".to_string()])
            .await
            .unwrap();

        let ignored_file = sync_path.join("draft.tmp");
        std::fs::write(&ignored_file, b"draft-bytes").unwrap();
        mount
            .inventory
            .insert(
                &MetadataEntry::new(drive_uuid, ignored_file.to_str().unwrap(), false)
                    .with_etag("stale"),
            )
            .unwrap();

        let mut events: GroupedFsEvents = HashMap::new();
        events.insert(
            EventKind::Create(CreateKind::File),
            vec![Event::new(EventKind::Create(CreateKind::File)).add_path(ignored_file.clone())],
        );

        mount.process_fs_events(events).await.unwrap();

        assert!(ignored_file.exists());
        assert!(
            mount
                .inventory
                .query_by_path(ignored_file.to_str().unwrap())
                .unwrap()
                .is_none()
        );
        let tasks = mount.inventory.list_tasks(Some(&mount.id), None).unwrap();
        assert!(
            !tasks
                .iter()
                .any(|t| t.local_path == ignored_file.to_string_lossy() && t.task_type == "upload")
        );

        mount.shutdown().await;
        server.abort();
    }
}
