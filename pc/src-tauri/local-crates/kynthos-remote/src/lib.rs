//! Kynthos remote: the HTTP API the phone app uses to browse, download and
//! launch. It listens only on localhost at startup plus the Tailscale address
//! whenever it is present (and the home-network addresses only while LAN mode
//! is on, which is off by default). Every route except `/hello` and `/pair*`
//! needs a bearer token from `auth`.

pub mod activity;
pub mod adapters;
pub mod apollo_apps;
pub mod art;
pub mod auth;
pub mod catalog;
pub mod commands;
pub mod desktop;
pub mod discovery;
pub mod events;
pub mod files;
pub mod firewall;
pub mod foreground;
pub mod game_finds;
pub mod game_options;
pub mod game_size;
pub mod guard;
#[cfg(test)]
mod guest_tests;
pub mod hello;
pub mod host_pair;
pub mod hotspot_sleep;
pub mod hw_amd;
pub mod hw_api;
pub mod hw_case_fans;
pub mod hw_effects;
pub mod hw_gpu;
pub mod hw_lights;
pub mod hw_lights_api;
pub mod hw_power;
pub mod hw_settings;
pub mod identity;
pub mod images;
pub mod kynthos;
pub mod lan;
pub mod lan_commands;
pub mod lan_config;
pub mod lan_key_file;
pub mod lan_tls;
pub mod laptop;
pub mod launcher;
pub mod library_edit;
pub mod lights;
pub mod live;
pub mod local_hooks;
pub mod look;
pub mod missing;
pub mod network;
pub mod openrgb;
pub mod pair_abuse;
pub mod pair_codes;
pub mod pair_number;
pub mod pair_request;
pub mod pair_state;
#[cfg(test)]
mod pairing_tests;
pub mod pc;
pub mod pc_controls;
pub mod pc_live;
pub mod play;
pub mod playtime;
pub mod power;
pub mod rate_limit;
pub mod ready;
pub mod routes;
pub mod serve;
pub mod sessions;
pub mod setup_health;
pub mod shared_folder;
pub mod steam_news;
pub mod storage;
pub mod streams;
pub mod tailscale_watch;
pub mod tv_channel;
pub mod uninstall;
pub mod wake_relay;
pub mod wake_unlock;

pub use activity::{activity_fix, activity_list};
pub use commands::*;
pub use desktop::*;
pub use game_finds::{
    discovery_add, discovery_never_ask, discovery_not_now, discovery_restore_hidden,
    discovery_scan, discovery_state, games_settings, games_settings_add_folder, games_settings_set,
};
pub use game_size::*;
pub use hw_api::shutdown_lights;
pub use lan_commands::*;
pub use lights::{
    lights_cities, lights_daylight_set, lights_default_set, lights_dismiss_signal, lights_game_set,
    lights_games_auto, lights_part_find, lights_part_set, lights_profile_apply,
    lights_profile_create, lights_profile_delete, lights_profile_duplicate, lights_profile_update,
    lights_resume, lights_schedule_create, lights_schedule_delete, lights_schedule_order,
    lights_schedule_update, lights_schedules_pause, lights_screen_match, lights_set,
    lights_signal_preview, lights_signal_set, lights_state,
};
pub use live::{live_now, live_send_message};
pub use missing::{missing_keep, missing_reinstall, missing_remove};
pub use pc_controls::*;
pub use playtime::{playtime_game, playtime_summary};
pub use setup_health::{setup_health_check, setup_health_fix, setup_health_list};
pub use wake_relay::{remote_clear_wake_relay, remote_set_wake_relay, remote_wake_relay_state};
pub use wake_unlock::{
    unlock_allow_phone, unlock_lock_now, unlock_power_on, unlock_power_on_away,
    unlock_power_on_tidy, unlock_remove, unlock_set_up, unlock_state,
};

use auth::DeviceStore;
use pair_state::{DevicesHandle, HostInfo, PairState};
use std::net::SocketAddr;
use std::sync::Arc;
use tauri::{AppHandle, Emitter};
use tokio::sync::Mutex;
use tracing::{error, info};

/// How often devices that never fetched their approved token are withdrawn.
const ORPHAN_SWEEP_EVERY: std::time::Duration = std::time::Duration::from_secs(30);

/// How long to wait before trying the localhost port again.
const LOCALHOST_RETRY: std::time::Duration = std::time::Duration::from_secs(5);
/// The failed localhost bind is logged on the first try and then every this many tries.
const LOCALHOST_LOG_EVERY: u32 = 12;

/// Default port; chosen clear of Apollo (47984-48010).
pub const REMOTE_PORT: u16 = 47110;

pub struct RemoteState {
    pub app: AppHandle,
    pub devices: DevicesHandle,
    pub events: events::EventHub,
    /// What phones send to the TV, held in memory until the TV reads it.
    pub tv: Arc<tv_channel::TvChannel>,
    /// Ask Kynthos and Tonight: the rate limit and the last Tonight picks.
    /// What the public pairing routes need (no Tauri handle inside).
    pub pair: PairState,
    /// Wake and unlock: which phone may unlock this PC, and the unlock log.
    pub unlock: Arc<wake_unlock::engine::Engine>,
    /// LAN mode (off unless `lan.json` or `remoteSetLanMode` turns it on).
    pub lan: Arc<lan::LanController>,
    /// Game discovery (store scanning, custom folders, add-to-host progress).
    pub game_finds: Arc<game_finds::DiscoveryService>,
}

pub type Shared = Arc<RemoteState>;

static RUNTIME: std::sync::OnceLock<Shared> = std::sync::OnceLock::new();

/// The running remote state once `start` has initialized it.
pub(crate) fn shared() -> Option<Shared> {
    RUNTIME.get().cloned()
}

impl axum::extract::FromRef<Shared> for PairState {
    fn from_ref(state: &Shared) -> Self {
        state.pair.clone()
    }
}

/// Starts the server on localhost at startup plus the Tailscale address whenever it is present. Call once from setup.
pub fn start(app: AppHandle) -> Shared {
    kynthos_apollo::credentials::clear_retired_relay_entries();
    let lan_path = lan_config::default_path();
    // Identity first: a copied data folder clears the copied devices before they are loaded.
    let lan_cfg = lan_config::load_or_init_for_machine(
        &lan_path,
        &DeviceStore::default_path(),
        lan_config::read_machine_id,
    );
    let devices: DevicesHandle =
        Arc::new(Mutex::new(DeviceStore::load(DeviceStore::default_path())));
    let info = HostInfo {
        version: app.package_info().version.to_string(),
        host_name: identity::computer_name(),
        host_id: lan_cfg.host_id.clone(),
        port: lan_cfg.port,
    };
    let unlock = Arc::new(wake_unlock::engine::Engine::new(
        lan_cfg.host_id.clone(),
        Arc::new(wake_unlock::machine::ThisPc::start()),
        wake_unlock::store::Files::in_dir(lan_config::data_dir().join("remote")),
    ));
    let emitter: pair_state::Emitter = {
        let app = app.clone();
        Arc::new(move |event, payload| {
            let _ = app.emit(event, payload);
        })
    };
    let pair = PairState::new(
        devices.clone(),
        info,
        emitter,
        Arc::new(host_pair::ApolloHostPair::new(app.clone())),
    );

    let state = Arc::new_cyclic(|weak: &std::sync::Weak<RemoteState>| {
        let weak = weak.clone();
        let router: lan::RouterFactory = Arc::new(move || match weak.upgrade() {
            Some(s) => routes::router(s),
            None => axum::Router::new(),
        });
        RemoteState {
            events: events::EventHub::new(&app),
            tv: Arc::new(tv_channel::TvChannel::with_wall_file(
                tv_channel::default_wall_path(),
            )),
            devices,
            lan: lan::LanController::new(
                lan_path,
                lan_cfg,
                pair.clone(),
                router,
                lan::LanController::default_finder(),
                lan::LanOptions {
                    // The certificate is made the first time LAN mode is turned on.
                    tls: Some(Arc::new(|| {
                        let cert_path = lan_config::cert_path();
                        lan_tls::LanTls::load_or_create_with(
                            &cert_path,
                            &lan_tls::CredentialKeyStore,
                            Some(&lan_key_file::DpapiFileKeyStore::beside(&cert_path)),
                        )
                    })),
                    // A recreated adapter (the Mobile Hotspot) or a listener that stops
                    // answering is bound again.
                    stamps: Some(Arc::new(network::interface_stamps)),
                    probe: true,
                    ..lan::LanOptions::default()
                },
            ),
            pair,
            unlock,
            game_finds: Arc::new(game_finds::DiscoveryService::new()),
            app,
        }
    });

    local_hooks::listen(state.clone());
    hw_api::start();
    hw_api::listen(state.clone());
    lights::signals::listen(state.clone());
    playtime::recorder::spawn(state.clone());
    live::spawn(state.clone());
    activity::spawn(state.clone());

    // A device whose approved token was never fetched is withdrawn on a timer, not only when the
    // next request arrives (the contract says "after 3 minutes").
    let pair = state.pair.clone();
    tauri::async_runtime::spawn(async move {
        let mut ticker = tokio::time::interval(ORPHAN_SWEEP_EVERY);
        ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
        loop {
            ticker.tick().await;
            pair.sweep_orphans().await;
        }
    });

    let ip = std::net::IpAddr::V4(std::net::Ipv4Addr::LOCALHOST);
    let addr = SocketAddr::new(ip, REMOTE_PORT);
    let router = lan::with_standard_limits(routes::router(state.clone()));
    tauri::async_runtime::spawn(async move {
        // The port can be busy for a moment (a restart, another program): keep trying.
        let mut failures: u32 = 0;
        let listener = loop {
            match tokio::net::TcpListener::bind(addr).await {
                Ok(listener) => break listener,
                Err(e) => {
                    failures += 1;
                    // Again every 12 tries (about a minute) so a long outage stays visible.
                    if failures % LOCALHOST_LOG_EVERY == 1 {
                        error!(
                            "Kynthos remote API could not bind {addr}: {e} (retrying, \
                             {failures} failed tries so far)"
                        );
                    }
                    tokio::time::sleep(LOCALHOST_RETRY).await;
                }
            }
        };
        if failures > 0 {
            info!("Kynthos remote API bound {addr} after {failures} failed tries");
        }
        info!("Kynthos remote API listening on {addr}");
        serve::serve(listener, router, serve::ServeOptions::default()).await;
    });

    tailscale_watch::spawn(state.clone());
    game_finds::scan::spawn_schedule(state.clone());
    missing::spawn(state.clone());

    // LAN mode stays off unless lan.json says on.
    let lan = state.lan.clone();
    tauri::async_runtime::spawn(async move {
        lan.start_if_enabled().await;
    });

    let _ = RUNTIME.set(state.clone());
    state
}
