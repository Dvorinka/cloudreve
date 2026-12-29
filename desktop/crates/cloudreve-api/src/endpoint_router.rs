//! Multi-endpoint routing for Cloudreve Desktop.
//!
//! Probes the configured primary and alternate endpoints without credentials,
//! pins the server `instance_id` learned from the primary, and selects a
//! verified route with hysteresis. Bearer tokens are only ever sent to the
//! primary or an alternate that passed `instance_id` verification.

use crate::client::normalize_site_url;
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::sync::{Arc, Mutex as StdMutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use url::Url;

pub const SWITCH_COOLDOWN_MS: u64 = 30_000;
const SPEED_IMPROVEMENT_FACTOR: f64 = 1.20;
const RTT_IMPROVEMENT_FACTOR: f64 = 0.80;
const LOCAL_RTT_TOLERANCE: f64 = 1.15;
const MIN_SAMPLE_BYTES: u64 = 64 * 1024;
const MIN_SAMPLE_MS: u64 = 50;
const EWMA_ALPHA: f64 = 0.35;
const LOCAL_PROBE_TIMEOUT_MS: u64 = 900;
const PUBLIC_PROBE_TIMEOUT_MS: u64 = 3000;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum RoutingMode {
    #[default]
    Auto,
    PreferLocal,
    PublicOnly,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct EndpointProbeResult {
    pub url: String,
    pub is_local: bool,
    pub reachable: bool,
    pub rtt_ms: Option<u64>,
    #[serde(default)]
    pub instance_id: String,
    pub instance_matched: bool,
    #[serde(default)]
    pub site_title: String,
    pub throughput_bps: Option<u64>,
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct RouteState {
    pub primary_url: String,
    pub active_url: String,
    pub is_local_active: bool,
    pub active_rtt_ms: Option<u64>,
    pub active_throughput_bps: Option<u64>,
    pub probes: Vec<EndpointProbeResult>,
    pub last_probed_at: u64,
    pub last_switched_at: u64,
    pub probing: bool,
    #[serde(default)]
    pub pinned_instance_id: Option<String>,
}

impl RouteState {
    /// UI badge route kind: "lan" or "public".
    pub fn route_kind(&self) -> &'static str {
        if self.is_local_active {
            "lan"
        } else {
            "public"
        }
    }

    pub fn active_endpoint(&self, fallback_primary: &str) -> String {
        if self.active_url.is_empty() {
            fallback_primary.to_string()
        } else {
            self.active_url.clone()
        }
    }
}

fn normalized_host(host: &str) -> String {
    host.trim()
        .trim_start_matches('[')
        .trim_end_matches(']')
        .to_ascii_lowercase()
}

fn is_private_or_local_host(host: &str) -> bool {
    let h = normalized_host(host);
    if h.is_empty() {
        return false;
    }
    if h == "localhost"
        || h.ends_with(".local")
        || h.ends_with(".lan")
        || h.ends_with(".home.arpa")
    {
        return true;
    }
    let Ok(ip) = h.parse::<std::net::IpAddr>() else {
        return false;
    };
    match ip {
        std::net::IpAddr::V4(v4) => {
            let octets = v4.octets();
            let (a, b) = (octets[0], octets[1]);
            a == 10
                || a == 127
                || (a == 172 && (16..=31).contains(&b))
                || (a == 192 && b == 168)
                || (a == 100 && (64..=127).contains(&b))
                || (a == 169 && b == 254)
        }
        std::net::IpAddr::V6(v6) => {
            v6.is_loopback() || ((v6.segments()[0] & 0xffc0) == 0xfe80) || ((v6.segments()[0] & 0xfe00) == 0xfc00)
        }
    }
}

/// True for LAN/loopback/CGNAT mesh/mDNS endpoint URLs.
pub fn is_local_endpoint(url: &str) -> bool {
    Url::parse(url)
        .ok()
        .and_then(|parsed| parsed.host_str().map(is_private_or_local_host))
        .unwrap_or(false)
}

fn origin_of(url: &str) -> Option<String> {
    let parsed = Url::parse(url).ok()?;
    let host = parsed.host_str()?.to_ascii_lowercase();
    let port = parsed.port_or_known_default()?;
    Some(format!(
        "{}://{}:{}",
        parsed.scheme().to_ascii_lowercase(),
        host,
        port
    ))
}

fn same_origin(a: &str, b: &str) -> bool {
    match (origin_of(a), origin_of(b)) {
        (Some(a), Some(b)) => a == b,
        _ => false,
    }
}

/// Pure endpoint selection applying routing mode, strict `instance_id` match
/// filtering, throughput/RTT hysteresis (>= 20% improvement), a 30s cooldown,
/// and immediate failover when the active endpoint is no longer eligible.
pub fn select_best_endpoint(
    primary_url: &str,
    alternate_urls: &[String],
    mode: RoutingMode,
    probes: &[EndpointProbeResult],
    current_active: Option<&str>,
    last_switched_ms: u64,
    now_ms: u64,
    force: bool,
) -> String {
    if mode == RoutingMode::PublicOnly || alternate_urls.is_empty() {
        return primary_url.to_string();
    }

    let mut known: HashSet<&str> = HashSet::new();
    known.insert(primary_url);
    for alt in alternate_urls {
        if !alt.is_empty() {
            known.insert(alt.as_str());
        }
    }
    let eligible: Vec<&EndpointProbeResult> = probes
        .iter()
        .filter(|p| p.reachable && p.instance_matched && known.contains(p.url.as_str()))
        .collect();
    if eligible.is_empty() {
        return primary_url.to_string();
    }

    if mode == RoutingMode::PreferLocal {
        let local_eligible: Vec<&EndpointProbeResult> = eligible
            .iter()
            .copied()
            .filter(|p| p.url != primary_url && is_local_endpoint(&p.url))
            .collect();
        return best_by_score(&local_eligible)
            .map(|p| p.url.clone())
            .unwrap_or_else(|| primary_url.to_string());
    }

    let best = match best_by_score(&eligible) {
        Some(best) => best,
        None => return primary_url.to_string(),
    };
    let current = match current_active.and_then(|cur| eligible.iter().find(|p| p.url == cur)) {
        Some(current) => current,
        None => return best.url.clone(),
    };
    if best.url == current.url {
        return current.url.clone();
    }

    let cooldown_elapsed =
        force || now_ms.saturating_sub(last_switched_ms) >= SWITCH_COOLDOWN_MS;
    if !cooldown_elapsed {
        return current.url.clone();
    }

    if let (Some(cur_bps), Some(best_bps)) = (current.throughput_bps, best.throughput_bps) {
        if cur_bps > 0 && best_bps > 0 {
            return if best_bps as f64 >= cur_bps as f64 * SPEED_IMPROVEMENT_FACTOR {
                best.url.clone()
            } else {
                current.url.clone()
            };
        }
    }

    let cur_rtt = current.rtt_ms.unwrap_or(u64::MAX) as f64;
    let best_rtt = best.rtt_ms.unwrap_or(u64::MAX) as f64;
    if !current.is_local && best.is_local && best_rtt <= cur_rtt * LOCAL_RTT_TOLERANCE {
        return best.url.clone();
    }
    if best_rtt <= cur_rtt * RTT_IMPROVEMENT_FACTOR {
        return best.url.clone();
    }
    current.url.clone()
}

fn best_by_score<'a>(candidates: &[&'a EndpointProbeResult]) -> Option<&'a EndpointProbeResult> {
    if candidates.is_empty() {
        return None;
    }
    let with_speed: Vec<&EndpointProbeResult> = candidates
        .iter()
        .copied()
        .filter(|p| p.throughput_bps.unwrap_or(0) > 0)
        .collect();
    if with_speed.len() == candidates.len() {
        return with_speed
            .into_iter()
            .max_by_key(|p| p.throughput_bps.unwrap_or(0));
    }
    candidates.iter().copied().min_by(|a, b| {
        let score = |p: &EndpointProbeResult| {
            let rtt = p.rtt_ms.unwrap_or(u64::MAX) as f64;
            if p.is_local {
                (rtt * 0.85, 0u8)
            } else {
                (rtt, 1u8)
            }
        };
        let (ra, la) = score(a);
        let (rb, lb) = score(b);
        ra.total_cmp(&rb).then_with(|| la.cmp(&lb))
    })
}

pub fn blend_ewma_bps(previous_bps: Option<u64>, bytes: u64, elapsed_ms: u64) -> Option<u64> {
    if bytes < MIN_SAMPLE_BYTES || elapsed_ms < MIN_SAMPLE_MS {
        return previous_bps;
    }
    let sample_bps = ((bytes as f64 * 1000.0 / elapsed_ms as f64).round() as u64).max(1);
    match previous_bps {
        Some(previous) if previous > 0 => Some(
            (previous as f64 * (1.0 - EWMA_ALPHA) + sample_bps as f64 * EWMA_ALPHA) as u64,
        ),
        _ => Some(sample_bps),
    }
}

#[derive(Deserialize)]
struct ApiEnvelope {
    #[serde(default)]
    code: i32,
    #[serde(default)]
    data: Option<BasicSiteConfig>,
}

#[derive(Deserialize)]
struct BasicSiteConfig {
    #[serde(default)]
    instance_id: Option<String>,
    #[serde(default)]
    title: Option<String>,
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_millis() as u64)
        .unwrap_or(0)
}

fn ewma_key(url: &str) -> String {
    origin_of(url).unwrap_or_else(|| url.trim_end_matches('/').to_ascii_lowercase())
}

/// Coordinates endpoint probing, `instance_id` pinning, passive throughput
/// tracking, and route selection for a drive.
#[derive(Clone)]
pub struct EndpointRouter {
    http: reqwest::Client,
    state: Arc<StdMutex<RouteState>>,
    throughput_ewma: Arc<StdMutex<HashMap<String, u64>>>,
    verified_alternates: Arc<StdMutex<HashSet<String>>>,
}

impl Default for EndpointRouter {
    fn default() -> Self {
        Self::new()
    }
}

impl EndpointRouter {
    pub fn new() -> Self {
        let http = reqwest::Client::builder()
            .build()
            .expect("Failed to create endpoint probe HTTP client");
        Self {
            http,
            state: Arc::new(StdMutex::new(RouteState::default())),
            throughput_ewma: Arc::new(StdMutex::new(HashMap::new())),
            verified_alternates: Arc::new(StdMutex::new(HashSet::new())),
        }
    }

    pub fn route_state(&self) -> RouteState {
        self.state
            .lock()
            .map(|guard| guard.clone())
            .unwrap_or_default()
    }

    pub fn active_url(&self, fallback_primary: &str) -> String {
        self.route_state().active_endpoint(fallback_primary)
    }

    /// True when `url` is the primary or an alternate whose origin passed
    /// `instance_id` verification during the latest probe.
    pub fn is_verified_alternate(&self, url: &str) -> bool {
        let Some(origin) = origin_of(url) else {
            return false;
        };
        self.verified_alternates
            .lock()
            .map(|guard| guard.contains(&origin))
            .unwrap_or(false)
    }

    async fn probe_single_with(
        http: &reqwest::Client,
        throughput_ewma: &StdMutex<HashMap<String, u64>>,
        url: &str,
    ) -> EndpointProbeResult {
        let url = url.trim_end_matches('/').to_string();
        let local = is_local_endpoint(&url);
        let key = ewma_key(&url);
        let previous_bps = throughput_ewma
            .lock()
            .ok()
            .and_then(|guard| guard.get(&key).copied());
        let timeout_ms = if local {
            LOCAL_PROBE_TIMEOUT_MS
        } else {
            PUBLIC_PROBE_TIMEOUT_MS
        };
        let probe_url = format!("{}/api/v4/site/config/basic", url);
        let started = Instant::now();
        let result = http
            .get(&probe_url)
            .timeout(Duration::from_millis(timeout_ms))
            .send()
            .await;
        let rtt_ms = started.elapsed().as_millis().max(1) as u64;
        match result {
            Ok(response) => {
                if !response.status().is_success() {
                    return EndpointProbeResult {
                        url,
                        is_local: local,
                        reachable: false,
                        rtt_ms: Some(rtt_ms),
                        instance_id: String::new(),
                        instance_matched: false,
                        site_title: String::new(),
                        throughput_bps: previous_bps,
                        error: Some(format!("HTTP {}", response.status().as_u16())),
                    };
                }
                let parsed = response.json::<ApiEnvelope>().await.ok().and_then(|env| {
                    if env.code == 0 {
                        env.data
                    } else {
                        None
                    }
                });
                match parsed {
                    Some(config) => EndpointProbeResult {
                        url,
                        is_local: local,
                        reachable: true,
                        rtt_ms: Some(rtt_ms),
                        instance_id: config.instance_id.unwrap_or_default(),
                        instance_matched: false,
                        site_title: config.title.unwrap_or_default(),
                        throughput_bps: previous_bps,
                        error: None,
                    },
                    None => EndpointProbeResult {
                        url,
                        is_local: local,
                        reachable: false,
                        rtt_ms: Some(rtt_ms),
                        instance_id: String::new(),
                        instance_matched: false,
                        site_title: String::new(),
                        throughput_bps: previous_bps,
                        error: Some("Not a Cloudreve API".to_string()),
                    },
                }
            }
            Err(err) => EndpointProbeResult {
                url,
                is_local: local,
                reachable: false,
                rtt_ms: Some(rtt_ms),
                instance_id: String::new(),
                instance_matched: false,
                site_title: String::new(),
                throughput_bps: previous_bps,
                error: Some(err.to_string()),
            },
        }
    }

    pub async fn probe_single(&self, url: &str) -> EndpointProbeResult {
        Self::probe_single_with(&self.http, &self.throughput_ewma, url).await
    }

    /// Probe all endpoints for a drive and update the stored route state.
    /// Returns the new state including the pinned `instance_id` (when learned).
    pub async fn probe_account(
        &self,
        primary_url: &str,
        alternate_urls: &[String],
        mode: RoutingMode,
        pinned_instance_id: Option<&str>,
        force: bool,
    ) -> RouteState {
        let primary = if primary_url.trim().is_empty() {
            String::new()
        } else {
            normalize_site_url(primary_url)
        };
        if primary.is_empty() {
            return self.route_state();
        }
        let mut alternates: Vec<String> = Vec::new();
        for alt in alternate_urls {
            let trimmed = alt.trim().trim_end_matches('/').to_string();
            if !trimmed.is_empty() && trimmed != primary && !alternates.contains(&trimmed) {
                alternates.push(trimmed);
            }
        }
        let mut endpoints = Vec::with_capacity(alternates.len() + 1);
        endpoints.push(primary.clone());
        endpoints.extend(alternates.iter().cloned());

        if let Ok(mut guard) = self.state.lock() {
            guard.probing = true;
        }

        let mut join_set = tokio::task::JoinSet::new();
        for url in endpoints {
            let http = self.http.clone();
            let ewma = self.throughput_ewma.clone();
            join_set.spawn(async move { Self::probe_single_with(&http, &ewma, &url).await });
        }
        let mut raw_results = Vec::new();
        while let Some(result) = join_set.join_next().await {
            if let Ok(probe) = result {
                raw_results.push(probe);
            }
        }

        let pinned = pinned_instance_id
            .map(str::trim)
            .filter(|value| !value.is_empty())
            .map(str::to_string);
        let mut expected_instance_id = pinned;
        if expected_instance_id.is_none() {
            if let Some(primary_probe) = raw_results
                .iter()
                .find(|probe| probe.url == primary && probe.reachable)
            {
                let discovered = primary_probe.instance_id.trim();
                if !discovered.is_empty() {
                    expected_instance_id = Some(discovered.to_string());
                }
            }
        }

        let mut verified_origins = HashSet::new();
        let validated: Vec<EndpointProbeResult> = raw_results
            .into_iter()
            .map(|mut probe| {
                let is_primary = probe.url == primary;
                if !probe.reachable {
                    probe.instance_matched = false;
                    return probe;
                }
                if is_primary {
                    let matched = expected_instance_id.is_none()
                        || probe.instance_id.trim().is_empty()
                        || expected_instance_id.as_deref() == Some(probe.instance_id.trim());
                    probe.instance_matched = matched;
                    if !matched {
                        probe.error = Some("Different server instance_id".to_string());
                    }
                    probe
                } else if expected_instance_id.is_none() {
                    probe.instance_matched = false;
                    probe.error =
                        Some("Primary server unreachable; cannot pin instance_id".to_string());
                    probe
                } else if !probe.instance_id.trim().is_empty()
                    && expected_instance_id.as_deref() == Some(probe.instance_id.trim())
                {
                    if let Some(origin) = origin_of(&probe.url) {
                        verified_origins.insert(origin);
                    }
                    probe.instance_matched = true;
                    probe.error = None;
                    probe
                } else {
                    probe.instance_matched = false;
                    probe.error = Some("Different server instance_id".to_string());
                    probe
                }
            })
            .collect();

        if let Ok(mut guard) = self.verified_alternates.lock() {
            *guard = verified_origins;
        }

        let previous = self.route_state();
        let previous_active = if previous.active_url.is_empty() {
            None
        } else {
            Some(previous.active_url.clone())
        };
        let now = now_ms();
        let chosen = select_best_endpoint(
            &primary,
            &alternates,
            mode,
            &validated,
            previous_active.as_deref(),
            previous.last_switched_at,
            now,
            force,
        );
        let switched_at = if previous_active.as_deref() != Some(chosen.as_str()) {
            now
        } else {
            previous.last_switched_at
        };
        let chosen_probe = validated.iter().find(|probe| probe.url == chosen);
        let state = RouteState {
            primary_url: primary,
            active_url: chosen.clone(),
            is_local_active: is_local_endpoint(&chosen),
            active_rtt_ms: chosen_probe.and_then(|probe| probe.rtt_ms),
            active_throughput_bps: chosen_probe.and_then(|probe| probe.throughput_bps),
            probes: validated,
            last_probed_at: now,
            last_switched_at: switched_at,
            probing: false,
            pinned_instance_id: expected_instance_id,
        };
        if let Ok(mut guard) = self.state.lock() {
            *guard = state.clone();
        }
        state
    }

    /// Record passive transfer throughput (bytes over elapsed milliseconds)
    /// and fold it into the EWMA used for future route selection.
    pub fn record_transfer_sample(&self, url: &str, bytes: u64, elapsed_ms: u64) {
        let key = ewma_key(url);
        let updated = {
            let mut guard = match self.throughput_ewma.lock() {
                Ok(guard) => guard,
                Err(_) => return,
            };
            let previous = guard.get(&key).copied();
            match blend_ewma_bps(previous, bytes, elapsed_ms) {
                Some(next) => {
                    guard.insert(key, next);
                    next
                }
                None => return,
            }
        };
        if let Ok(mut guard) = self.state.lock() {
            for probe in guard.probes.iter_mut() {
                if same_origin(&probe.url, url) {
                    probe.throughput_bps = Some(updated);
                }
            }
            if same_origin(&guard.active_url, url) {
                guard.active_throughput_bps = Some(updated);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn primary() -> String {
        "https://cloud.example.com".to_string()
    }

    fn lan() -> String {
        "http://10.0.0.10:5212".to_string()
    }

    fn mesh() -> String {
        "http://100.77.51.73:5212".to_string()
    }

    fn probe(url: &str, local: bool, reachable: bool, rtt: Option<u64>, matched: bool) -> EndpointProbeResult {
        EndpointProbeResult {
            url: url.to_string(),
            is_local: local,
            reachable,
            rtt_ms: rtt,
            instance_id: if matched { "inst-abc".to_string() } else { String::new() },
            instance_matched: matched,
            site_title: String::new(),
            throughput_bps: None,
            error: None,
        }
    }

    #[test]
    fn detects_local_and_mesh_endpoints() {
        assert!(is_local_endpoint("http://10.0.0.10:5212"));
        assert!(is_local_endpoint("http://192.168.1.5:5212"));
        assert!(is_local_endpoint("http://172.16.4.2:5212"));
        assert!(is_local_endpoint("http://172.31.255.1:5212"));
        assert!(is_local_endpoint("http://100.77.51.73:5212"));
        assert!(is_local_endpoint("http://127.0.0.1:5212"));
        assert!(is_local_endpoint("http://localhost:5212"));
        assert!(is_local_endpoint("http://[::1]:5212"));
        assert!(is_local_endpoint("http://169.254.10.1:5212"));
        assert!(is_local_endpoint("http://nas.local:5212"));
        assert!(is_local_endpoint("http://box.lan:5212"));
        assert!(is_local_endpoint("http://printer.home.arpa:5212"));
        assert!(!is_local_endpoint("https://cloud.example.com"));
        assert!(!is_local_endpoint("https://172.32.0.1"));
        assert!(!is_local_endpoint("https://100.128.0.1"));
    }

    #[test]
    fn routing_mode_serde_is_snake_case() {
        assert_eq!(serde_json::to_string(&RoutingMode::Auto).unwrap(), "\"auto\"");
        assert_eq!(
            serde_json::to_string(&RoutingMode::PreferLocal).unwrap(),
            "\"prefer_local\""
        );
        assert_eq!(
            serde_json::to_string(&RoutingMode::PublicOnly).unwrap(),
            "\"public_only\""
        );
        assert_eq!(RoutingMode::default(), RoutingMode::Auto);
        let parsed: RoutingMode = serde_json::from_str("\"prefer_local\"").unwrap();
        assert_eq!(parsed, RoutingMode::PreferLocal);
    }

    #[test]
    fn rejects_alternate_with_mismatched_instance_id() {
        let probes = vec![
            probe(&primary(), false, true, Some(45), true),
            probe(&lan(), true, true, Some(2), false),
        ];
        assert_eq!(
            primary(),
            select_best_endpoint(
                &primary(),
                &[lan()],
                RoutingMode::Auto,
                &probes,
                Some(&primary()),
                0,
                60_000,
                false
            )
        );
        assert_eq!(
            primary(),
            select_best_endpoint(
                &primary(),
                &[lan()],
                RoutingMode::PreferLocal,
                &probes,
                Some(&primary()),
                0,
                60_000,
                false
            )
        );
    }

    #[test]
    fn auto_selects_faster_verified_lan_over_public() {
        let probes = vec![
            probe(&primary(), false, true, Some(42), true),
            probe(&lan(), true, true, Some(4), true),
        ];
        let chosen = select_best_endpoint(
            &primary(),
            &[lan()],
            RoutingMode::Auto,
            &probes,
            Some(&primary()),
            0,
            60_000,
            false,
        );
        assert_eq!(lan(), chosen);
    }

    #[test]
    fn public_only_never_uses_lan() {
        let probes = vec![
            probe(&primary(), false, true, Some(80), true),
            probe(&lan(), true, true, Some(1), true),
        ];
        assert_eq!(
            primary(),
            select_best_endpoint(
                &primary(),
                &[lan()],
                RoutingMode::PublicOnly,
                &probes,
                Some(&primary()),
                0,
                60_000,
                false
            )
        );
    }

    #[test]
    fn prefer_local_picks_fastest_verified_local_alternate() {
        let probes = vec![
            probe(&primary(), false, true, Some(10), true),
            probe(&lan(), true, true, Some(15), true),
            probe(&mesh(), true, true, Some(6), true),
        ];
        let chosen = select_best_endpoint(
            &primary(),
            &[lan(), mesh()],
            RoutingMode::PreferLocal,
            &probes,
            Some(&primary()),
            0,
            60_000,
            false,
        );
        assert_eq!(mesh(), chosen);
    }

    #[test]
    fn hysteresis_and_cooldown_prevent_flapping() {
        let mut slow_lan = probe(&lan(), true, true, Some(5), true);
        slow_lan.throughput_bps = Some(11_000_000);
        let mut primary_probe = probe(&primary(), false, true, Some(40), true);
        primary_probe.throughput_bps = Some(10_000_000);
        let probes = vec![primary_probe.clone(), slow_lan.clone()];
        // Only 10% faster (< 20% threshold) -> stay on primary.
        assert_eq!(
            primary(),
            select_best_endpoint(
                &primary(),
                &[lan()],
                RoutingMode::Auto,
                &probes,
                Some(&primary()),
                0,
                60_000,
                false
            )
        );

        slow_lan.throughput_bps = Some(25_000_000);
        let much_faster = vec![primary_probe, slow_lan];
        // Inside cooldown window -> stay on primary unless forced.
        assert_eq!(
            primary(),
            select_best_endpoint(
                &primary(),
                &[lan()],
                RoutingMode::Auto,
                &much_faster,
                Some(&primary()),
                50_000,
                60_000,
                false
            )
        );
        assert_eq!(
            lan(),
            select_best_endpoint(
                &primary(),
                &[lan()],
                RoutingMode::Auto,
                &much_faster,
                Some(&primary()),
                50_000,
                60_000,
                true
            )
        );
        // After cooldown -> switch automatically.
        assert_eq!(
            lan(),
            select_best_endpoint(
                &primary(),
                &[lan()],
                RoutingMode::Auto,
                &much_faster,
                Some(&primary()),
                20_000,
                60_000,
                false
            )
        );
    }

    #[test]
    fn immediate_failover_ignores_cooldown_when_current_unreachable() {
        let probes = vec![
            probe(&primary(), false, true, Some(50), true),
            probe(&lan(), true, false, None, false),
        ];
        let chosen = select_best_endpoint(
            &primary(),
            &[lan()],
            RoutingMode::Auto,
            &probes,
            Some(&lan()),
            59_000,
            60_000,
            false,
        );
        assert_eq!(primary(), chosen);
    }

    #[test]
    fn ewma_ignores_tiny_samples_and_blends_large_samples() {
        assert_eq!(blend_ewma_bps(None, 1024, 100), None);
        let first = blend_ewma_bps(None, 1024 * 1024, 100).unwrap();
        assert_eq!(first, 10_485_760);
        let blended = blend_ewma_bps(Some(first), 2 * 1024 * 1024, 100).unwrap();
        assert!(blended > first);
        assert!(blended < 20_971_520);
    }

    #[test]
    fn record_transfer_sample_updates_probe_throughput() {
        let router = EndpointRouter::new();
        router.record_transfer_sample(&lan(), 1024 * 1024, 100);
        let bps = router
            .throughput_ewma
            .lock()
            .unwrap()
            .get(&ewma_key(&lan()))
            .copied();
        assert_eq!(bps, Some(10_485_760));
    }
}
