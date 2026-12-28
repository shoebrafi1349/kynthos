//! The local-only listener on 127.0.0.1: the steps a game runs before and after it plays. Every call
//! needs a key kept on this PC, and nothing outside this PC can reach the port.

use crate::Shared;
use axum::Router;
use tracing::{error, info};

pub const LOCAL_HOOK_PORT: u16 = 47112;

pub fn listen(state: Shared) {
    // The games' own before-and-after step is added after the request limits: the game waits for its
    // steps, which may take longer.
    let router: Router = crate::play::hook_router(state.clone());
    tauri::async_runtime::spawn(async move {
        let addr = std::net::SocketAddr::from(([127, 0, 0, 1], LOCAL_HOOK_PORT));
        match tokio::net::TcpListener::bind(addr).await {
            Ok(listener) => {
                info!("Local hooks listening on {addr}");
                crate::serve::serve(listener, router, crate::serve::ServeOptions::default()).await;
            }
            Err(e) => error!("Local hooks could not bind {addr}: {e}"),
        }
    });
}
