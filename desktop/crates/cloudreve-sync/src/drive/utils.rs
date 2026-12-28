use std::path::PathBuf;
#[cfg(windows)]
use std::sync::{OnceLock, mpsc};

use anyhow::{Context, Result};
use cloudreve_api::models::uri::CrUri;
use url::Url;
#[cfg(windows)]
use widestring::U16CString;
#[cfg(windows)]
use windows::Win32::{
    System::Com::{COINIT_APARTMENTTHREADED, CoInitializeEx},
    UI::Shell::{SHCNE_ID, SHCNF_PATHW, SHChangeNotify},
};

use crate::drive::mounts::DriveConfig;

pub fn local_path_to_cr_uri(path: PathBuf, root: PathBuf, remote_base: String) -> Result<CrUri> {
    let mut base = CrUri::new(&remote_base)?;

    // Strip the root from path to get the relative path
    let relative = path.strip_prefix(&root).context("Path is not under root")?;

    // Convert to string with forward slashes (for URI compatibility)
    let relative_str = relative
        .to_str()
        .context("Path contains invalid UTF-8")?
        .replace("\\", "/");

    // Join the relative path to the base URI if not empty
    if !relative_str.is_empty() {
        base.join(&relative_str.split("/").collect::<Vec<&str>>());
    }

    Ok(base)
}

pub fn remote_path_to_local_relative_path(
    remote_path: &CrUri,
    remote_base: &CrUri,
) -> Result<PathBuf> {
    let remote_path_str = remote_path.path().clone();
    let remote_base_str = remote_base.path().clone();

    // 1. add ending slash if not presented to remote_base_str
    let remote_base_str = if !remote_base_str.ends_with('/') {
        remote_base_str + "/"
    } else {
        remote_base_str
    };

    // 2. remove remote_base_str from remote_path_str
    let relative_path = remote_path_str
        .strip_prefix(&remote_base_str)
        .context("Path is not under remote base")?;

    // 3. make sure OS slash is used
    let relative_path = relative_path.replace("/", std::path::MAIN_SEPARATOR_STR);

    Ok(PathBuf::from(relative_path))
}

/// Generate a URL to view a folder or file online.
///
/// For folders: pass the folder path as `folder_path` and None for `open_file`
/// For files: pass the parent folder path as `folder_path` and the file path as `open_file`
pub fn view_online_url(
    folder_path: &str,
    open_file: Option<&str>,
    config: &DriveConfig,
) -> Result<String> {
    let mut base = config.instance_url.parse::<Url>()?;
    base.set_path("/home");

    {
        let mut query = base.query_pairs_mut();
        query.append_pair("path", folder_path);

        if let Some(file) = open_file {
            query.append_pair("open", file);
        }

        query.append_pair("user_hint", config.user_id.as_str());
    }

    Ok(base.to_string())
}

pub fn recycle_bin_url(config: &DriveConfig) -> Result<String> {
    let mut base = config.instance_url.parse::<Url>()?;
    base.set_path("/home");

    {
        let mut query = base.query_pairs_mut();
        query.append_pair("user_hint", config.user_id.as_str());
        query.append_pair("path", "cloudreve://trash");
    }

    Ok(base.to_string())
}

#[cfg(windows)]
type ShellJob = Box<dyn FnOnce() + Send>;

/// Runs `job` on the one COM-initialized (STA) thread reserved for shell object calls.
///
/// Shell items and property stores must not be used from tokio workers: those have no
/// apartment, and concurrent calls there were linked to heap corruption while a new local
/// folder and its files finished uploading. On non-Windows platforms jobs run inline.
pub fn run_on_shell_thread<T: Send + 'static>(
    job: impl FnOnce() -> Result<T> + Send + 'static,
) -> Result<T> {
    #[cfg(windows)]
    {
        static SHELL_THREAD: OnceLock<mpsc::Sender<ShellJob>> = OnceLock::new();
        let sender = SHELL_THREAD.get_or_init(|| {
            let (sender, jobs) = mpsc::channel::<ShellJob>();
            std::thread::Builder::new()
                .name("shell-sta".into())
                .spawn(move || {
                    // Never uninitialized: the thread lives as long as the process.
                    if let Err(e) =
                        unsafe { CoInitializeEx(None, COINIT_APARTMENTTHREADED) }.ok()
                    {
                        tracing::error!(target: "drive::utils", error = ?e, "Failed to initialize COM on shell thread");
                    }
                    for job in jobs {
                        job();
                    }
                })
                .expect("failed to spawn shell thread");
            sender
        });

        let (reply, result) = mpsc::sync_channel(1);
        sender
            .send(Box::new(move || {
                let _ = reply.send(job());
            }))
            .map_err(|_| anyhow::anyhow!("shell thread is gone"))?;
        result.recv().context("shell job did not complete")?
    }

    #[cfg(not(windows))]
    {
        job()
    }
}

/// Notifies the platform shell that a local file or directory changed.
///
/// On Windows this calls `SHChangeNotify` so Explorer refreshes Cloud Files
/// placeholder state, shell overlays, and file attributes after create/delete or
/// hydrate/dehydrate operations.
#[cfg(windows)]
pub fn notify_shell_change(path: &PathBuf, event: SHCNE_ID) -> Result<()> {
    let utf16_path = U16CString::from_os_str(path.as_path())?;
    run_on_shell_thread(move || {
        unsafe {
            SHChangeNotify(
                event,
                SHCNF_PATHW,
                Some(utf16_path.as_ptr() as *const _),
                None,
            );
        }
        Ok(())
    })?;
    Ok(())
}

/// No-op shell notification shim for non-Windows full sync.
///
/// Linux and other non-Windows platforms do not use the Windows CFAPI
/// placeholder model, and there is no single cross-desktop equivalent of
/// `SHChangeNotify`. Ordinary file managers observe real file and directory
/// changes through filesystem notifications, so full-sync correctness does not
/// depend on an explicit shell refresh hook here.
#[cfg(not(windows))]
pub fn notify_shell_change(_path: &PathBuf, _event: u32) -> Result<()> {
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn run_on_shell_thread_returns_job_result() {
        let value = run_on_shell_thread(|| Ok(41 + 1)).unwrap();
        assert_eq!(value, 42);
        let err = run_on_shell_thread::<()>(|| anyhow::bail!("job failed")).unwrap_err();
        assert!(err.to_string().contains("job failed"));
    }

    #[cfg(windows)]
    #[test]
    fn jobs_from_many_threads_run_on_one_named_thread() {
        let names: Vec<_> = (0..8)
            .map(|_| {
                std::thread::spawn(|| {
                    run_on_shell_thread(|| {
                        let t = std::thread::current();
                        Ok((t.id(), t.name().map(str::to_owned)))
                    })
                    .unwrap()
                })
            })
            .map(|h| h.join().unwrap())
            .collect();
        assert!(names.iter().all(|n| *n == names[0]));
        assert_eq!(names[0].1.as_deref(), Some("shell-sta"));
    }

    #[test]
    fn local_path_to_cr_uri_encodes_spaces() {
        let uri = local_path_to_cr_uri(
            PathBuf::from("/sync/dir with spaces/file name.txt"),
            PathBuf::from("/sync"),
            "cloudreve://my".to_string(),
        )
        .unwrap();

        // The wire URI must carry percent-encoded segments, never raw spaces.
        assert!(
            uri.to_string()
                .contains("dir%20with%20spaces/file%20name.txt"),
            "uri: {}",
            uri.to_string()
        );
        assert!(!uri.to_string().contains(' '));
        // The decoded path round-trips to the original names.
        assert_eq!(uri.path(), "/dir with spaces/file name.txt");
    }
}
