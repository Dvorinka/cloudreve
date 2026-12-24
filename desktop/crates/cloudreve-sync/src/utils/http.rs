use std::time::Duration;

/// Direct object/thumbnail downloads bypass the API client, so they need
/// their own connect and per-read bounds. No total duration is imposed here:
/// large object downloads may legitimately run longer than a fixed request
/// timeout, while shell-facing callers enforce their own outer bound.
pub fn bounded_download_client() -> reqwest::Client {
    reqwest::Client::builder()
        .connect_timeout(Duration::from_secs(5))
        .read_timeout(Duration::from_secs(10))
        .build()
        .expect("failed to build bounded download client")
}
