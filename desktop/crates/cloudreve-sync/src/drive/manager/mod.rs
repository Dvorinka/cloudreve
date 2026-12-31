mod command_handlers;
pub(crate) mod favicon;
mod types;

pub use types::*;

use crate::config::{tighten_private, write_private};
use crate::drive::commands::ManagerCommand;
use crate::drive::mounts::{Credentials, DriveConfig, DriveSyncMode, Mount};
use cloudreve_api::{EndpointRouter, RouteState, RoutingMode, is_local_endpoint};
use crate::inventory::InventoryDb;
use crate::tasks::TaskProgress;
use crate::EventBroadcaster;
use anyhow::{Context, Result};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;
use std::{fs, thread};
use tokio::sync::{mpsc, Mutex, RwLock};

pub struct DriveManager {
    pub(super) drives: Arc<RwLock<HashMap<String, Arc<Mount>>>>,
    /// Drives that failed to start during load, retained for display/retry
    /// and persisted back to drives.json.
    failed_drives: Arc<RwLock<HashMap<String, FailedDrive>>>,
    config_dir: PathBuf,
    pub(super) inventory: Arc<InventoryDb>,
    pub(super) command_tx: mpsc::UnboundedSender<ManagerCommand>,
    pub(super) command_rx: Arc<Mutex<Option<mpsc::UnboundedReceiver<ManagerCommand>>>>,
    pub(super) processor_handle: Arc<Mutex<Option<tokio::task::JoinHandle<()>>>>,
    pub(super) event_broadcaster: Arc<EventBroadcaster>,
    /// Serializes config persistence against drive insertion. Mounts send
    /// `PersistConfig` from their startup task, which can run before
    /// `add_drive` has inserted them into `drives`; without this guard the
    /// persist would serialize a partial map and clobber drives.json.
    persist_lock: Mutex<()>,
}

impl DriveManager {
    /// Create a new DriveManager instance
    pub fn new(event_broadcaster: Arc<EventBroadcaster>) -> Result<Self> {
        let config_dir = Self::get_config_dir()?;

        // Ensure config directory exists
        if !config_dir.exists() {
            fs::create_dir_all(&config_dir)
                .context("Failed to create .cloudreve config directory")?;
        }

        let (command_tx, command_rx) = mpsc::unbounded_channel();

        Ok(Self {
            config_dir,
            drives: Arc::new(RwLock::new(HashMap::new())),
            failed_drives: Arc::new(RwLock::new(HashMap::new())),
            inventory: Arc::new(InventoryDb::new().context("Failed to create inventory database")?),
            command_tx,
            command_rx: Arc::new(Mutex::new(Some(command_rx))),
            processor_handle: Arc::new(Mutex::new(None)),
            event_broadcaster: event_broadcaster,
            persist_lock: Mutex::new(()),
        })
    }

    pub fn get_inventory(&self) -> Arc<InventoryDb> {
        self.inventory.clone()
    }

    /// Get the .cloudreve config directory path
    fn get_config_dir() -> Result<PathBuf> {
        let home_dir = dirs::home_dir().context("Failed to get user home directory")?;
        Ok(home_dir.join(".cloudreve"))
    }

    /// Get the config file path
    fn get_config_file(&self) -> PathBuf {
        self.config_dir.join("drives.json")
    }

    /// Load drive configurations from disk
    pub async fn load(&self) -> Result<()> {
        let config_file = self.get_config_file();

        if !config_file.exists() {
            tracing::info!(target: "drive", "No existing drive config found, starting fresh");
            return Ok(());
        }

        tracing::debug!(target: "drive", path = %config_file.display(), "Loading drive configurations");

        let content =
            fs::read_to_string(&config_file).context("Failed to read drive config file")?;
        let _ = tighten_private(&config_file);

        let state: DriveState =
            serde_json::from_str(&content).context("Failed to parse drive config")?;

        // Add drives to manager
        let mut count = 0;
        let mut failed: HashMap<String, FailedDrive> = HashMap::new();
        for config in state.drives.iter() {
            match self.add_drive(config.clone()).await {
                Ok(_) => {
                    count += 1;
                }
                Err(e) => {
                    tracing::error!(target: "drive", drive_id = %config.id, error = ?e, "Failed to add drive, skipping");
                    let mut failed_config = config.clone();
                    failed_config.credentials.refresh_token =
                        crate::credentials::protect_refresh_token(
                            &failed_config.id,
                            &failed_config.credentials.refresh_token,
                        );
                    failed.insert(
                        failed_config.id.clone(),
                        FailedDrive {
                            config: failed_config,
                            error: format!("{e:#}"),
                        },
                    );
                    // crate::utils::toast::send_warning_toast(
                    //     &t!("driveLoadFailed"),
                    //     &format!("{}: {}", config.name, e),
                    // );
                }
            }
        }
        let failed_count = failed.len();
        *self.failed_drives.write().await = failed;

        tracing::info!(
            target: "drive",
            count = count,
            failed = failed_count,
            "Loaded drive(s) from config"
        );

        // Mounts mutate their config during startup (credential refresh,
        // package-identity repair) and request persistence asynchronously;
        // write the final state once every drive is inserted so none of
        // those updates are lost to a mid-load persist.
        if let Err(e) = self.persist().await {
            tracing::warn!(target: "drive", error = %e, "Failed to persist config after load");
        }

        // Remove inventory (including lingering conflicts) for drives that are no
        // longer present in the configuration. This prevents stale metadata from
        // accumulating when a drive is deleted externally or the config is reset.
        self.cleanup_orphaned_inventory().await;

        Ok(())
    }

    /// Delete inventory rows for drives that exist in the database but are not
    /// currently configured.
    async fn cleanup_orphaned_inventory(&self) {
        let configured_ids: std::collections::HashSet<String> = {
            let read_guard = self.drives.read().await;
            let failed_guard = self.failed_drives.read().await;
            read_guard
                .keys()
                .chain(failed_guard.keys())
                .cloned()
                .collect()
        };

        let inventory_ids = match self.inventory.list_drive_ids() {
            Ok(ids) => ids,
            Err(e) => {
                tracing::warn!(
                    target: "drive::manager",
                    error = %e,
                    "Failed to list inventory drive IDs during cleanup"
                );
                return;
            }
        };

        for drive_id in inventory_ids {
            if !configured_ids.contains(&drive_id) {
                tracing::info!(
                    target: "drive::manager",
                    drive_id = %drive_id,
                    "Removing orphaned inventory for drive no longer in config"
                );
                if let Err(e) = self.inventory.nuke_drive(&drive_id) {
                    tracing::error!(
                        target: "drive::manager",
                        drive_id = %drive_id,
                        error = %e,
                        "Failed to remove orphaned inventory"
                    );
                }
            }
        }
    }

    /// Persist drive configurations to disk
    pub async fn persist(&self) -> Result<()> {
        let config_file = self.get_config_file();
        let _persist_guard = self.persist_lock.lock().await;
        let write_guard = self.drives.write().await;

        tracing::debug!(target: "drive", path = %config_file.display(), count = write_guard.len(), "Persisting drive configurations");

        let mut new_state = DriveState::default();

        // Update drive states from underlying mounts
        for (_, mount) in write_guard.iter() {
            let config = mount.get_config().await;
            new_state.drives.push(config);
        }
        // Keep drives that failed to start in the config so a transient
        // startup error never deletes them or their credentials.
        {
            let failed_guard = self.failed_drives.read().await;
            for failed in failed_guard.values() {
                new_state.drives.push(failed.config.clone());
            }
        }

        let content =
            serde_json::to_string_pretty(&new_state).context("Failed to serialize drive state")?;
        write_private(&config_file, content.as_bytes())
            .context("Failed to write drive config file")?;

        tracing::info!(target: "drive", count = new_state.drives.len(), "Persisted drive(s) to config");

        Ok(())
    }

    /// Register a callback to be invoked when status UI changes
    /// This is a dummy implementation that calls the callback every 30 seconds
    pub fn register_on_status_ui_changed<F>(&self, fnc: F) -> Result<()>
    where
        F: Fn() + Send + 'static,
    {
        thread::spawn(move || loop {
            thread::sleep(Duration::from_secs(30));
            tracing::trace!(target: "drive::manager", "Register_on_status_ui_changed: Invoking status UI changed callback");
            fnc();
        });
        Ok(())
    }

    /// Add a new drive
    pub async fn add_drive(&self, mut config: DriveConfig) -> Result<String> {
        // Move the refresh token into the OS credential store when available.
        // Covers newly-added drives and migrates plaintext tokens read from
        // drives.json on load in one place.
        config.credentials.refresh_token = crate::credentials::protect_refresh_token(
            &config.id,
            &config.credentials.refresh_token,
        );

        // Fetch favicon if icon_path is not set or doesn't exist
        if config.icon_path.is_none()
            || !config
                .icon_path
                .as_ref()
                .map(|p| std::path::Path::new(p).exists())
                .unwrap_or(false)
        {
            match favicon::fetch_and_save_favicon(&config.instance_url).await {
                Ok(result) => {
                    tracing::info!(target: "drive", ico_path = %result.ico_path, raw_path = %result.raw_path, "Favicon fetched successfully");
                    config.icon_path = Some(result.ico_path);
                    config.raw_icon_path = Some(result.raw_path);
                }
                Err(e) => {
                    tracing::warn!(target: "drive", error = %e, "Failed to fetch favicon, continuing without icon");
                }
            }
        }

        // Create and start the mount before acquiring the write lock
        // to avoid holding the lock during potentially long-running operations.
        // Hold the persist guard from here so a PersistConfig fired by the
        // mount's startup task can't serialize the drives map before this
        // mount has been inserted.
        let _persist_guard = self.persist_lock.lock().await;
        let mut mount = Mount::new(
            config.clone(),
            self.inventory.clone(),
            self.command_tx.clone(),
        )
        .await;
        if let Err(e) = mount.start().await {
            tracing::error!(target: "drive", error = ?e, "Failed to start drive");
            return Err(e).context("Failed to start drive");
        }

        let mount_arc = Arc::new(mount);
        mount_arc.spawn_command_processor(mount_arc.clone()).await;
        mount_arc
            .spawn_remote_event_processor(mount_arc.clone())
            .await;
        mount_arc.spawn_endpoint_probe_task().await;
        mount_arc.spawn_props_refresh_task().await;
        mount_arc.spawn_conflict_monitor_task().await;

        // Spawn initial sync in the background so add_drive returns immediately
        let mount_for_sync = mount_arc.clone();
        let initial_sync_handle = tokio::spawn(async move {
            let sync_path = mount_for_sync.config.read().await.data_root();
            tracing::info!(target: "drive", id = %mount_for_sync.id, path = %sync_path.display(), "Starting background initial sync");
            if let Err(e) = mount_for_sync
                .sync_paths(vec![sync_path], crate::drive::sync::SyncMode::FullHierarchy)
                .await
            {
                tracing::error!(target: "drive", id = %mount_for_sync.id, error = ?e, "Background initial sync failed");
            } else {
                tracing::info!(target: "drive", id = %mount_for_sync.id, "Background initial sync completed");
            }
        });
        mount_arc.set_initial_sync_handle(initial_sync_handle).await;

        let mut write_guard = self.drives.write().await;
        let id = mount_arc.id.clone();
        write_guard.insert(id.clone(), mount_arc);
        // A retried drive is now mounted; drop its failed entry so persist
        // cannot write the same config twice.
        self.failed_drives.write().await.remove(&id);
        Ok(id)
    }

    // Search drive by child file path.
    // Child path can be up to the sync root path.
    pub async fn search_drive_by_child_path(&self, path: &str) -> Option<Arc<Mount>> {
        let read_guard = self.drives.read().await;

        // Convert the input path to an absolute PathBuf for comparison
        let target_path = PathBuf::from(path);
        let target_path = match target_path.canonicalize() {
            Ok(p) => p,
            Err(_) => {
                // If canonicalize fails (e.g., path doesn't exist), try to work with the original path
                target_path
            }
        };

        // Iterate through all drives and check if the target path is under their sync root
        for (_, mount) in read_guard.iter() {
            let sync_path = mount.get_sync_path().await;

            // Normalize the sync path
            let sync_path = match sync_path.canonicalize() {
                Ok(p) => p,
                Err(_) => sync_path,
            };

            // Check if target_path starts with sync_path (is a child of sync_path)
            if target_path.starts_with(&sync_path) {
                return Some(mount.clone());
            }
        }

        None
    }

    /// Remove a drive by ID
    ///
    /// This will:
    /// 1. Stop and delete the mount (unregister sync root, cleanup inventory)
    /// 2. Remove the drive from the manager's drive map
    ///
    /// Note: The caller is responsible for calling `persist()` after this to save the config.
    pub async fn remove_drive(&self, id: &str) -> Result<Option<DriveConfig>> {
        // Remove an active mount if present.
        let mount = { self.drives.write().await.remove(id) };
        let mount = match mount {
            Some(m) => m,
            None => {
                // Fall back to a drive whose startup failed.
                let failed = { self.failed_drives.write().await.remove(id) };
                let Some(failed) = failed else {
                    return Ok(None);
                };
                let config = failed.config;
                if let Err(e) = self.inventory.nuke_drive(id) {
                    tracing::error!(
                        target: "drive::manager",
                        drive_id = %id,
                        error = %e,
                        "Failed to nuke failed drive inventory"
                    );
                }
                crate::credentials::delete_refresh_token(id);
                #[cfg(not(windows))]
                if let Err(e) = crate::drive::sidebar::unpin(&config.sync_path) {
                    tracing::warn!(
                        target: "drive::manager",
                        drive_id = %id,
                        error = %e,
                        "Failed to remove file-manager sidebar entry"
                    );
                }
                #[cfg(target_os = "linux")]
                if config.is_ondemand() {
                    let store = config.data_root();
                    let tmp = crate::drive::fuse_fs::CloudreveFs::tmp_dir(&store, &config.id);
                    for dir in [store, tmp] {
                        if let Err(e) = std::fs::remove_dir_all(&dir)
                            && e.kind() != std::io::ErrorKind::NotFound
                        {
                            tracing::warn!(
                                target: "drive::manager",
                                drive_id = %id,
                                path = %dir.display(),
                                error = %e,
                                "Failed to remove FUSE store directory"
                            );
                        }
                    }
                }
                if self.is_empty().await {
                    self.event_broadcaster.no_drive();
                }
                tracing::info!(
                    target: "drive::manager",
                    drive_id = %id,
                    "Failed drive removed successfully"
                );
                return Ok(Some(config));
            }
        };

        // Get the config before deleting the mount
        let config = mount.get_config().await;

        // Delete the mount (unregister sync root, cleanup, etc.)
        mount.delete().await.context("Failed to delete mount")?;
        crate::credentials::delete_refresh_token(id);

        // Broadcast no_drive event if no drives remain
        if self.is_empty().await {
            self.event_broadcaster.no_drive();
        }

        tracing::info!(target: "drive::manager", drive_id = %id, "Drive removed successfully");

        Ok(Some(config))
    }

    /// Retry starting a drive that failed to load. The config and inventory
    /// were retained, so a successful retry resumes the existing drive.
    pub async fn retry_drive(&self, id: &str) -> Result<()> {
        let config = {
            let failed_guard = self.failed_drives.read().await;
            failed_guard.get(id).map(|failed| failed.config.clone())
        };
        let Some(config) = config else {
            return Err(anyhow::anyhow!("Drive not found: {}", id));
        };

        match self.add_drive(config).await {
            Ok(_) => {
                self.persist().await?;
                tracing::info!(
                    target: "drive::manager",
                    drive_id = %id,
                    "Drive started after retry"
                );
                Ok(())
            }
            Err(e) => {
                let message = format!("{e:#}");
                if let Some(failed) = self.failed_drives.write().await.get_mut(id) {
                    failed.error = message;
                }
                Err(e)
            }
        }
    }

    /// Get a drive by ID
    pub async fn get_drive(&self, id: &str) -> Option<Arc<Mount>> {
        let read_guard = self.drives.read().await;
        read_guard.get(id).cloned()
    }

    /// List all drives
    pub async fn list_drives(&self) -> Vec<DriveConfig> {
        let read_guard = self.drives.read().await;
        let mut drives = Vec::with_capacity(read_guard.len());

        for mount in read_guard.values() {
            drives.push(mount.get_config().await);
        }
        drop(read_guard);
        let failed = self.failed_drives.read().await;
        drives.extend(failed.values().map(|failed| failed.config.clone()));

        drives
    }

    /// Return whether there are currently no configured drives.
    pub async fn is_empty(&self) -> bool {
        if !self.drives.read().await.is_empty() {
            return false;
        }
        self.failed_drives.read().await.is_empty()
    }

    /// Update drive configuration
    pub async fn update_drive(&self, _id: &str, _config: DriveConfig) -> Result<()> {
        // let mut write_guard = self.drives.write().await;
        // if write_guard.contains_key(id) {
        //     // write_guard.insert(id.to_string(), Mount::new(config.clone()));
        //     Ok(())
        // } else {
        //     anyhow::bail!("Drive not found: {}", id)
        // }
        Err(anyhow::anyhow!("Not implemented"))
    }

    /// Update drive credentials for reauthorization.
    ///
    /// This updates the name, instance_url, and credentials for an existing drive.
    /// It also clears and re-fetches the site icon.
    ///
    /// # Arguments
    /// * `id` - The drive ID to update
    /// * `name` - New drive name
    /// * `instance_url` - New instance URL
    /// * `credentials` - New credentials
    /// * `user_id` - The user ID from the new authorization (must match original)
    ///
    /// # Errors
    /// Returns an error if:
    /// - Drive is not found
    /// - The user_id doesn't match the original drive's user_id
    pub async fn update_drive_credentials(
        &self,
        id: &str,
        name: String,
        instance_url: String,
        credentials: Credentials,
        user_id: &str,
    ) -> Result<()> {
        let read_guard = self.drives.read().await;
        let mount = read_guard
            .get(id)
            .ok_or_else(|| anyhow::anyhow!("Drive not found: {}", id))?;

        // Check if user_id matches
        {
            let config = mount.config.read().await;
            if config.user_id != user_id {
                return Err(anyhow::anyhow!(t!("userIdMismatch")));
            }
        }

        // Update the config
        let mut config = mount.config.write().await;

        // Clear old icon files if they exist
        if let Some(ref ico_path) = config.icon_path {
            if std::path::Path::new(ico_path).exists() {
                if let Err(e) = std::fs::remove_file(ico_path) {
                    tracing::warn!(target: "drive::manager", drive_id = %id, error = %e, "Failed to remove old ICO file");
                }
            }
        }
        if let Some(ref raw_path) = config.raw_icon_path {
            if std::path::Path::new(raw_path).exists() {
                if let Err(e) = std::fs::remove_file(raw_path) {
                    tracing::warn!(target: "drive::manager", drive_id = %id, error = %e, "Failed to remove old raw icon file");
                }
            }
        }

        // Update fields
        config.name = name;
        let primary_changed = config.instance_url != instance_url;
        config.instance_url = instance_url.clone();
        if primary_changed {
            // Never reuse an instance_id pin learned from a different server.
            config.pinned_instance_id = None;
        }
        config.active_endpoint = Some(instance_url.clone());
        config.route_kind = if is_local_endpoint(&instance_url) {
            "lan".to_string()
        } else {
            "public".to_string()
        };
        config.credentials = credentials.clone();
        config.credentials.refresh_token = crate::credentials::protect_refresh_token(
            &config.id,
            &credentials.refresh_token,
        );

        // Clear icon paths - will be re-fetched
        config.icon_path = None;
        config.raw_icon_path = None;

        // Fetch new favicon
        match favicon::fetch_and_save_favicon(&instance_url).await {
            Ok(result) => {
                tracing::info!(target: "drive::manager", drive_id = %id, ico_path = %result.ico_path, raw_path = %result.raw_path, "Favicon re-fetched successfully");
                config.icon_path = Some(result.ico_path);
                config.raw_icon_path = Some(result.raw_path);
            }
            Err(e) => {
                tracing::warn!(target: "drive::manager", drive_id = %id, error = %e, "Failed to re-fetch favicon, continuing without icon");
            }
        }

        drop(config);

        // Point the client at the (possibly new) primary endpoint.
        mount.cr_client.set_base_url(&instance_url);

        // Update the client's tokens
        mount
            .cr_client
            .set_tokens_with_expiry(&cloudreve_api::models::user::Token {
                access_token: credentials.access_token.clone().unwrap_or_default(),
                refresh_token: credentials.refresh_token.clone(),
                access_expires: credentials.access_expires.clone().unwrap_or_default(),
                refresh_expires: credentials.refresh_expires.clone(),
            })
            .await?;

        // Clear the credential expired flag since we got new credentials
        mount.set_credential_expired(false).await;

        tracing::info!(target: "drive::manager", drive_id = %id, "Drive credentials updated successfully");

        Ok(())
    }

    /// Get the ignore patterns for a drive
    pub async fn get_ignore_patterns(&self, id: &str) -> Result<Vec<String>> {
        let read_guard = self.drives.read().await;
        let mount = read_guard
            .get(id)
            .ok_or_else(|| anyhow::anyhow!("Drive not found: {}", id))?;
        let config = mount.config.read().await;
        Ok(config.ignore_patterns.clone())
    }

    /// Update the ignore patterns for a drive.
    ///
    /// Validates patterns, updates the config, and rebuilds the `IgnoreMatcher`.
    pub async fn update_ignore_patterns(&self, id: &str, patterns: Vec<String>) -> Result<()> {
        let read_guard = self.drives.read().await;
        let mount = read_guard
            .get(id)
            .ok_or_else(|| anyhow::anyhow!("Drive not found: {}", id))?;
        mount.update_ignore_patterns(patterns).await
    }

    /// Update endpoint routing settings for a drive and refresh the active route.
    pub async fn update_drive_endpoints(
        &self,
        id: &str,
        primary_url: Option<String>,
        alternate_urls: Vec<String>,
        routing_mode: RoutingMode,
    ) -> Result<RouteState> {
        let mount = {
            let read_guard = self.drives.read().await;
            read_guard
                .get(id)
                .cloned()
                .ok_or_else(|| anyhow::anyhow!("Drive not found: {}", id))?
        };

        let mut alternates = Vec::new();
        for alt in alternate_urls {
            let trimmed = alt.trim().trim_end_matches('/').to_string();
            if !trimmed.is_empty() && !alternates.contains(&trimmed) {
                alternates.push(trimmed);
            }
        }
        {
            let mut config = mount.config.write().await;
            if let Some(primary) = primary_url {
                let normalized = cloudreve_api::normalize_site_url(&primary);
                if !normalized.is_empty() {
                    config.instance_url = normalized;
                }
            }
            let primary = config.instance_url.clone();
            alternates.retain(|alt| alt != &primary);
            config.alternate_urls = alternates;
            config.routing_mode = routing_mode;
        }
        let state = mount.refresh_endpoints(true).await;
        Ok(state)
    }

    /// Probe endpoints for a drive without changing its persisted configuration.
    pub async fn test_drive_endpoints(
        &self,
        id: &str,
        alternate_urls: Option<Vec<String>>,
        routing_mode: Option<RoutingMode>,
    ) -> Result<RouteState> {
        let mount = {
            let read_guard = self.drives.read().await;
            read_guard
                .get(id)
                .cloned()
                .ok_or_else(|| anyhow::anyhow!("Drive not found: {}", id))?
        };
        let (primary, configured_alternates, configured_mode, pinned) = {
            let config = mount.config.read().await;
            (
                config.instance_url.clone(),
                config.alternate_urls.clone(),
                config.routing_mode,
                config.pinned_instance_id.clone(),
            )
        };
        let alternates = alternate_urls.unwrap_or(configured_alternates);
        let mode = routing_mode.unwrap_or(configured_mode);
        let router = EndpointRouter::new();
        let state = router
            .probe_account(
                &primary,
                &alternates,
                mode,
                pinned.as_deref(),
                true,
            )
            .await;
        Ok(state)
    }

    /// Set or clear the optional accent color for a drive.
    pub async fn set_drive_accent(&self, id: &str, accent_color: Option<String>) -> Result<()> {
        let mount = {
            let read_guard = self.drives.read().await;
            read_guard
                .get(id)
                .cloned()
                .ok_or_else(|| anyhow::anyhow!("Drive not found: {}", id))?
        };
        let mut config = mount.config.write().await;
        config.accent_color = accent_color
            .map(|value| value.trim().to_string())
            .filter(|value| !value.is_empty());
        Ok(())
    }

    /// Enable/disable a drive
    pub async fn set_drive_enabled(&self, _id: &str, _enabled: bool) -> Result<()> {
        Err(anyhow::anyhow!("Not implemented"))
    }

    /// Placeholder: Start syncing a drive
    pub async fn start_sync(&self, _id: &str) -> Result<()> {
        Err(anyhow::anyhow!("Not implemented"))
    }

    /// Placeholder: Stop syncing a drive
    pub async fn stop_sync(&self, _id: &str) -> Result<()> {
        Err(anyhow::anyhow!("Not implemented"))
    }

    /// Get a summary of the current status including all drives and recent tasks.
    ///
    /// # Arguments
    /// * `drive_id` - Optional drive ID to filter tasks. If None, returns tasks from all drives.
    ///                Note: drives list always returns all drives regardless of this filter.
    pub async fn get_status_summary(&self, drive_id: Option<&str>) -> Result<StatusSummary> {
        // Get all drive configs (unfiltered)
        let read_guard = self.drives.read().await;
        let mut drives = Vec::with_capacity(read_guard.len());
        for mount in read_guard.values() {
            drives.push(mount.get_config().await);
        }
        drives.extend(
            self.failed_drives
                .read()
                .await
                .values()
                .map(|failed| failed.config.clone()),
        );

        // Query recent tasks from inventory (filtered by drive_id if provided)
        let recent_tasks = self
            .inventory
            .query_recent_tasks(drive_id)
            .context("Failed to query recent tasks")?;
        // Conflict resolution is intentionally part of the status summary rather
        // than inferred from failed upload tasks. The task error text can differ
        // by backend response or locale, while `conflict_state = pending` is the
        // durable inventory state used by the resolver.
        let pending_conflicts = self
            .inventory
            .query_pending_conflicts(drive_id)
            .context("Failed to query pending conflicts")?
            .into_iter()
            .map(Into::into)
            .collect();

        // Collect running task progress from all task queues
        // Build a map of task_id -> TaskProgress for quick lookup
        let mut progress_map: HashMap<String, TaskProgress> = HashMap::new();

        if let Some(drive_filter) = drive_id {
            // If filtering by drive, only get progress from that drive's task queue
            if let Some(mount) = read_guard.get(drive_filter) {
                for progress in mount.task_queue.ongoing_progress().await {
                    progress_map.insert(progress.task_id.clone(), progress);
                }
            }
        } else {
            // Get progress from all drives
            for mount in read_guard.values() {
                for progress in mount.task_queue.ongoing_progress().await {
                    progress_map.insert(progress.task_id.clone(), progress);
                }
            }
        }

        // Merge progress info into active tasks
        let active_tasks: Vec<TaskWithProgress> = recent_tasks
            .active
            .into_iter()
            .map(|task| {
                let progress = progress_map.remove(&task.id);
                TaskWithProgress {
                    task,
                    live_progress: progress,
                }
            })
            .collect();

        Ok(StatusSummary {
            drives,
            active_tasks,
            finished_tasks: recent_tasks.finished,
            pending_conflicts,
        })
    }

    /// Get drive status by sync root ID (CFAPI ID) for the Windows Shell Status UI.
    ///
    /// # Arguments
    /// * `syncroot_id` - The sync root ID string (e.g., "cloudreve<hash>!S-1-5-21-xxx!user_id")
    ///
    /// # Returns
    /// * `Ok(Some(DriveStatusUI))` - Drive status if found
    /// * `Ok(None)` - No drive found with the given sync root ID
    /// * `Err` - An error occurred
    pub async fn get_drive_status_by_syncroot_id(
        &self,
        syncroot_id: &str,
    ) -> Result<Option<DriveStatusUI>> {
        let read_guard = self.drives.read().await;

        // Find the drive with matching sync root ID
        let mut found_mount: Option<&Arc<Mount>> = None;
        for mount in read_guard.values() {
            let config = mount.config.read().await;
            if let Some(ref sync_root) = config.sync_root_id {
                let sync_root_str = sync_root.to_os_string().to_string_lossy().to_string();
                if sync_root_str == syncroot_id {
                    drop(config);
                    found_mount = Some(mount);
                    break;
                }
            }
        }

        let mount = match found_mount {
            Some(m) => m,
            None => {
                tracing::debug!(target: "drive::manager", syncroot_id = %syncroot_id, "No drive found for sync root ID");
                return Ok(None);
            }
        };

        let config = mount.get_config().await;
        let drive_id = &config.id;

        let capacity = Self::get_capacity_summary(mount, drive_id, &config.remote_path);

        // Build profile URL: siteURL/profile/<user_id>?user_hint=<user_id>
        let profile_url = format!(
            "{}/profile/{}?user_hint={}",
            config.instance_url.trim_end_matches('/'),
            config.user_id,
            config.user_id
        );

        // Build settings URL: siteURL/settings?user_hint=<user_id>
        let settings_url = format!(
            "{}/settings?user_hint={}",
            config.instance_url.trim_end_matches('/'),
            config.user_id
        );

        let storage_url = format!(
            "{}/settings?tab=storage&user_hint={}",
            config.instance_url.trim_end_matches('/'),
            config.user_id
        );

        // Determine sync status based on active tasks
        let active_task_count = self.get_active_task_count(drive_id);

        let sync_status = if active_task_count > 0 {
            SyncStatus::Syncing
        } else {
            SyncStatus::InSync
        };

        Ok(Some(DriveStatusUI {
            name: config.name.clone(),
            raw_icon_path: config.raw_icon_path.clone(),
            capacity,
            profile_url,
            settings_url,
            storage_url,
            sync_status,
            active_task_count,
        }))
    }

    /// Get all drives with their status information for the settings UI.
    pub async fn get_drives_info(&self) -> Result<Vec<DriveInfo>> {
        let read_guard = self.drives.read().await;
        let mut drives_info = Vec::with_capacity(read_guard.len());

        for mount in read_guard.values() {
            let config = mount.get_config().await;
            let drive_id = &config.id;

            let capacity = Self::get_capacity_summary(mount, drive_id, &config.remote_path);

            let drive_state = mount.get_status_flags().await;

            // Determine drive status
            let status = if drive_state.is_credential_expired() {
                DriveInfoStatus::CredentialExpired
            } else if !drive_state.is_event_push_subscribed() {
                DriveInfoStatus::EventPushLost
            } else if drive_state.is_shell_integration_degraded() {
                DriveInfoStatus::ShellIntegrationDegraded
            } else {
                DriveInfoStatus::Active
            };

            drives_info.push(DriveInfo {
                id: config.id.clone(),
                name: config.name.clone(),
                instance_url: config.instance_url.clone(),
                sync_path: config.sync_path.to_string_lossy().to_string(),
                icon_path: config.icon_path.clone(),
                remote_path: config.remote_path.clone(),
                raw_icon_path: config.raw_icon_path.clone(),
                enabled: config.enabled,
                user_id: config.user_id.clone(),
                sync_mode: match config.sync_mode {
                    DriveSyncMode::OnDemand => "on_demand".to_string(),
                    DriveSyncMode::Full => "full".to_string(),
                },
                status,
                error: None,
                capacity,
                alternate_urls: config.alternate_urls.clone(),
                routing_mode: config.routing_mode,
                accent_color: config.accent_color.clone(),
                active_endpoint: config
                    .active_endpoint
                    .clone()
                    .or_else(|| Some(config.instance_url.clone())),
                route_kind: if config.route_kind.is_empty() {
                    if is_local_endpoint(&config.instance_url) {
                        "lan".to_string()
                    } else {
                        "public".to_string()
                    }
                } else {
                    config.route_kind.clone()
                },
                active_rtt_ms: config.active_rtt_ms,
            });
        }
        drop(read_guard);

        let failed_drives: Vec<FailedDrive> =
            self.failed_drives.read().await.values().cloned().collect();
        for failed in failed_drives {
            let config = failed.config;
            drives_info.push(DriveInfo {
                id: config.id.clone(),
                name: config.name.clone(),
                instance_url: config.instance_url.clone(),
                sync_path: config.sync_path.to_string_lossy().to_string(),
                icon_path: config.icon_path.clone(),
                remote_path: config.remote_path.clone(),
                raw_icon_path: config.raw_icon_path.clone(),
                enabled: config.enabled,
                user_id: config.user_id.clone(),
                sync_mode: match config.sync_mode {
                    DriveSyncMode::OnDemand => "on_demand".to_string(),
                    DriveSyncMode::Full => "full".to_string(),
                },
                status: DriveInfoStatus::Failed,
                error: Some(failed.error),
                capacity: None,
                alternate_urls: config.alternate_urls.clone(),
                routing_mode: config.routing_mode,
                accent_color: config.accent_color.clone(),
                active_endpoint: config
                    .active_endpoint
                    .clone()
                    .or_else(|| Some(config.instance_url.clone())),
                route_kind: if config.route_kind.is_empty() {
                    if is_local_endpoint(&config.instance_url) {
                        "lan".to_string()
                    } else {
                        "public".to_string()
                    }
                } else {
                    config.route_kind.clone()
                },
                active_rtt_ms: config.active_rtt_ms,
            });
        }

        Ok(drives_info)
    }

    /// Get a command sender for external code to send commands to the manager
    pub fn get_command_sender(&self) -> mpsc::UnboundedSender<ManagerCommand> {
        self.command_tx.clone()
    }

    pub async fn shutdown(&self) {
        tracing::info!(target: "drive::manager", "Shutting down DriveManager");

        // Close the command channel to signal the processor task to stop
        drop(self.command_tx.clone());

        // Wait for the processor task to finish
        if let Some(handle) = self.processor_handle.lock().await.take() {
            tracing::debug!(target: "drive::manager", "Waiting for command processor to finish");
            handle.abort();
        }

        let write_guard = self.drives.write().await;
        for (_, mount) in write_guard.iter() {
            mount.shutdown().await;
        }
        tracing::info!(target: "drive", "All drives shutdown");
    }
}

impl DriveManager {
    /// Get capacity summary from a mount's drive props.
    /// Only returns capacity if the remote_path filesystem is "my".
    fn get_capacity_summary(
        mount: &Mount,
        drive_id: &str,
        remote_path: &str,
    ) -> Option<CapacitySummary> {
        // Only show capacity for "my" filesystem
        use cloudreve_api::models::uri::CrUri;
        let is_my_fs = CrUri::new(remote_path)
            .map(|uri| uri.fs() == "my")
            .unwrap_or(false);

        if !is_my_fs {
            return None;
        }

        match mount.get_drive_props() {
            Ok(Some(props)) => props.capacity.map(|cap| {
                let percentage = if cap.total > 0 {
                    (cap.used as f64 / cap.total as f64) * 100.0
                } else {
                    0.0
                };
                CapacitySummary {
                    total: cap.total,
                    used: cap.used,
                    label: format!(
                        "{} / {} ({:.1}%)",
                        format_bytes(cap.used),
                        format_bytes(cap.total),
                        percentage
                    ),
                }
            }),
            Ok(None) => None,
            Err(e) => {
                tracing::warn!(target: "drive::manager", drive_id = %drive_id, error = %e, "Failed to get drive props");
                None
            }
        }
    }

    /// Get the count of active tasks for a drive
    fn get_active_task_count(&self, drive_id: &str) -> usize {
        match self.inventory.query_recent_tasks(Some(drive_id)) {
            Ok(tasks) => tasks.active.len(),
            Err(e) => {
                tracing::warn!(target: "drive::manager", drive_id = %drive_id, error = %e, "Failed to query recent tasks");
                0
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::inventory::MetadataEntry;
    use tempfile::TempDir;
    use uuid::Uuid;

    fn test_manager(config_dir: PathBuf, inventory: Arc<InventoryDb>) -> DriveManager {
        let (command_tx, command_rx) = mpsc::unbounded_channel();
        DriveManager {
            drives: Arc::new(RwLock::new(HashMap::new())),
            failed_drives: Arc::new(RwLock::new(HashMap::new())),
            config_dir,
            inventory,
            command_tx,
            command_rx: Arc::new(Mutex::new(Some(command_rx))),
            processor_handle: Arc::new(Mutex::new(None)),
            event_broadcaster: Arc::new(EventBroadcaster::new(8)),
            persist_lock: Mutex::new(()),
        }
    }

    #[cfg(not(windows))]
    #[tokio::test]
    async fn load_retains_failed_drive_config_and_inventory() {
        let temp = TempDir::new().unwrap();
        let config_dir = temp.path().join("config");
        fs::create_dir_all(&config_dir).unwrap();
        let inventory =
            Arc::new(InventoryDb::with_path(temp.path().join("meta.db")).unwrap());
        let drive_id = Uuid::new_v4().to_string();

        // A regular file at sync_path makes Mount::start fail deterministically
        // without touching the network or FUSE.
        let obstacle = temp.path().join("not-a-directory");
        fs::write(&obstacle, b"x").unwrap();
        let icon = temp.path().join("icon.ico");
        fs::write(&icon, b"ico").unwrap();

        let config = DriveConfig {
            id: drive_id.clone(),
            name: "Broken".to_string(),
            instance_url: "https://example.com".to_string(),
            remote_path: "my:///".to_string(),
            credentials: Credentials::default(),
            sync_path: obstacle,
            icon_path: Some(icon.to_string_lossy().to_string()),
            raw_icon_path: None,
            enabled: true,
            user_id: "user".to_string(),
            sync_mode: DriveSyncMode::Full,
            sync_root_id: None,
            package_identity_registered: false,
            ignore_patterns: vec![],
            alternate_urls: vec![],
            routing_mode: RoutingMode::Auto,
            pinned_instance_id: None,
            accent_color: None,
            active_endpoint: None,
            route_kind: String::new(),
            active_rtt_ms: None,
            extra: HashMap::new(),
        };
        let state = DriveState {
            drives: vec![config],
        };
        fs::write(
            config_dir.join("drives.json"),
            serde_json::to_string_pretty(&state).unwrap(),
        )
        .unwrap();

        let drive_uuid: Uuid = drive_id.parse().unwrap();
        inventory
            .upsert(&MetadataEntry::new(drive_uuid, "/some/path", false))
            .unwrap();

        let manager = test_manager(config_dir.clone(), inventory.clone());
        manager.load().await.unwrap();

        let info = manager.get_drives_info().await.unwrap();
        assert_eq!(info.len(), 1);
        assert!(matches!(info[0].status, DriveInfoStatus::Failed));
        assert!(info[0].error.as_deref().is_some_and(|e| !e.is_empty()));
        assert!(!manager.is_empty().await);
        assert_eq!(manager.list_drives().await.len(), 1);

        let saved: DriveState = serde_json::from_str(
            &fs::read_to_string(config_dir.join("drives.json")).unwrap(),
        )
        .unwrap();
        assert_eq!(saved.drives.len(), 1);
        assert_eq!(saved.drives[0].id, drive_id);
        assert!(inventory.list_drive_ids().unwrap().contains(&drive_id));

        // A failed retry keeps the drive configured.
        assert!(manager.retry_drive(&drive_id).await.is_err());
        let info = manager.get_drives_info().await.unwrap();
        assert_eq!(info.len(), 1);
        assert!(matches!(info[0].status, DriveInfoStatus::Failed));
        assert_eq!(manager.list_drives().await.len(), 1);

        // Removing the failed drive clears its inventory and persisted config.
        assert!(manager.remove_drive(&drive_id).await.unwrap().is_some());
        assert!(manager.is_empty().await);
        assert!(inventory.list_drive_ids().unwrap().is_empty());
        manager.persist().await.unwrap();
        let saved: DriveState = serde_json::from_str(
            &fs::read_to_string(config_dir.join("drives.json")).unwrap(),
        )
        .unwrap();
        assert!(saved.drives.is_empty());
    }
}
