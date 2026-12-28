//! LAN mode: serve the remote API on the PC's home-network addresses, one
//! listener per address (never `0.0.0.0`), and advertise it. OFF by default;
//! nothing here runs until `LanController::set_enabled(true)` or `lan.json`
//! says so.

use crate::discovery::{Advert, BEACON_PORT, Beacon};
use crate::lan_config::{self, LanConfig};
use crate::lan_tls::{self, LanTls};
use crate::network;
use crate::pair_state::{LanListener, PairState};
use crate::serve::AddressGate;
use crate::tailscale_watch::Action;
use axum::{Extension, Router};
use serde::Serialize;
use std::collections::{BTreeSet, HashMap, HashSet};
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::sync::Mutex as AsyncMutex;
use tokio::task::JoinHandle;
use tokio::time::{MissedTickBehavior, interval};
use tracing::{error, info, warn};

/// Longest a request may take to be answered (body read included) on the home-network listener.
/// Uploads stream their own body and keep their own checks, so they are exempt.
const REQUEST_TIMEOUT: Duration = Duration::from_secs(180);
/// Requests answered at the same moment on one listener; more get a plain 503.
const MAX_IN_FLIGHT: usize = 64;

/// Whether the total request timeout applies (not to the file upload route).
fn has_total_timeout(method: &axum::http::Method, path: &str) -> bool {
    let path = path.trim_end_matches('/');
    let path = path.strip_prefix("/api/v1").unwrap_or(path);
    !(method == axum::http::Method::POST && path == "/files")
}

/// Longest a public pairing request may take, body read included (v2.1). These bodies are tiny,
/// so a peer that dribbles bytes is not an honest device.
const PUBLIC_PAIR_TIMEOUT: Duration = Duration::from_secs(10);
/// Public pairing requests answered at the same moment for one address.
const PUBLIC_PAIR_PER_ADDRESS: usize = 8;
/// Public pairing requests answered at the same moment over all addresses on one listener. They
/// have their own pool, apart from `MAX_IN_FLIGHT`.
const PUBLIC_PAIR_IN_FLIGHT: usize = 16;

/// Whether the path is one of the token-less pairing routes: `/hello`, `/pair`, `/pair/request`,
/// `/pair/request/{id}` and `/pair/request/{id}/reveal` (with or without the `/api/v1` prefix).
fn is_public_pair_path(path: &str) -> bool {
    let path = path.trim_end_matches('/');
    let path = path.strip_prefix("/api/v1").unwrap_or(path);
    let parts: Vec<&str> = path.trim_start_matches('/').split('/').collect();
    match parts.as_slice() {
        ["hello"] | ["pair"] | ["pair", "request"] => true,
        ["pair", "request", id] | ["pair", "request", id, "reveal"] => !id.is_empty(),
        _ => false,
    }
}

/// Adds the total request timeout, the in-flight cap and, for the public pairing routes, the
/// 10 second limit and the per-address cap to `router`. The public pairing routes first pass the
/// per-address gate and then take a place from their own `public_in_flight` pool, never from the
/// shared `in_flight` pool, so a flood of them cannot starve the authenticated routes.
/// Every listener (home network, Tailscale and localhost) uses this.
pub(crate) fn with_request_limits(
    router: Router,
    in_flight: Arc<tokio::sync::Semaphore>,
    public_in_flight: Arc<tokio::sync::Semaphore>,
) -> Router {
    use axum::{
        extract::{ConnectInfo, Request},
        http::StatusCode,
        middleware,
        response::IntoResponse,
    };
    let gate = AddressGate::new(PUBLIC_PAIR_PER_ADDRESS);
    router.layer(middleware::from_fn(
        move |req: Request, next: middleware::Next| {
            let in_flight = in_flight.clone();
            let public_in_flight = public_in_flight.clone();
            let gate = gate.clone();
            async move {
                let public = is_public_pair_path(req.uri().path());
                let peer = req
                    .extensions()
                    .get::<ConnectInfo<SocketAddr>>()
                    .map(|c| c.0.ip());
                let _place = match (public, peer) {
                    (true, Some(ip)) => match gate.enter(ip) {
                        Some(place) => Some(place),
                        None => {
                            return (
                                StatusCode::TOO_MANY_REQUESTS,
                                "Too many at once, wait a moment",
                            )
                                .into_response();
                        }
                    },
                    _ => None,
                };
                let pool = if public { public_in_flight } else { in_flight };
                let Ok(_permit) = pool.try_acquire_owned() else {
                    return (StatusCode::SERVICE_UNAVAILABLE, "Busy, try again").into_response();
                };
                let limit = if public {
                    PUBLIC_PAIR_TIMEOUT
                } else if has_total_timeout(req.method(), req.uri().path()) {
                    REQUEST_TIMEOUT
                } else {
                    return next.run(req).await;
                };
                match tokio::time::timeout(limit, next.run(req)).await {
                    Ok(res) => res,
                    Err(_) => {
                        (StatusCode::REQUEST_TIMEOUT, "Request took too long").into_response()
                    }
                }
            }
        },
    ))
}

/// `with_request_limits` with this listener's own pools at the standard sizes.
pub(crate) fn with_standard_limits(router: Router) -> Router {
    with_request_limits(
        router,
        Arc::new(tokio::sync::Semaphore::new(MAX_IN_FLIGHT)),
        Arc::new(tokio::sync::Semaphore::new(PUBLIC_PAIR_IN_FLIGHT)),
    )
}

/// Builds the router each listener serves.
pub type RouterFactory = Arc<dyn Fn() -> Router + Send + Sync>;
/// Finds the addresses to listen on. `Err` means the adapter table could not be read: the
/// listeners that are up stay up.
pub type AddressFinder = Arc<dyn Fn() -> Result<Vec<Ipv4Addr>, String> + Send + Sync>;

/// Makes (or loads) this install's home-network certificate. Called the first time LAN mode is
/// turned on, never earlier, so an install that never uses LAN mode never makes a certificate.
pub type TlsProvider = Arc<dyn Fn() -> Result<LanTls, String> + Send + Sync>;

/// What to run next to the listeners (tests turn them off).
#[derive(Clone)]
pub struct LanOptions {
    pub discovery: bool,
    pub beacon: bool,
    pub beacon_port: u16,
    pub poll: Duration,
    /// Where the certificate comes from. Without one LAN mode refuses to start: the home-network
    /// listener is never plain HTTP.
    pub tls: Option<TlsProvider>,
    /// Which adapter instance each address sits on. A listener whose instance changed is rebound.
    pub stamps: Option<StampFinder>,
    /// Test each listener with a local connection and rebind one that refuses (twice in a row).
    pub probe: bool,
}

/// Maps each address to the id of the adapter instance it is on (0 = unknown).
pub type StampFinder = Arc<dyn Fn() -> HashMap<Ipv4Addr, u64> + Send + Sync>;

/// Failed probes in a row before a listener is called dead (one miss can be a busy moment).
const PROBE_FAILS_TO_REBIND: u32 = 2;
/// How long a local probe connection may take.
const PROBE_TIMEOUT: Duration = Duration::from_millis(800);

/// Which bound addresses must be dropped and bound again: their adapter was recreated (the
/// stamp changed, both known) or their listener stopped answering. Pure, so it is unit-tested.
pub fn plan_refresh(
    bound_stamps: &HashMap<Ipv4Addr, u64>,
    found_stamps: &HashMap<Ipv4Addr, u64>,
    probe_fails: &HashMap<Ipv4Addr, u32>,
) -> Vec<Ipv4Addr> {
    let mut out: Vec<Ipv4Addr> = bound_stamps
        .iter()
        .filter(|(ip, old)| {
            let new = found_stamps.get(ip).copied().unwrap_or(0);
            let changed = **old != 0 && new != 0 && **old != new;
            let dead = probe_fails.get(ip).copied().unwrap_or(0) >= PROBE_FAILS_TO_REBIND;
            changed || dead
        })
        .map(|(ip, _)| *ip)
        .collect();
    out.sort();
    out
}

impl Default for LanOptions {
    fn default() -> Self {
        Self {
            discovery: true,
            beacon: true,
            beacon_port: BEACON_PORT,
            poll: Duration::from_secs(5),
            tls: None,
            stamps: None,
            probe: false,
        }
    }
}

impl LanOptions {
    /// A fresh throwaway certificate (tests).
    pub fn with_ephemeral_tls(mut self) -> Self {
        self.tls = Some(Arc::new(LanTls::ephemeral));
        self
    }
}

/// The first served address by role order; addresses unknown to `found` come last. Tailscale and
/// a link are never the home-network address.
pub fn pick_primary(found: &[crate::adapters::Endpoint], served: &[Ipv4Addr]) -> Option<Ipv4Addr> {
    use crate::adapters::Role;
    let never = |ip: &Ipv4Addr| {
        found
            .iter()
            .any(|e| e.ip == *ip && matches!(e.role, Role::Tailscale | Role::Link))
    };
    found
        .iter()
        .filter(|e| !matches!(e.role, Role::Tailscale | Role::Link))
        .map(|e| e.ip)
        .find(|ip| served.contains(ip))
        .or_else(|| served.iter().copied().find(|ip| !never(ip)))
}

/// Which listeners to add and drop to go from `bound` to `found`.
pub fn plan_set(bound: &BTreeSet<Ipv4Addr>, found: &BTreeSet<Ipv4Addr>) -> Vec<Action> {
    let mut out: Vec<Action> = bound
        .difference(found)
        .map(|ip| Action::Unbind(*ip))
        .collect();
    out.extend(found.difference(bound).map(|ip| Action::Bind(*ip)));
    out
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize)]
pub struct LanSnapshot {
    pub enabled: bool,
    pub addresses: Vec<Ipv4Addr>,
    pub port: u16,
    pub advertising: bool,
}

struct Runtime {
    bound: HashMap<Ipv4Addr, (SocketAddr, JoinHandle<()>)>,
    /// The adapter instance each listener was bound on.
    stamps: HashMap<Ipv4Addr, u64>,
    /// Consecutive failed local probes per listener.
    probe_fails: HashMap<Ipv4Addr, u32>,
    failed: HashSet<Ipv4Addr>,
    /// The last adapter read failed (logged once per run of failures).
    enumeration_failed: bool,
    advert: Option<Advert>,
    beacon: Option<Beacon>,
}

pub struct LanController {
    cfg_path: PathBuf,
    cfg: Mutex<LanConfig>,
    pair: PairState,
    router: RouterFactory,
    finder: AddressFinder,
    options: LanOptions,
    runtime: Arc<AsyncMutex<Option<Runtime>>>,
    watcher: Mutex<Option<JoinHandle<()>>>,
    snapshot: Arc<Mutex<LanSnapshot>>,
    tls: Mutex<Option<Arc<LanTls>>>,
    /// Why the certificate could not be loaded the last time it was tried.
    cert_error: Mutex<Option<String>>,
}

impl LanController {
    pub fn new(
        cfg_path: PathBuf,
        cfg: LanConfig,
        pair: PairState,
        router: RouterFactory,
        finder: AddressFinder,
        options: LanOptions,
    ) -> Arc<Self> {
        let snapshot = LanSnapshot {
            enabled: cfg.enabled,
            addresses: Vec::new(),
            port: cfg.port,
            advertising: false,
        };
        Arc::new(Self {
            cfg_path,
            cfg: Mutex::new(cfg),
            pair,
            router,
            finder,
            options,
            runtime: Arc::new(AsyncMutex::new(None)),
            watcher: Mutex::new(None),
            snapshot: Arc::new(Mutex::new(snapshot)),
            tls: Mutex::new(None),
            cert_error: Mutex::new(None),
        })
    }

    /// The reason the certificate is not available, when the last attempt failed.
    pub fn certificate_error(&self) -> Option<String> {
        self.cert_error.lock().ok().and_then(|e| e.clone())
    }

    /// This install's certificate, made or loaded on first use.
    fn certificate(&self) -> Result<Arc<LanTls>, String> {
        let result = self.load_certificate();
        if let Ok(mut slot) = self.cert_error.lock() {
            *slot = result.as_ref().err().cloned();
        }
        result
    }

    fn load_certificate(&self) -> Result<Arc<LanTls>, String> {
        let mut slot = self
            .tls
            .lock()
            .map_err(|_| "the certificate is busy".to_string())?;
        if let Some(tls) = slot.as_ref() {
            return Ok(tls.clone());
        }
        let provider =
            self.options.tls.as_ref().ok_or_else(|| {
                "LAN mode needs its certificate, and this build has none".to_string()
            })?;
        let tls = Arc::new(provider().map_err(|e| {
            format!("Kynthos could not prepare the secure connection for the home network: {e}")
        })?);
        *slot = Some(tls.clone());
        Ok(tls)
    }

    /// The default finder: home-network addresses of real adapters.
    pub fn default_finder() -> AddressFinder {
        Arc::new(network::lan_candidates)
    }

    pub fn status(&self) -> LanSnapshot {
        self.snapshot.lock().map(|s| s.clone()).unwrap_or_default()
    }

    pub fn enabled(&self) -> bool {
        self.cfg.lock().map(|c| c.enabled).unwrap_or(false)
    }

    pub fn port(&self) -> u16 {
        self.cfg
            .lock()
            .map(|c| c.port)
            .unwrap_or(lan_config::DEFAULT_PORT)
    }

    /// The address (and its own port) the QR code should carry: the first served address by role
    /// (home, then hotspot). A link and Tailscale are never the choice.
    pub fn primary_endpoint(&self) -> Option<(Ipv4Addr, u16)> {
        let bound = self.pair.lan_bound();
        let served: Vec<Ipv4Addr> = bound.iter().map(|(ip, _)| *ip).collect();
        let ip = pick_primary(&crate::adapters::snapshot(), &served)?;
        bound.iter().find(|(b, _)| *b == ip).copied()
    }

    /// Starts listening if `lan.json` says LAN mode is on (call at startup).
    pub async fn start_if_enabled(self: &Arc<Self>) {
        if self.enabled()
            && let Err(e) = self.start().await
        {
            error!("Kynthos LAN mode could not start: {e}");
        }
    }

    /// Turns LAN mode on or off, saves the choice, and returns the new state.
    pub async fn set_enabled(self: &Arc<Self>, enabled: bool) -> Result<LanSnapshot, String> {
        if enabled {
            // Without a certificate LAN mode does not turn on (and is not saved as on).
            self.certificate()?;
        }
        let saved = {
            let mut cfg = self
                .cfg
                .lock()
                .map_err(|_| "settings are busy".to_string())?;
            cfg.enabled = enabled;
            cfg.clone()
        };
        lan_config::save_to(&self.cfg_path, &saved).map_err(|e| e.to_string())?;
        if enabled {
            self.start().await?;
        } else {
            self.stop().await;
        }
        Ok(self.status())
    }

    async fn start(self: &Arc<Self>) -> Result<(), String> {
        let tls = self.certificate()?;
        {
            let mut guard = self.runtime.lock().await;
            if guard.is_some() {
                return Ok(());
            }
            self.pair.set_lan_fp(Some(tls.fingerprint().to_string()));
            let mut rt = Runtime {
                bound: HashMap::new(),
                stamps: HashMap::new(),
                probe_fails: HashMap::new(),
                failed: HashSet::new(),
                enumeration_failed: false,
                advert: None,
                beacon: None,
            };
            self.sync_once(&mut rt).await;
            *guard = Some(rt);
            self.snapshot_mut().enabled = true;
        }
        let me = self.clone();
        let handle = tokio::spawn(async move {
            let mut ticker = interval(me.options.poll);
            ticker.set_missed_tick_behavior(MissedTickBehavior::Delay);
            ticker.tick().await;
            loop {
                ticker.tick().await;
                let mut guard = me.runtime.lock().await;
                let Some(rt) = guard.as_mut() else {
                    break;
                };
                me.sync_once(rt).await;
            }
        });
        if let Ok(mut w) = self.watcher.lock() {
            *w = Some(handle);
        }
        Ok(())
    }

    /// Stops every listener and the advertisement.
    pub async fn stop(self: &Arc<Self>) {
        if let Some(w) = self.watcher.lock().ok().and_then(|mut w| w.take()) {
            w.abort();
            let _ = w.await;
        }
        let rt = self.runtime.lock().await.take();
        if let Some(rt) = rt {
            for (ip, (_, handle)) in rt.bound {
                handle.abort();
                let _ = handle.await;
                info!("Kynthos remote API stopped listening on {ip}");
            }
            if let Some(a) = rt.advert {
                a.stop();
            }
            if let Some(b) = rt.beacon {
                b.stop().await;
            }
        }
        {
            let mut snap = self.snapshot_mut();
            snap.enabled = false;
            snap.addresses.clear();
            snap.advertising = false;
        }
        self.pair.set_lan_fp(None);
        self.pair.set_lan_bound(Vec::new());
        self.pair
            .emit("remote::lanChanged", serde_json::json!({ "addresses": [] }));
    }

    fn snapshot_mut(&self) -> std::sync::MutexGuard<'_, LanSnapshot> {
        match self.snapshot.lock() {
            Ok(g) => g,
            Err(poisoned) => poisoned.into_inner(),
        }
    }

    /// Where the listeners actually are (ephemeral ports show up here).
    pub async fn bound_addrs(&self) -> Vec<SocketAddr> {
        let guard = self.runtime.lock().await;
        let mut out: Vec<SocketAddr> = guard
            .as_ref()
            .map(|rt| rt.bound.values().map(|(a, _)| *a).collect())
            .unwrap_or_default();
        out.sort();
        out
    }

    async fn sync_once(&self, rt: &mut Runtime) {
        let found: BTreeSet<Ipv4Addr> = match (self.finder)() {
            Ok(list) => {
                if rt.enumeration_failed {
                    info!("Kynthos can read the network adapters again");
                    rt.enumeration_failed = false;
                }
                list.into_iter().collect()
            }
            Err(e) => {
                // Keep every listener that is up: a failed read says nothing about the network.
                if !rt.enumeration_failed {
                    error!(
                        "Kynthos could not read the network adapters, keeping the listeners: {e}"
                    );
                    rt.enumeration_failed = true;
                }
                rt.bound.keys().copied().collect()
            }
        };
        let mut changed = false;
        let found_stamps = self
            .options
            .stamps
            .as_ref()
            .map(|f| f())
            .unwrap_or_default();
        if self.options.probe {
            Self::probe_listeners(rt).await;
        }
        // An adapter that Windows recreated (or a listener that stopped answering) leaves a dead
        // socket on the same address: drop it so the plan below binds it again.
        for ip in plan_refresh(&rt.stamps, &found_stamps, &rt.probe_fails) {
            if let Some((addr, handle)) = rt.bound.remove(&ip) {
                handle.abort();
                let _ = handle.await;
                warn!(
                    "Kynthos remote API on {addr} stopped answering after a network change, binding it again"
                );
                changed = true;
            }
            rt.stamps.remove(&ip);
            rt.probe_fails.remove(&ip);
        }
        let bound: BTreeSet<Ipv4Addr> = rt.bound.keys().copied().collect();
        let port = self.port();
        for action in plan_set(&bound, &found) {
            match action {
                Action::Unbind(ip) => {
                    if let Some((_, handle)) = rt.bound.remove(&ip) {
                        handle.abort();
                        let _ = handle.await;
                        info!("Kynthos remote API stopped listening on {ip}:{port}");
                        changed = true;
                    }
                    rt.stamps.remove(&ip);
                    rt.probe_fails.remove(&ip);
                }
                Action::Bind(ip) => {
                    let addr = SocketAddr::new(IpAddr::V4(ip), port);
                    let tls = match self.certificate() {
                        Ok(tls) => tls,
                        Err(e) => {
                            if rt.failed.insert(ip) {
                                error!("Kynthos remote API cannot serve {addr}: {e}");
                            }
                            continue;
                        }
                    };
                    match tokio::net::TcpListener::bind(addr).await {
                        Ok(listener) => {
                            let actual = listener.local_addr().unwrap_or(addr);
                            // Every request on this listener is marked as a home-network one,
                            // which switches on the stricter pairing rules.
                            let limited = with_request_limits(
                                (self.router)(),
                                Arc::new(tokio::sync::Semaphore::new(MAX_IN_FLIGHT)),
                                Arc::new(tokio::sync::Semaphore::new(PUBLIC_PAIR_IN_FLIGHT)),
                            );
                            let router = limited.layer(Extension(LanListener {
                                fp: tls.fingerprint().to_string(),
                            }));
                            let handle = tokio::spawn(lan_tls::serve_tls(listener, tls, router));
                            info!("Kynthos remote API listening on {actual} (LAN mode, TLS)");
                            rt.bound.insert(ip, (actual, handle));
                            rt.stamps
                                .insert(ip, found_stamps.get(&ip).copied().unwrap_or(0));
                            rt.probe_fails.remove(&ip);
                            rt.failed.remove(&ip);
                            changed = true;
                        }
                        Err(e) => {
                            if rt.failed.insert(ip) {
                                error!("Kynthos remote API could not bind {addr}: {e}");
                            }
                        }
                    }
                }
                Action::Keep | Action::Rebind { .. } => {}
            }
        }
        rt.failed.retain(|ip| found.contains(ip));
        if changed {
            self.refresh_services(rt).await;
        }
        let open = self.pair.pairing_status().await.open;
        if let Some(a) = rt.advert.as_mut() {
            a.set_pairing_open(open);
        }
        let mut snap = self.snapshot_mut();
        snap.advertising = rt.advert.is_some();
    }

    /// Connects to each listener locally; counts a miss, or clears the count on an answer.
    async fn probe_listeners(rt: &mut Runtime) {
        for (ip, (addr, handle)) in &rt.bound {
            let alive = !handle.is_finished()
                && matches!(
                    tokio::time::timeout(PROBE_TIMEOUT, tokio::net::TcpStream::connect(addr)).await,
                    Ok(Ok(_))
                );
            if alive {
                rt.probe_fails.remove(ip);
            } else {
                *rt.probe_fails.entry(*ip).or_insert(0) += 1;
            }
        }
    }

    /// New listener set: refresh the snapshot, tell the UI, restart mDNS and the beacon.
    async fn refresh_services(&self, rt: &mut Runtime) {
        let mut ips: Vec<Ipv4Addr> = rt.bound.keys().copied().collect();
        ips.sort();
        {
            let mut snap = self.snapshot_mut();
            snap.addresses = ips.clone();
            snap.port = self.port();
        }
        let with_ports: Vec<(Ipv4Addr, u16)> = ips
            .iter()
            .filter_map(|ip| rt.bound.get(ip).map(|(a, _)| (*ip, a.port())))
            .collect();
        self.pair.set_lan_bound(with_ports);
        self.pair.emit(
            "remote::lanChanged",
            serde_json::json!({ "addresses": ips.iter().map(ToString::to_string).collect::<Vec<_>>() }),
        );
        if let Some(a) = rt.advert.take() {
            a.stop();
        }
        if let Some(b) = rt.beacon.take() {
            b.stop().await;
        }
        if ips.is_empty() {
            return;
        }
        let actual_port = rt
            .bound
            .values()
            .map(|(a, _)| a.port())
            .next()
            .unwrap_or(self.port());
        let open = self.pair.pairing_status().await.open;
        if self.options.discovery {
            let info = &self.pair.info;
            let fp = self.pair.lan_fingerprint();
            match Advert::start(
                &ips,
                actual_port,
                &info.host_id,
                &info.host_name,
                open,
                fp.as_deref(),
            ) {
                Ok(a) => rt.advert = Some(a),
                Err(e) => warn!("Kynthos could not advertise on the network: {e}"),
            }
        }
        if self.options.beacon {
            let (b, _) = Beacon::start(&ips, self.options.beacon_port, &self.pair).await;
            rt.beacon = Some(b);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::auth::DeviceStore;
    use crate::host_pair::UnavailableHostPair;
    use crate::pair_state::HostInfo;

    #[test]
    fn only_the_upload_route_skips_the_total_timeout() {
        use axum::http::Method;
        assert!(!has_total_timeout(&Method::POST, "/api/v1/files"));
        assert!(!has_total_timeout(&Method::POST, "/api/v1/files/"));
        assert!(has_total_timeout(&Method::GET, "/api/v1/files"));
        assert!(has_total_timeout(
            &Method::POST,
            "/api/v1/files/a.txt/delete"
        ));
        assert!(has_total_timeout(&Method::POST, "/api/v1/downloads"));
    }

    #[tokio::test]
    async fn requests_over_the_cap_get_a_503_and_free_slots_work() {
        use axum::{body::Body, http::Request, routing::get};
        use tower::ServiceExt;
        let router = Router::new().route("/x", get(|| async { "ok" }));
        let sem = Arc::new(tokio::sync::Semaphore::new(1));
        let app = with_request_limits(
            router,
            sem.clone(),
            Arc::new(tokio::sync::Semaphore::new(4)),
        );
        let held = sem.clone().try_acquire_owned().unwrap();
        let req = || Request::builder().uri("/x").body(Body::empty()).unwrap();
        let full = app.clone().oneshot(req()).await.unwrap();
        assert_eq!(full.status(), 503);
        drop(held);
        let ok = app.oneshot(req()).await.unwrap();
        assert_eq!(ok.status(), 200);
    }

    #[tokio::test]
    async fn the_public_pairing_routes_use_their_own_pool_and_never_the_shared_one() {
        use axum::{body::Body, http::Request, routing::get};
        use tower::ServiceExt;
        let router = Router::new()
            .route("/api/v1/hello", get(|| async { "ok" }))
            .route("/api/v1/status", get(|| async { "ok" }));
        let shared = Arc::new(tokio::sync::Semaphore::new(1));
        let public = Arc::new(tokio::sync::Semaphore::new(1));
        let app = with_request_limits(router, shared.clone(), public.clone());
        let get_path = |path: &str| {
            let mut req = Request::builder().uri(path).body(Body::empty()).unwrap();
            req.extensions_mut()
                .insert(axum::extract::ConnectInfo(SocketAddr::from((
                    [192, 168, 1, 5],
                    50_000,
                ))));
            req
        };
        // The shared pool is used up: pairing still answers.
        let held_shared = shared.clone().try_acquire_owned().unwrap();
        assert_eq!(
            app.clone()
                .oneshot(get_path("/api/v1/hello"))
                .await
                .unwrap()
                .status(),
            200
        );
        assert_eq!(
            app.clone()
                .oneshot(get_path("/api/v1/status"))
                .await
                .unwrap()
                .status(),
            503
        );
        drop(held_shared);
        // The public pool is used up: the normal routes are not touched.
        let held_public = public.clone().try_acquire_owned().unwrap();
        assert_eq!(
            app.clone()
                .oneshot(get_path("/api/v1/hello"))
                .await
                .unwrap()
                .status(),
            503
        );
        assert_eq!(
            app.clone()
                .oneshot(get_path("/api/v1/status"))
                .await
                .unwrap()
                .status(),
            200
        );
        drop(held_public);
        assert_eq!(
            app.oneshot(get_path("/api/v1/hello"))
                .await
                .unwrap()
                .status(),
            200
        );
    }

    #[tokio::test]
    async fn an_address_over_its_gate_is_refused_before_it_takes_a_pool_place() {
        use axum::{body::Body, http::Request, routing::get};
        use tower::ServiceExt;
        let release = Arc::new(tokio::sync::Notify::new());
        let hold = release.clone();
        let router = Router::new().route(
            "/api/v1/hello",
            get(move || {
                let hold = hold.clone();
                async move {
                    hold.notified().await;
                    "ok"
                }
            }),
        );
        let public = Arc::new(tokio::sync::Semaphore::new(PUBLIC_PAIR_IN_FLIGHT));
        let app = with_request_limits(
            router,
            Arc::new(tokio::sync::Semaphore::new(64)),
            public.clone(),
        );
        let from = || {
            let mut req = Request::builder()
                .uri("/api/v1/hello")
                .body(Body::empty())
                .unwrap();
            req.extensions_mut()
                .insert(axum::extract::ConnectInfo(SocketAddr::from((
                    [192, 168, 1, 101],
                    50_000,
                ))));
            req
        };
        let mut held = Vec::new();
        for _ in 0..PUBLIC_PAIR_PER_ADDRESS {
            let app = app.clone();
            let req = from();
            held.push(tokio::spawn(async move { app.oneshot(req).await.unwrap() }));
        }
        tokio::time::sleep(Duration::from_millis(200)).await;
        let before = public.available_permits();
        assert_eq!(app.clone().oneshot(from()).await.unwrap().status(), 429);
        assert_eq!(
            public.available_permits(),
            before,
            "the refused one took no place"
        );
        release.notify_waiters();
        for h in held {
            assert_eq!(h.await.unwrap().status(), 200);
        }
    }

    #[test]
    fn only_the_token_less_pairing_routes_are_public_pair_paths() {
        for p in [
            "/api/v1/hello",
            "/api/v1/pair",
            "/api/v1/pair/request",
            "/api/v1/pair/request/abc123",
            "/api/v1/pair/request/abc123/reveal",
            "/pair/request/abc123/",
        ] {
            assert!(is_public_pair_path(p), "{p}");
        }
        for p in [
            "/api/v1/files",
            "/api/v1/library",
            "/api/v1/pair/other",
            "/api/v1/pair/request/abc/reveal/extra",
            "/api/v1/pair/request//reveal",
            "/api/v1/status",
        ] {
            assert!(!is_public_pair_path(p), "{p}");
        }
    }

    #[test]
    fn one_address_gets_eight_places_and_frees_them_when_done() {
        let gate = AddressGate::new(PUBLIC_PAIR_PER_ADDRESS);
        let ip = IpAddr::from([192, 168, 1, 5]);
        let places: Vec<_> = (0..PUBLIC_PAIR_PER_ADDRESS)
            .map(|_| gate.enter(ip).expect("a place"))
            .collect();
        assert!(gate.enter(ip).is_none(), "the ninth is refused");
        assert!(gate.enter(IpAddr::from([192, 168, 1, 6])).is_some());
        drop(places);
        assert!(gate.enter(ip).is_some(), "freed places can be used again");
    }

    #[tokio::test]
    async fn a_ninth_public_request_from_one_address_waits_outside_but_other_routes_do_not() {
        use axum::{body::Body, http::Request, routing::get};
        use tower::ServiceExt;
        let gate_open = Arc::new(tokio::sync::Notify::new());
        let hold = gate_open.clone();
        let router = Router::new()
            .route(
                "/api/v1/hello",
                get(move || {
                    let hold = hold.clone();
                    async move {
                        hold.notified().await;
                        "ok"
                    }
                }),
            )
            .route("/api/v1/status", get(|| async { "ok" }));
        let app = with_request_limits(
            router,
            Arc::new(tokio::sync::Semaphore::new(64)),
            Arc::new(tokio::sync::Semaphore::new(PUBLIC_PAIR_IN_FLIGHT)),
        );
        let from = |ip: [u8; 4], path: &str| {
            let mut req = Request::builder().uri(path).body(Body::empty()).unwrap();
            req.extensions_mut()
                .insert(axum::extract::ConnectInfo(SocketAddr::from((ip, 50_000))));
            req
        };
        let mut held = Vec::new();
        for _ in 0..PUBLIC_PAIR_PER_ADDRESS {
            let app = app.clone();
            let req = from([192, 168, 1, 5], "/api/v1/hello");
            held.push(tokio::spawn(async move { app.oneshot(req).await.unwrap() }));
        }
        tokio::time::sleep(Duration::from_millis(200)).await;
        let ninth = app
            .clone()
            .oneshot(from([192, 168, 1, 5], "/api/v1/hello"))
            .await
            .unwrap();
        assert_eq!(ninth.status(), 429);
        let other_route = app
            .clone()
            .oneshot(from([192, 168, 1, 5], "/api/v1/status"))
            .await
            .unwrap();
        assert_eq!(
            other_route.status(),
            200,
            "normal API routes are not counted"
        );
        gate_open.notify_waiters();
        for h in held {
            assert_eq!(h.await.unwrap().status(), 200);
        }
        let again = from([192, 168, 1, 5], "/api/v1/hello");
        let app2 = app.clone();
        let t = tokio::spawn(async move { app2.oneshot(again).await.unwrap() });
        tokio::time::sleep(Duration::from_millis(100)).await;
        gate_open.notify_waiters();
        assert_eq!(t.await.unwrap().status(), 200);
    }

    fn set(ips: &[[u8; 4]]) -> BTreeSet<Ipv4Addr> {
        ips.iter().map(|b| Ipv4Addr::from(*b)).collect()
    }

    #[test]
    fn plan_for_a_set_of_addresses() {
        let a = [192, 168, 1, 20];
        let b = [10, 0, 0, 5];
        assert!(plan_set(&set(&[a]), &set(&[a])).is_empty());
        assert_eq!(
            plan_set(&set(&[]), &set(&[a, b])),
            vec![
                Action::Bind(Ipv4Addr::from(b)),
                Action::Bind(Ipv4Addr::from(a))
            ]
        );
        assert_eq!(
            plan_set(&set(&[a, b]), &set(&[b])),
            vec![Action::Unbind(Ipv4Addr::from(a))]
        );
        let mixed = plan_set(&set(&[a]), &set(&[b]));
        assert!(mixed.contains(&Action::Unbind(Ipv4Addr::from(a))));
        assert!(mixed.contains(&Action::Bind(Ipv4Addr::from(b))));
    }

    fn stamps(list: &[([u8; 4], u64)]) -> HashMap<Ipv4Addr, u64> {
        list.iter().map(|(b, s)| (Ipv4Addr::from(*b), *s)).collect()
    }

    #[test]
    fn a_recreated_adapter_is_rebound_on_the_same_address() {
        let hotspot = [192, 168, 137, 1];
        let home = [192, 168, 1, 101];
        let bound = stamps(&[(hotspot, 7), (home, 3)]);
        let none = HashMap::new();
        // Same adapters: nothing to do.
        assert!(plan_refresh(&bound, &bound, &none).is_empty());
        // The hotspot adapter came back with a new instance id: only it is rebound.
        let found = stamps(&[(hotspot, 8), (home, 3)]);
        assert_eq!(
            plan_refresh(&bound, &found, &none),
            vec![Ipv4Addr::from(hotspot)]
        );
    }

    #[test]
    fn an_unknown_adapter_id_never_forces_a_rebind() {
        let a = [192, 168, 1, 101];
        let none = HashMap::new();
        assert!(plan_refresh(&stamps(&[(a, 0)]), &stamps(&[(a, 5)]), &none).is_empty());
        assert!(plan_refresh(&stamps(&[(a, 5)]), &stamps(&[(a, 0)]), &none).is_empty());
        assert!(plan_refresh(&stamps(&[(a, 5)]), &HashMap::new(), &none).is_empty());
    }

    #[test]
    fn a_listener_that_refuses_twice_is_rebound_but_one_miss_is_not() {
        let a = Ipv4Addr::from([192, 168, 137, 1]);
        let bound = stamps(&[([192, 168, 137, 1], 7)]);
        let one: HashMap<Ipv4Addr, u32> = [(a, 1)].into();
        let two: HashMap<Ipv4Addr, u32> = [(a, 2)].into();
        assert!(plan_refresh(&bound, &bound, &one).is_empty());
        assert_eq!(plan_refresh(&bound, &bound, &two), vec![a]);
    }

    #[test]
    fn the_qr_address_follows_role_order_and_never_picks_a_link() {
        use crate::adapters::{Endpoint, Role};
        let ep = |ip: [u8; 4], role| Endpoint {
            ip: Ipv4Addr::from(ip),
            prefix: 24,
            role,
            adapter: String::new(),
            mac: String::new(),
            category: None,
            iface_id: 0,
            served: true,
        };
        let found = [
            ep([192, 168, 1, 101], Role::Home),
            ep([192, 168, 137, 1], Role::Hotspot),
            ep([100, 64, 0, 20], Role::Tailscale),
            ep([10, 10, 10, 1], Role::Link),
        ];
        let all = [
            Ipv4Addr::new(10, 10, 10, 1),
            Ipv4Addr::new(192, 168, 1, 101),
            Ipv4Addr::new(192, 168, 137, 1),
        ];
        assert_eq!(
            pick_primary(&found, &all),
            Some(Ipv4Addr::new(192, 168, 1, 101))
        );
        assert_eq!(
            pick_primary(&found, &all[..1]),
            None,
            "a link is never the QR address"
        );
        assert_eq!(
            pick_primary(&found, &[all[0], all[2]]),
            Some(Ipv4Addr::new(192, 168, 137, 1))
        );
        assert_eq!(pick_primary(&found, &[]), None);
    }

    #[tokio::test]
    async fn a_failed_adapter_read_keeps_the_listeners_that_are_up() {
        let fail = Arc::new(std::sync::atomic::AtomicBool::new(false));
        let flag = fail.clone();
        let c = controller(
            false,
            Arc::new(move || {
                if flag.load(std::sync::atomic::Ordering::SeqCst) {
                    Err("boom".to_string())
                } else {
                    Ok(vec![Ipv4Addr::LOCALHOST])
                }
            }),
        );
        c.set_enabled(true).await.unwrap();
        assert_eq!(c.bound_addrs().await.len(), 1);
        fail.store(true, std::sync::atomic::Ordering::SeqCst);
        {
            let mut guard = c.runtime.lock().await;
            c.sync_once(guard.as_mut().unwrap()).await;
        }
        assert_eq!(c.bound_addrs().await.len(), 1, "still listening");
        c.set_enabled(false).await.unwrap();
    }

    fn pair_state() -> PairState {
        PairState::new(
            Arc::new(AsyncMutex::new(DeviceStore::default())),
            HostInfo {
                version: "0.0.0".into(),
                host_name: "TEST-PC".into(),
                host_id: "0123456789abcdef".into(),
                port: 0,
            },
            Arc::new(|_, _| {}),
            Arc::new(UnavailableHostPair),
        )
    }

    fn controller(enabled: bool, finder: AddressFinder) -> Arc<LanController> {
        controller_with(
            enabled,
            finder,
            LanOptions {
                discovery: false,
                beacon: false,
                ..LanOptions::default()
            }
            .with_ephemeral_tls(),
        )
    }

    fn controller_with(
        enabled: bool,
        finder: AddressFinder,
        options: LanOptions,
    ) -> Arc<LanController> {
        let pair = pair_state();
        let for_router = pair.clone();
        let router: RouterFactory = Arc::new(move || {
            crate::hello::public_routes::<PairState>().with_state(for_router.clone())
        });
        let dir = std::env::temp_dir().join(format!("kynthos-lanctl-{}", rand::random::<u32>()));
        LanController::new(
            dir.join("lan.json"),
            LanConfig {
                enabled,
                port: 0,
                ..LanConfig::default()
            },
            pair,
            router,
            finder,
            options,
        )
    }

    #[tokio::test]
    async fn without_a_certificate_lan_mode_refuses_and_is_not_saved_as_on() {
        let c = controller_with(
            false,
            Arc::new(|| Ok(vec![Ipv4Addr::LOCALHOST])),
            LanOptions {
                discovery: false,
                beacon: false,
                ..LanOptions::default()
            },
        );
        assert!(c.set_enabled(true).await.is_err());
        assert!(!c.enabled());
        assert!(c.bound_addrs().await.is_empty());
    }

    #[tokio::test]
    async fn the_certificate_fingerprint_is_published_only_while_lan_mode_is_on() {
        let c = controller(false, Arc::new(|| Ok(vec![Ipv4Addr::LOCALHOST])));
        assert_eq!(c.pair.lan_fingerprint(), None);
        c.set_enabled(true).await.unwrap();
        let fp = c.pair.lan_fingerprint().expect("fingerprint while on");
        assert_eq!(fp.len(), 64);
        assert_eq!(c.pair.hello().await.fp.as_deref(), Some(fp.as_str()));
        c.set_enabled(false).await.unwrap();
        assert_eq!(c.pair.lan_fingerprint(), None);
        // Turning it on again keeps the same certificate.
        c.set_enabled(true).await.unwrap();
        assert_eq!(c.pair.lan_fingerprint(), Some(fp));
        c.set_enabled(false).await.unwrap();
    }

    #[tokio::test]
    async fn a_fresh_controller_binds_nothing() {
        let c = controller(false, Arc::new(|| Ok(vec![Ipv4Addr::LOCALHOST])));
        c.start_if_enabled().await;
        assert!(c.bound_addrs().await.is_empty());
        assert!(!c.status().enabled);
    }

    #[tokio::test]
    async fn turning_lan_mode_on_binds_each_address_and_off_releases_them() {
        let c = controller(false, Arc::new(|| Ok(vec![Ipv4Addr::LOCALHOST])));
        let snap = c.set_enabled(true).await.unwrap();
        assert!(snap.enabled);
        assert_eq!(snap.addresses, vec![Ipv4Addr::LOCALHOST]);
        let bound = c.bound_addrs().await;
        assert_eq!(bound.len(), 1);
        assert!(bound[0].port() != 0);
        let snap = c.set_enabled(false).await.unwrap();
        assert!(!snap.enabled);
        assert!(c.bound_addrs().await.is_empty());
        assert!(tokio::net::TcpStream::connect(bound[0]).await.is_err());
    }
}
