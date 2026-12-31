use crate::drive::mounts::DriveConfig;
use crate::inventory::{ConflictState, FileMetadata, TaskRecord};
use cloudreve_api::RoutingMode;
use crate::tasks::TaskProgress;
use serde::{Deserialize, Serialize};
use std::path::Path;
use std::time::UNIX_EPOCH;

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct DriveState {
    pub drives: Vec<DriveConfig>,
}

/// A configured drive whose mount failed to start. Kept in memory and in
/// `drives.json` so the failure can be surfaced and retried without losing
/// credentials or inventory.
#[derive(Debug, Clone)]
pub struct FailedDrive {
    pub config: DriveConfig,
    pub error: String,
}

/// Summary of the current status including drives and recent tasks
#[derive(Debug, Clone, Serialize)]
pub struct StatusSummary {
    /// All configured drives (unfiltered)
    pub drives: Vec<DriveConfig>,
    /// Active tasks (pending/running) with optional live progress info
    pub active_tasks: Vec<TaskWithProgress>,
    /// Recently finished tasks (completed/failed/cancelled)
    pub finished_tasks: Vec<TaskRecord>,
    /// Files that require manual conflict resolution before syncing can continue.
    pub pending_conflicts: Vec<PendingConflict>,
}

/// A task record with optional live progress information
#[derive(Debug, Clone, Serialize)]
pub struct TaskWithProgress {
    /// The task record from the database
    #[serde(flatten)]
    pub task: TaskRecord,
    /// Live progress information for running tasks (None if task is not currently running)
    pub live_progress: Option<TaskProgress>,
}

/// A pending local-vs-remote conflict shown in the desktop popup.
#[derive(Debug, Clone, Serialize)]
pub struct PendingConflict {
    /// Inventory row ID used by the conflict resolver.
    pub id: i64,
    /// Drive ID that owns this local path.
    pub drive_id: String,
    /// Local filesystem path of the conflicted file.
    pub local_path: String,
    /// Whether the conflicted entry is a folder.
    pub is_folder: bool,
    /// Conflict state recorded in the inventory.
    pub conflict_state: String,
    /// Last metadata update timestamp (remote updated_at, seconds).
    pub updated_at: i64,
    /// Remote file size in bytes.
    pub size: i64,
    /// Whether the local file exists on disk.
    pub local_exists: bool,
    /// Current local file size in bytes, when present.
    pub local_size: Option<u64>,
    /// Current local file mtime in unix milliseconds, when present.
    pub local_updated_at: Option<i64>,
    /// Conflict copy files created next to the conflicted path.
    pub conflict_copies: Vec<String>,
}

fn find_conflict_copies(path: &Path) -> Vec<String> {
    let Some(parent) = path.parent() else {
        return Vec::new();
    };
    let Some(stem) = path
        .file_stem()
        .and_then(|value| value.to_str())
        .filter(|value| !value.is_empty())
    else {
        return Vec::new();
    };
    let needle = format!("_{}", stem);
    let mut copies = Vec::new();
    if let Ok(entries) = std::fs::read_dir(parent) {
        for entry in entries.flatten() {
            let name = entry.file_name();
            let name = name.to_string_lossy();
            if name.starts_with("__conflict__") && name.contains(&needle) {
                copies.push(entry.path().to_string_lossy().to_string());
            }
        }
    }
    copies.sort();
    copies
}

impl From<FileMetadata> for PendingConflict {
    fn from(metadata: FileMetadata) -> Self {
        let path = std::path::PathBuf::from(&metadata.local_path);
        let local_info = std::fs::metadata(&path).ok();
        let local_exists = local_info.is_some();
        let local_size = local_info
            .as_ref()
            .filter(|info| info.is_file())
            .map(|info| info.len());
        let local_updated_at = local_info
            .as_ref()
            .and_then(|info| info.modified().ok())
            .and_then(|time| time.duration_since(UNIX_EPOCH).ok())
            .map(|duration| duration.as_millis() as i64);
        let conflict_copies = find_conflict_copies(&path);
        let conflict_state = metadata
            .conflict_state
            .unwrap_or(ConflictState::Pending)
            .as_str()
            .to_string();
        Self {
            id: metadata.id,
            drive_id: metadata.drive_id.to_string(),
            local_path: metadata.local_path,
            is_folder: metadata.is_folder,
            conflict_state,
            updated_at: metadata.updated_at,
            size: metadata.size,
            local_exists,
            local_size,
            local_updated_at,
            conflict_copies,
        }
    }
}

/// Capacity summary for UI display
#[derive(Debug, Clone, Serialize)]
pub struct CapacitySummary {
    /// Total capacity in bytes
    pub total: i64,
    /// Used capacity in bytes
    pub used: i64,
    /// Formatted label for display (e.g., "152.1 MB / 1.0 GB (14.9%)")
    pub label: String,
}

/// Sync status for UI display
#[derive(Debug, Clone, Serialize)]
pub enum SyncStatus {
    /// All files are in sync
    InSync,
    /// Currently syncing files
    Syncing,
    /// Sync is paused
    Paused,
    /// There was an error during sync
    Error,
}

/// Drive status information for the Windows Shell UI
#[derive(Debug, Clone, Serialize)]
pub struct DriveStatusUI {
    /// Drive display name
    pub name: String,
    /// Path to the raw (non-ICO) icon image
    pub raw_icon_path: Option<String>,
    /// Capacity summary (None if not available)
    pub capacity: Option<CapacitySummary>,
    /// URL to user profile page
    pub profile_url: String,
    /// URL to settings page
    pub settings_url: String,
    pub storage_url: String,
    /// Current sync status
    pub sync_status: SyncStatus,
    /// Number of active (pending/running) tasks
    pub active_task_count: usize,
}

/// Drive information for the settings UI
#[derive(Debug, Clone, Serialize)]
pub struct DriveInfo {
    /// Drive ID
    pub id: String,
    /// Drive display name
    pub name: String,
    /// Instance URL
    pub instance_url: String,
    pub remote_path: String,
    /// Local sync path
    pub sync_path: String,
    /// Path to the ICO icon
    pub icon_path: Option<String>,
    /// Path to the raw (non-ICO) icon image
    pub raw_icon_path: Option<String>,
    /// Whether the drive is enabled
    pub enabled: bool,
    /// User ID
    pub user_id: String,
    /// Sync mode ("full" or "on_demand")
    pub sync_mode: String,
    /// Current drive status
    pub status: DriveInfoStatus,
    /// Startup failure detail for a drive that failed to mount
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
    /// Capacity summary (None if not available)
    pub capacity: Option<CapacitySummary>,
    /// Additional endpoints configured for this drive
    pub alternate_urls: Vec<String>,
    /// Endpoint routing mode
    pub routing_mode: RoutingMode,
    /// Optional per-drive accent color
    pub accent_color: Option<String>,
    /// Currently active endpoint URL
    pub active_endpoint: Option<String>,
    /// Active route kind: "lan" or "public"
    pub route_kind: String,
    /// RTT of the active endpoint in milliseconds
    pub active_rtt_ms: Option<u64>,
}

/// Drive status for the settings UI
#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum DriveInfoStatus {
    /// Drive is active and synced
    Active,
    // Event push subscription is lost
    EventPushLost,
    /// File-manager integration pin (nav pane / sidebar) failed to apply
    ShellIntegrationDegraded,
    /// Credentials have expired
    CredentialExpired,
    /// Drive failed to start and is kept configured for retry
    Failed,
}

/// Format bytes into a human-readable string (e.g., "1.5 GB")
pub fn format_bytes(bytes: i64) -> String {
    const KB: f64 = 1024.0;
    const MB: f64 = KB * 1024.0;
    const GB: f64 = MB * 1024.0;
    const TB: f64 = GB * 1024.0;

    let bytes_f = bytes as f64;

    if bytes_f >= TB {
        format!("{:.1} TB", bytes_f / TB)
    } else if bytes_f >= GB {
        format!("{:.1} GB", bytes_f / GB)
    } else if bytes_f >= MB {
        format!("{:.1} MB", bytes_f / MB)
    } else if bytes_f >= KB {
        format!("{:.1} KB", bytes_f / KB)
    } else {
        format!("{} B", bytes)
    }
}
