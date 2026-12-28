//! The Kynthos hub: the always-on part of Kynthos. It answers the phones and the TV for everything that
//! must work while the PC sleeps (the TV channel, the Family wall, updates) and wakes the PC.
//! Usage: `kynthos-hub --data <dir> [--print-admin-secret]`.

mod app;
#[cfg(test)]
mod app_tests;
mod config;
mod files;
mod pc;
mod relay;
#[cfg(test)]
mod relay_tests;
mod store;
mod tls;

use app::{Failures, HubState};
use config::HubConfig;
use kynthos_hub_core::tv_channel::TvChannel;
use std::net::{Ipv4Addr, SocketAddr};
use std::path::PathBuf;
use std::sync::Arc;
use store::HubDevices;

struct Args {
    data: PathBuf,
    print_secret: bool,
}

fn parse_args() -> Result<Args, String> {
    let mut data = None;
    let mut print_secret = false;
    let mut args = std::env::args().skip(1);
    while let Some(arg) = args.next() {
        match arg.as_str() {
            "--data" => data = Some(PathBuf::from(args.next().ok_or("--data needs a folder")?)),
            "--print-admin-secret" => print_secret = true,
            other => return Err(format!("unknown argument {other}")),
        }
    }
    Ok(Args {
        data: data.ok_or("usage: kynthos-hub --data <dir> [--print-admin-secret]")?,
        print_secret,
    })
}

async fn run() -> Result<(), String> {
    let args = parse_args()?;
    std::fs::create_dir_all(&args.data).map_err(|e| format!("data dir: {e}"))?;
    let config = HubConfig::load_or_init(&args.data)?;
    let (admin_secret, made) =
        files::load_or_create_admin_secret(&args.data).map_err(|e| format!("admin secret: {e}"))?;
    if args.print_secret {
        println!("{admin_secret}");
        return Ok(());
    }
    let tls = tls::HubTls::load_or_create(&args.data)?;
    let state = Arc::new(HubState {
        builds: config.builds_path(&args.data),
        tv: Arc::new(TvChannel::with_wall_file(args.data.join("wall.json"))),
        devices: tokio::sync::Mutex::new(HubDevices::load(args.data.join("devices.json"))),
        relay_devices: tokio::sync::Mutex::new(HubDevices::load(
            args.data.join("relay-devices.json"),
        )),
        invites: relay::Invites::default(),
        admin_secret,
        fingerprint: tls.fingerprint().to_string(),
        pc: pc::PcStatus::default(),
        pc_info: std::sync::Mutex::new(app::load_pc_info(&args.data.join("pc-info.json"))),
        pc_info_path: args.data.join("pc-info.json"),
        failures: Failures::default(),
        config,
    });
    let addr = SocketAddr::from((Ipv4Addr::UNSPECIFIED, state.config.port));
    let listener = tokio::net::TcpListener::bind(addr)
        .await
        .map_err(|e| format!("cannot listen on {addr}: {e}"))?;
    println!("Kynthos hub listening on https://{addr}/api/v1");
    println!("certificate sha256: {}", state.fingerprint);
    println!("data dir: {}", args.data.display());
    println!("paired devices: {}", state.devices.lock().await.len());
    if made {
        println!(
            "admin secret made: run with --print-admin-secret to read it (it is in {})",
            args.data.join("admin-secret").display()
        );
    }
    start_relay(&state).await;
    tls::serve_tls(listener, tls.acceptor(), app::router(state)).await;
    Ok(())
}

/// The away relay: plain HTTP on 127.0.0.1 only, for Tailscale Funnel to proxy to. A port that cannot be
/// bound is logged and the rest of the hub carries on.
async fn start_relay(state: &app::Shared) {
    let port = state.config.relay_port;
    if port == 0 {
        println!("away relay: off (relay_port is 0)");
        return;
    }
    let addr = SocketAddr::from((Ipv4Addr::LOCALHOST, port));
    match tokio::net::TcpListener::bind(addr).await {
        Ok(listener) => {
            println!("away relay listening on http://{addr}/relay/v1 (127.0.0.1 only)");
            match state.config.public_relay_url() {
                Some(url) => println!("away relay public address: {url}"),
                None => {
                    println!("away relay public address: not set (relay_public_url in hub.json)")
                }
            }
            tokio::spawn(relay::serve(listener, relay::router(state.clone())));
        }
        Err(e) => eprintln!("away relay: cannot listen on {addr}: {e}"),
    }
}

#[tokio::main]
async fn main() {
    if let Err(e) = run().await {
        eprintln!("kynthos-hub: {e}");
        std::process::exit(1);
    }
}
