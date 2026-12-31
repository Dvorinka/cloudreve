use anyhow::Context;
use cloudreve_sync::{
    shellext::shell_service::ServiceHandle, ConfigManager, DriveManager, EventBroadcaster,
    LogConfig, LogGuard,
};
use std::sync::{Arc, Mutex};
use tauri::{
    async_runtime::spawn,
    menu::{Menu, MenuItem},
    tray::{MouseButton, MouseButtonState, TrayIcon, TrayIconBuilder, TrayIconEvent},
    AppHandle, Emitter, Listener, Manager, RunEvent,
};
#[cfg(not(target_os = "macos"))]
use tauri_plugin_deep_link::DeepLinkExt;
use tokio::sync::OnceCell;

use crate::commands::{show_add_drive_window_impl, show_main_window, show_settings_window_impl};
mod commands;
mod event_handler;
mod identity;

#[macro_use]
extern crate rust_i18n;

i18n!("../locales", fallback = "en-US");

/// Normalize a raw locale string to one supported by the app.
///
/// macOS may report locales like "zh-Hans-CN" which don't directly match our
/// translation files ("zh-CN"). This strips script tags and falls back to the
/// language code before giving up and returning "en-US".
fn normalize_locale(locale: &str) -> String {
    let locale = locale.trim();
    if locale.is_empty() {
        return "en-US".to_string();
    }

    let available = available_locales!();
    let lower = locale.to_lowercase();

    // Exact match (case-insensitive)
    for l in &available {
        if l.to_lowercase() == lower {
            return l.to_string();
        }
    }

    // Try to strip script subtag: zh-Hans-CN -> zh-CN
    let parts: Vec<&str> = locale.split('-').collect();
    if parts.len() >= 3 {
        let without_script = format!("{}-{}", parts[0], parts.last().unwrap());
        let lower_without = without_script.to_lowercase();
        for l in &available {
            if l.to_lowercase() == lower_without {
                return l.to_string();
            }
        }
    }

    // Try language code only: en-US -> en
    if !parts.is_empty() {
        let lang = parts[0].to_lowercase();
        for l in &available {
            if l.to_lowercase() == lang {
                return l.to_string();
            }
        }
    }

    "en-US".to_string()
}

/// Initialize i18n based on config setting or system locale
fn init_i18n() {
    use rust_i18n::set_locale;
    use sys_locale::get_locale;

    // Try to get language from config, fallback to system locale
    let locale = ConfigManager::try_get()
        .and_then(|cm| cm.language())
        .unwrap_or_else(|| get_locale().unwrap_or_else(|| String::from("en-US")));
    set_locale(normalize_locale(&locale).as_str());
}

/// Get the current effective locale (from config or system)
pub fn get_effective_locale() -> String {
    use sys_locale::get_locale;

    let locale = ConfigManager::try_get()
        .and_then(|cm| cm.language())
        .unwrap_or_else(|| get_locale().unwrap_or_else(|| String::from("en-US")));
    normalize_locale(&locale)
}

/// Application state containing the drive manager and event broadcaster
pub struct AppState {
    pub drive_manager: Arc<DriveManager>,
    pub event_broadcaster: Arc<EventBroadcaster>,
    // Keep the log guard alive for the entire application lifetime
    #[allow(dead_code)]
    log_guard: LogGuard,
    // Keep the shell service handle alive for the entire application lifetime
    #[allow(dead_code)]
    shell_service: Mutex<ServiceHandle>,
}

/// Global cell to store the app state once initialization is complete
static APP_STATE: OnceCell<AppState> = OnceCell::const_new();
static APP_STATE_INIT_ERROR: std::sync::OnceLock<String> = std::sync::OnceLock::new();
static APP_STATE_READY: tokio::sync::Notify = tokio::sync::Notify::const_new();

/// Initialize the sync service (DriveManager, shell services, etc.)
async fn init_sync_service(app: AppHandle) -> anyhow::Result<()> {
    // Give unpackaged installs (setup.exe/MSI) MSIX package identity so the
    // Explorer context menu and other shell extensions can activate. No-op
    // when already packaged; takes effect from the next process launch.
    // Blocking I/O + a powershell child process, so run it off the runtime.
    let _ = tokio::task::spawn_blocking(identity::ensure_package_identity).await;

    // Initialize app root (Windows Package detection)
    cloudreve_sync::init_app_root();

    // Initialize logging system with config from ConfigManager
    let log_guard = cloudreve_sync::logging::init_logging(LogConfig::from_config_manager())
        .context("Failed to initialize logging system")?;

    tracing::info!(target: "main", "Starting Cloudreve Sync Service (Tauri)...");

    // Initialize EventBroadcaster
    let event_broadcaster = Arc::new(EventBroadcaster::new(100));
    tracing::info!(target: "main", "Event broadcasting system initialized");

    // Spawn event bridge to forward events to tarui
    spawn_event_bridge(app.clone(), &event_broadcaster);

    // Initialize DriveManager
    tracing::info!(target: "main", "Initializing DriveManager...");
    let drive_manager = Arc::new(
        DriveManager::new(event_broadcaster.clone()).context("Failed to create DriveManager")?,
    );

    // Spawn command processor for DriveManager
    drive_manager.spawn_command_processor().await;
    tracing::info!(target: "main", "DriveManager command processor started");

    // Load drive configurations from disk
    drive_manager
        .load()
        .await
        .context("Failed to load drive configurations")?;

    // Initialize and start the shell services (context menu handler) in a separate thread
    let mut shell_service =
        cloudreve_sync::shellext::shell_service::init_and_start_service_task(drive_manager.clone());

    // Wait for shell services to initialize
    if let Err(e) = shell_service.wait_for_init() {
        tracing::error!(target: "main", "Warning: Failed to initialize shell services: {:?}", e);
        tracing::info!(target: "main", "Continuing without context menu handler...");
    } else {
        tracing::info!(target: "main", "Shell services initialized successfully!");
    }

    // Broadcast initial connection status
    event_broadcaster.connection_status_changed(true);
    // Capture the no-drive state now, but do not emit it until APP_STATE is
    // installed below. The UI event handler opens the add-drive window and that
    // command reads AppStateHandle; emitting before `app.manage(AppStateHandle)`
    // can make the first startup report "no drive" even when later commands
    // cannot access the initialized manager.
    let has_no_drives = drive_manager.is_empty().await;

    // Store the state in the global cell
    let state = AppState {
        drive_manager,
        event_broadcaster: event_broadcaster.clone(),
        log_guard,
        shell_service: Mutex::new(shell_service),
    };

    APP_STATE
        .set(state)
        .map_err(|_| anyhow::anyhow!("App state already initialized"))?;
    APP_STATE_READY.notify_waiters();

    // Dispatch share deep links that arrived while the sync service was still
    // initializing, then handle a `cloudreve://` URL passed on our own argv —
    // the cold-start case where the app was launched by the file manager.
    drain_pending_share_links();
    drain_pending_preview_links(&app);
    for arg in std::env::args().skip(1) {
        if arg.starts_with("cloudreve://") {
            handle_deeplink_url(&app, &arg);
        }
    }

    if has_no_drives {
        event_broadcaster.no_drive();
    }

    // Check GitHub releases for a newer desktop build in the background. The
    // prompt is shown once per version; dismissing it snoozes until the next
    // release. Failures (offline, no updater artifact for this platform) are
    // silent — the About page still offers a manual check.
    {
        let app = app.clone();
        tauri::async_runtime::spawn(async move {
            use tauri_plugin_updater::UpdaterExt;

            tokio::time::sleep(std::time::Duration::from_secs(8)).await;
            let Ok(updater) = app.updater() else { return };
            let Ok(Some(update)) = updater.check().await else { return };

            let config = ConfigManager::get().get_config();
            if config.prompted_update_version.as_deref() == Some(update.version.as_str()) {
                return;
            }
            let _ = ConfigManager::get()
                .update(|c| c.prompted_update_version = Some(update.version.clone()));
            commands::show_update_window_impl(&app, true);
        });
    }

    tracing::info!(target: "main", "Tauri application setup complete");

    Ok(())
}

/// Marker struct for Tauri state that provides access to APP_STATE
pub struct AppStateHandle;

/// Update macOS Dock visibility based on whether any webview window is visible.
#[cfg(target_os = "macos")]
pub fn update_dock_visibility(app: &AppHandle) {
    let has_visible = app
        .webview_windows()
        .values()
        .any(|w| w.is_visible().unwrap_or(false));

    if let Err(err) = app.set_dock_visibility(has_visible) {
        tracing::warn!(
            target: "main",
            error = %err,
            visible = has_visible,
            "Failed to update Dock visibility"
        );
    }
}

/// Schedule multiple delayed checks of the Dock visibility.
///
/// `webview_windows()`/`is_visible()` can lag behind the actual window state on
/// macOS, especially after a window is hidden or closed by clicking outside the
/// frame. Calling `update_dock_visibility` immediately and then several more
/// times gives AppKit enough time to reflect the new visibility state so the
/// Dock icon reliably hides when no window is visible.
#[cfg(target_os = "macos")]
pub fn schedule_update_dock_visibility(app: &AppHandle) {
    let app = app.clone();
    tauri::async_runtime::spawn(async move {
        for delay_ms in [0, 50, 150, 350, 750] {
            if delay_ms > 0 {
                tokio::time::sleep(std::time::Duration::from_millis(delay_ms)).await;
            }
            update_dock_visibility(&app);
        }
    });
}

async fn wait_for_state<'a, T>(
    cell: &'a OnceCell<T>,
    err_cell: &'a std::sync::OnceLock<String>,
    notify: &'a tokio::sync::Notify,
    timeout: std::time::Duration,
) -> Result<&'a T, String> {
    if let Some(state) = cell.get() {
        return Ok(state);
    }
    if let Some(err) = err_cell.get() {
        return Err(format!("Sync service failed to initialize: {}", err));
    }

    let deadline = tokio::time::Instant::now() + timeout;
    loop {
        // Register the waiter before re-checking to avoid missing a notify_waiters().
        let notified = notify.notified();
        if let Some(state) = cell.get() {
            return Ok(state);
        }
        if let Some(err) = err_cell.get() {
            return Err(format!("Sync service failed to initialize: {}", err));
        }

        if tokio::time::timeout_at(deadline, notified).await.is_err() {
            if let Some(state) = cell.get() {
                return Ok(state);
            }
            if let Some(err) = err_cell.get() {
                return Err(format!("Sync service failed to initialize: {}", err));
            }
            return Err("Sync service is still initializing; please retry".to_string());
        }
    }
}

impl AppStateHandle {
    pub fn get(&self) -> Option<&'static AppState> {
        APP_STATE.get()
    }

    pub async fn require(&self) -> Result<&'static AppState, String> {
        wait_for_state(
            &APP_STATE,
            &APP_STATE_INIT_ERROR,
            &APP_STATE_READY,
            std::time::Duration::from_secs(30),
        )
        .await
    }
}

/// Share deep links that arrived before `APP_STATE` was ready. Drained once
/// after init completes — the link is a user action and must not be dropped.
static PENDING_SHARE_LINKS: Mutex<Vec<std::path::PathBuf>> = Mutex::new(Vec::new());

/// Preview deep links that arrived before `APP_STATE` was ready — the path
/// check needs the drive list, so they are drained once init completes.
static PENDING_PREVIEW_LINKS: Mutex<Vec<std::path::PathBuf>> = Mutex::new(Vec::new());

fn drain_pending_preview_links(app: &AppHandle) {
    let pending: Vec<std::path::PathBuf> = PENDING_PREVIEW_LINKS
        .lock()
        .map(|mut q| std::mem::take(&mut *q))
        .unwrap_or_default();
    for path in pending {
        let app = app.clone();
        tauri::async_runtime::spawn(async move {
            commands::show_preview_window_impl(&app, &path).await;
        });
    }
}

fn dispatch_share_link(path: std::path::PathBuf) {
    match APP_STATE.get() {
        Some(state) => {
            if let Err(e) = state
                .drive_manager
                .get_command_sender()
                .send(cloudreve_sync::drive::commands::ManagerCommand::ShareLink { path })
            {
                tracing::error!(target: "main", error = %e, "Failed to dispatch share deep link");
            }
        }
        None => {
            tracing::info!(target: "main", path = %path.display(), "Share deep link queued until sync service init");
            PENDING_SHARE_LINKS
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .push(path);
        }
    }
}

fn drain_pending_share_links() {
    let pending: Vec<std::path::PathBuf> = PENDING_SHARE_LINKS
        .lock()
        .map(|mut q| std::mem::take(&mut *q))
        .unwrap_or_default();
    for path in pending {
        dispatch_share_link(path);
    }
}

/// Route an incoming `cloudreve://` deep link. `cloudreve://share/<url-encoded
/// local path>` opens the share dialog via the same pipeline as the Explorer
/// context menu — this is the Linux/macOS file-manager entry point (Nautilus
/// scripts, Dolphin service menus, `xdg-open`). Everything else keeps the
/// existing behavior: forward to the frontend and show the add-drive window.
fn handle_deeplink_url(app: &AppHandle, url: &str) {
    if let Some(encoded_path) = url.strip_prefix("cloudreve://share/") {
        let Ok(decoded) = urlencoding::decode(encoded_path) else {
            tracing::warn!(target: "main", url = %url, "Malformed share deep link");
            return;
        };
        dispatch_share_link(std::path::PathBuf::from(decoded.as_ref()));
        return;
    }

    // Preview needs the drive list for its path check, so links arriving
    // before init completes are queued and drained once APP_STATE is set.
    if let Some(encoded_path) = url.strip_prefix("cloudreve://preview/") {
        match urlencoding::decode(encoded_path) {
            Ok(decoded) => {
                let path = std::path::PathBuf::from(decoded.as_ref());
                if APP_STATE.get().is_some() {
                    let app = app.clone();
                    tauri::async_runtime::spawn(async move {
                        commands::show_preview_window_impl(&app, &path).await;
                    });
                } else {
                    PENDING_PREVIEW_LINKS
                        .lock()
                        .unwrap_or_else(|e| e.into_inner())
                        .push(path);
                }
            }
            Err(_) => tracing::warn!(target: "main", url = %url, "Malformed preview deep link"),
        }
        return;
    }

    let _ = app.emit("deeplink", url.to_string());
    show_add_drive_window_impl(app);
}

/// Spawn a task that bridges EventBroadcaster to Tauri events
fn spawn_event_bridge(app_handle: AppHandle, event_broadcaster: &EventBroadcaster) {
    let mut receiver = event_broadcaster.subscribe();

    spawn(async move {
        tracing::info!(target: "events", "Event bridge started");

        loop {
            match receiver.recv().await {
                Ok(event) => {
                    event_handler::handle_event(&app_handle, &event);
                    event_handler::emit_event(&app_handle, &event);
                }
                Err(tokio::sync::broadcast::error::RecvError::Lagged(n)) => {
                    tracing::warn!(target: "events", skipped = n, "Event receiver lagged, some events were skipped");
                }
                Err(tokio::sync::broadcast::error::RecvError::Closed) => {
                    tracing::info!(target: "events", "Event broadcaster closed, stopping bridge");
                    break;
                }
            }
        }
    });
}

static SHUTDOWN_STARTED: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

/// Perform graceful shutdown
async fn shutdown() {
    if SHUTDOWN_STARTED.swap(true, std::sync::atomic::Ordering::SeqCst) {
        return;
    }
    tracing::info!(target: "main", "Initiating shutdown...");

    if let Some(state) = APP_STATE.get() {
        // Broadcast disconnection event
        state.event_broadcaster.connection_status_changed(false);

        // Shutdown drive manager
        tracing::info!(target: "main", "Shutting down drive manager...");
        state.drive_manager.shutdown().await;

        // Persist drive state
        tracing::info!(target: "main", "Persisting drive configurations...");
        if let Err(e) = state.drive_manager.persist().await {
            tracing::error!(target: "main", error = %e, "Failed to persist drive configurations");
        } else {
            tracing::info!(target: "main", "Drive configurations saved successfully");
        }
    }

    tracing::info!(target: "main", "Shutdown complete");
}

/// Resolve a tray menu label, falling back to the English text when rust_i18n
/// returns the raw key. This guards against missing translations or an
/// unloaded locale, which has been observed to show raw i18n keys on macOS.
macro_rules! tray_label {
    ($key:literal, $default:literal) => {{
        let translated = t!($key).to_string();
        if translated == $key || translated.is_empty() {
            $default.to_string()
        } else {
            translated
        }
    }};
}

/// Return the tray menu item IDs and their localized titles.
fn tray_menu_entries() -> [(&'static str, String); 4] {
    [
        ("show", tray_label!("show", "Show")),
        ("add_drive", tray_label!("addNewDrive", "Add new drive")),
        ("settings", tray_label!("settings", "Settings")),
        ("quit", tray_label!("quit", "Quit")),
    ]
}

/// Build the localized tray context menu with the current locale.
fn build_tray_menu<R: tauri::Runtime>(manager: &impl Manager<R>) -> anyhow::Result<Menu<R>> {
    let entries = tray_menu_entries();
    let menu_items: Vec<MenuItem<R>> = entries
        .iter()
        .map(|(id, title)| MenuItem::with_id(manager, *id, title.clone(), true, None::<&str>))
        .collect::<Result<_, _>>()?;
    let item_refs: Vec<&dyn tauri::menu::IsMenuItem<R>> = menu_items
        .iter()
        .map(|item| item as &dyn tauri::menu::IsMenuItem<R>)
        .collect();
    let menu = Menu::with_items(manager, &item_refs)?;
    Ok(menu)
}

/// Rebuild the tray context menu using the current locale.
pub fn rebuild_tray_menu<R: tauri::Runtime>(app: &AppHandle<R>) -> anyhow::Result<()> {
    // Tray can be absent on Linux sessions without a status-icon host.
    let Some(tray) = app.try_state::<TrayIcon<R>>() else {
        return Ok(());
    };
    let menu = build_tray_menu(app)?;
    tray.set_menu(Some(menu))?;
    Ok(())
}

/// Setup the system tray icon
fn setup_tray(app: &tauri::App) -> anyhow::Result<()> {
    let menu = build_tray_menu(app)?;

    // Build tray icon. On Linux this needs a status-icon host (AppIndicator /
    // StatusNotifierItem watcher); sessions without one must still run, just
    // trayless — the single-instance relaunch path then surfaces the popup.
    let tray = match TrayIconBuilder::new()
        .icon(app.default_window_icon().unwrap().clone())
        .menu(&menu)
        .show_menu_on_left_click(false)
        .on_menu_event(|app, event| match event.id.as_ref() {
            "show" => {
                show_main_window(app);
            }
            "add_drive" => {
                show_add_drive_window_impl(app);
            }
            "settings" => {
                show_settings_window_impl(app);
            }
            "quit" => {
                app.exit(0);
            }
            _ => {}
        })
        .on_tray_icon_event(|tray, event| {
            tauri_plugin_positioner::on_tray_event(tray.app_handle(), &event);
            if let TrayIconEvent::Click {
                button: MouseButton::Left,
                button_state: MouseButtonState::Up,
                ..
            } = event
            {
                let app = tray.app_handle();
                show_main_window(app);
            }
        })
        .build(app)
    {
        Ok(tray) => tray,
        Err(err) => {
            #[cfg(target_os = "linux")]
            {
                tracing::warn!(
                    target: "main",
                    error = %err,
                    "No system tray available; continuing without tray icon"
                );
                return Ok(());
            }
            #[cfg(not(target_os = "linux"))]
            return Err(err.into());
        }
    };

    // Honour the hide-tray-icon setting (TrayIconBuilder has no visibility
    // option, so it is applied right after construction).
    if ConfigManager::get().hide_tray_icon() {
        let _ = tray.set_visible(false);
    }

    // Keep the tray icon in Tauri's managed state so we can update its menu
    // when the language changes.
    app.manage(tray);

    Ok(())
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    // Headless identity installation runs before any GUI/plugin setup and
    // exits immediately (NSIS hook, self-elevated cert import, manual runs).
    #[cfg(windows)]
    if let Some(code) = identity::run_identity_cli() {
        std::process::exit(code);
    }

    // When the identity package is installed but this launch is unpackaged
    // (the embedded <msix> binding can lag right after registration), relaunch
    // through package activation - it binds identity immediately. Before
    // single-instance so the instance lock isn't held across the handoff.
    #[cfg(windows)]
    if let Some(code) = identity::relaunch_packaged_if_needed() {
        std::process::exit(code);
    }

    // Initialize config manager first so i18n can read language setting
    if let Err(e) = ConfigManager::init() {
        eprintln!("Failed to initialize config manager: {}", e);
    }

    // Initialize i18n (uses config language setting or falls back to system locale)
    init_i18n();

    #[allow(unused_mut)]
    let mut builder = tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, argv, _cwd| {
            tracing::info!("a new app instance was opened with {argv:?} and the deep link event was already triggered");
            // `%U` in the desktop entry can pass several cloudreve:// URIs
            // (e.g. a multi-file share selection); route each one. A plain
            // relaunch (desktop icon, `cloudreve` with no URI) should surface
            // the status popup even when the tray icon is hidden or
            // unsupported by the session.
            let mut routed = false;
            for arg in argv.iter().skip(1) {
                if arg.starts_with("cloudreve://") {
                    handle_deeplink_url(app, arg);
                    routed = true;
                }
            }
            if !routed {
                show_main_window(app);
            }
            // when defining deep link schemes at runtime, you must also check `argv` here
        }))
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_http::init());

    #[cfg(windows)]
    {
        builder = builder.plugin(tauri_plugin_frame::init());
    }

    builder
        .plugin(tauri_plugin_deep_link::init())
        .plugin(tauri_plugin_updater::Builder::new().build())
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_os::init())
        .plugin(tauri_plugin_prevent_default::debug())
        .setup(|app| {
            #[cfg(desktop)]
            let _ = app.handle().plugin(tauri_plugin_positioner::init());

            // Setup system tray
            setup_tray(app)?;

            #[cfg(not(target_os = "macos"))]
            app.deep_link().register("cloudreve")?;

            // Listen for deep-link events (macOS and Linux)
            let app_handle = app.handle().clone();
            app.listen("deep-link://new-url", move |event: tauri::Event| {
                if let Ok(urls) = serde_json::from_str::<Vec<String>>(event.payload()) {
                    if let Some(url) = urls.first() {
                        tracing::info!(target: "main", "Received deep-link URL: {}", url);
                        handle_deeplink_url(&app_handle, url);
                    }
                }
            });

            // Manage the handle synchronously before any UI command runs so Tauri
            // never rejects invocations with "state not managed" during startup.
            app.manage(AppStateHandle);

            // Linux/macOS terminate the process on SIGTERM unless handled.
            // Shut down drives first so FUSE sessions unmount cleanly instead
            // of leaving stale mounts behind for the next start.
            #[cfg(unix)]
            {
                let signal_handle = app.handle().clone();
                tauri::async_runtime::spawn(async move {
                    use tokio::signal::unix::{SignalKind, signal};
                    let mut sigterm = match signal(SignalKind::terminate()) {
                        Ok(signal) => signal,
                        Err(e) => {
                            tracing::warn!(target: "main", error = %e, "Failed to install SIGTERM handler");
                            return;
                        }
                    };
                    if sigterm.recv().await.is_some() {
                        tracing::info!(target: "main", "Received SIGTERM, shutting down");
                        shutdown().await;
                        signal_handle.exit(0);
                    }
                });
            }

            // Spawn async setup task - this runs in the background
            // while the app continues to start
            let app_handle = app.handle().clone();
            spawn(async move {
                if let Err(e) = init_sync_service(app_handle).await {
                    tracing::error!(target: "main", error = %e, "Failed to initialize sync service");
                    let _ = APP_STATE_INIT_ERROR.set(e.to_string());
                    APP_STATE_READY.notify_waiters();
                }
            });

            // close default main window
            if let Some(window) = app.get_webview_window("main") {
                let _ = window.destroy();
            }

            // Keep the Dock icon hidden on macOS while no window is visible.
            #[cfg(target_os = "macos")]
            update_dock_visibility(app.handle());

            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            commands::is_dir_empty,
            commands::list_drives,
            commands::add_drive,
            commands::remove_drive,
            commands::reconnect_drive,
            commands::get_ignore_patterns,
            commands::set_ignore_patterns,
            commands::update_drive_endpoints,
            commands::test_drive_endpoints,
            commands::set_drive_accent,
            commands::get_status_summary,
            commands::resolve_conflict,
            commands::resolve_all_conflicts,
            commands::retry_task,
            commands::retry_failed_tasks,
            commands::get_drives_info,
            commands::get_platform_integration_status,
            commands::get_file_icon,
            commands::show_file_in_explorer,
            commands::create_share,
            commands::get_share,
            commands::update_share,
            commands::delete_share,
            commands::list_acl,
            commands::search_acl_subjects,
            commands::upsert_acl,
            commands::delete_acl,
            commands::list_file_activity,
            commands::list_trash_files,
            commands::restore_files,
            commands::delete_files_permanently,
            commands::empty_trash,
            commands::sync_now,
            commands::show_trash_window,
            commands::cancel_transfer,
            commands::show_transfers_window,
            commands::read_text_file,
            commands::check_update,
            commands::install_update,
            commands::restart_app,
            commands::show_update_window,
            commands::show_add_drive_window,
            commands::show_reauthorize_window,
            commands::show_settings_window,
            commands::get_auto_start_enabled,
            commands::set_auto_start,
            commands::set_notify_credential_expired,
            commands::set_notify_file_conflict,
            commands::set_fast_popup_launch,
            commands::get_general_settings,
            commands::set_log_to_file,
            commands::set_log_level,
            commands::set_log_max_files,
            commands::set_sync_delay_seconds,
            commands::set_hide_tray_icon,
            commands::set_language,
            commands::open_log_folder,
        ])
        .build(tauri::generate_context!())
        .expect("error while building tauri application")
        .run(|_app_handle, event| {
            match event {
                RunEvent::ExitRequested { api,code,.. } => {
                     if code.is_none() {
                        api.prevent_exit();
                    } else {
                        tracing::info!("exit code: {:?}", code);
                    }
                    tracing::info!(target: "main", "Exit requested");
                }
                RunEvent::Exit => {
                    // Perform shutdown when the app is actually exiting
                    tauri::async_runtime::block_on(shutdown());
                }
                #[cfg(target_os = "macos")]
                RunEvent::WindowEvent {
                    event:
                        tauri::WindowEvent::CloseRequested { .. }
                        | tauri::WindowEvent::Destroyed
                        | tauri::WindowEvent::Focused(false),
                    ..
                } => {
                    // Re-evaluate Dock visibility several times after a window loses
                    // focus or is closed/destroyed. `webview_windows()`/`is_visible()`
                    // can lag, so retrying makes sure the Dock icon hides when no
                    // window remains.
                    crate::schedule_update_dock_visibility(_app_handle);
                }
                _ => {}
            }
        });
}

#[cfg(test)]
mod tests {
    use super::*;
    use serial_test::serial;

    #[test]
    #[serial(i18n_locale)]
    fn tray_menu_entries_are_localized() {
        rust_i18n::set_locale("en-US");
        let entries = tray_menu_entries();

        let expected = [
            ("show", "Show"),
            ("add_drive", "Add new drive"),
            ("settings", "Settings"),
            ("quit", "Quit"),
        ];

        assert_eq!(entries.len(), expected.len());
        for ((id, title), (expected_id, expected_title)) in entries.iter().zip(expected.iter()) {
            assert_eq!(*id, *expected_id);
            assert_eq!(title, *expected_title);
        }
    }

    #[test]
    fn normalize_locale_handles_script_subtag() {
        assert_eq!(normalize_locale("zh-Hans-CN"), "zh-CN");
        assert_eq!(normalize_locale("zh-Hant-TW"), "zh-TW");
    }

    #[test]
    fn normalize_locale_is_case_insensitive() {
        assert_eq!(normalize_locale("EN-us"), "en-US");
        assert_eq!(normalize_locale("ZH-cn"), "zh-CN");
    }

    #[test]
    fn normalize_locale_falls_back_to_default() {
        assert_eq!(normalize_locale("xx-YY"), "en-US");
        assert_eq!(normalize_locale(""), "en-US");
    }

    #[test]
    #[serial(i18n_locale)]
    fn tray_menu_entries_are_not_raw_i18n_keys() {
        rust_i18n::set_locale("en-US");
        let entries = tray_menu_entries();

        let raw_keys = ["show", "addNewDrive", "settings", "quit"];
        for ((id, title), raw_key) in entries.iter().zip(raw_keys.iter()) {
            assert_ne!(
                title, *raw_key,
                "menu title for {} should be localized, not raw key",
                id
            );
        }
    }

    #[test]
    #[serial(i18n_locale)]
    fn tray_menu_entries_update_with_locale() {
        rust_i18n::set_locale("zh-CN");
        let entries = tray_menu_entries();
        assert_eq!(entries[0].1, "显示");
        assert_eq!(entries[1].1, "添加新云盘");
        assert_eq!(entries[2].1, "设置");
        assert_eq!(entries[3].1, "退出");
    }

    #[test]
    #[serial(i18n_locale)]
    fn tray_menu_entries_fallback_to_default_locale() {
        // When the locale is unknown, rust_i18n should fall back to en-US
        // instead of returning raw i18n keys.
        rust_i18n::set_locale("xx-YY");
        let entries = tray_menu_entries();
        assert_eq!(entries[0].1, "Show");
        assert_eq!(entries[1].1, "Add new drive");
        assert_eq!(entries[2].1, "Settings");
        assert_eq!(entries[3].1, "Quit");
    }

    #[tokio::test]
    async fn wait_for_state_returns_immediately_when_ready() {
        let cell: OnceCell<u32> = OnceCell::const_new();
        let err_cell: std::sync::OnceLock<String> = std::sync::OnceLock::new();
        let notify = tokio::sync::Notify::const_new();
        cell.set(42).unwrap();

        let val = wait_for_state(&cell, &err_cell, &notify, std::time::Duration::from_millis(50))
            .await
            .unwrap();
        assert_eq!(*val, 42);
    }

    #[tokio::test]
    async fn wait_for_state_unblocks_on_delayed_init() {
        let cell = std::sync::Arc::new(OnceCell::const_new());
        let err_cell = std::sync::Arc::new(std::sync::OnceLock::new());
        let notify = std::sync::Arc::new(tokio::sync::Notify::const_new());

        let c = cell.clone();
        let n = notify.clone();
        tokio::spawn(async move {
            tokio::time::sleep(std::time::Duration::from_millis(20)).await;
            let _ = c.set(77u32);
            n.notify_waiters();
        });

        let val = wait_for_state(
            &cell,
            &err_cell,
            &notify,
            std::time::Duration::from_secs(1),
        )
        .await
        .unwrap();
        assert_eq!(*val, 77);
    }

    #[tokio::test]
    async fn wait_for_state_reports_init_error() {
        let cell = std::sync::Arc::new(OnceCell::<u32>::const_new());
        let err_cell = std::sync::Arc::new(std::sync::OnceLock::new());
        let notify = std::sync::Arc::new(tokio::sync::Notify::const_new());

        let e = err_cell.clone();
        let n = notify.clone();
        tokio::spawn(async move {
            tokio::time::sleep(std::time::Duration::from_millis(20)).await;
            let _ = e.set("boom".to_string());
            n.notify_waiters();
        });

        let err = wait_for_state(
            &cell,
            &err_cell,
            &notify,
            std::time::Duration::from_secs(1),
        )
        .await
        .unwrap_err();
        assert!(err.contains("boom"), "unexpected error: {}", err);
    }

    #[tokio::test]
    async fn wait_for_state_times_out_when_uninitialized() {
        let cell: OnceCell<u32> = OnceCell::const_new();
        let err_cell: std::sync::OnceLock<String> = std::sync::OnceLock::new();
        let notify = tokio::sync::Notify::const_new();

        let err = wait_for_state(&cell, &err_cell, &notify, std::time::Duration::from_millis(25))
            .await
            .unwrap_err();
        assert!(err.contains("still initializing"), "unexpected error: {}", err);
    }
}
