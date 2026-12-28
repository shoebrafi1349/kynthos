//! Watches for Tailscale IP changes and binds the remote API.

use crate::REMOTE_PORT;
use crate::Shared;
use crate::network;
use crate::routes;
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use tokio::task::JoinHandle;
use tokio::time::{Duration, MissedTickBehavior, interval};
use tracing::{error, info};

#[derive(Debug, PartialEq, Eq, Clone, Copy)]
pub enum Action {
    Keep,
    Bind(Ipv4Addr),
    Rebind { old: Ipv4Addr, new: Ipv4Addr },
    Unbind(Ipv4Addr),
}

/// Computes the action to take based on the currently bound IP and the found IP.
pub fn plan(bound: Option<Ipv4Addr>, found: Option<Ipv4Addr>) -> Action {
    match (bound, found) {
        (None, None) => Action::Keep,
        (None, Some(n)) => Action::Bind(n),
        (Some(o), None) => Action::Unbind(o),
        (Some(o), Some(n)) => {
            if o == n {
                Action::Keep
            } else {
                Action::Rebind { old: o, new: n }
            }
        }
    }
}

/// Spawns the watch loop in the background.
pub fn spawn(state: Shared) {
    tauri::async_runtime::spawn(async move {
        let mut ticker = interval(Duration::from_secs(5));
        ticker.set_missed_tick_behavior(MissedTickBehavior::Delay);

        let mut bound: Option<(Ipv4Addr, JoinHandle<()>)> = None;
        let mut last_failed: Option<Ipv4Addr> = None;
        let mut read_failed = false;

        loop {
            ticker.tick().await;

            if let Some((_, handle)) = &bound
                && handle.is_finished()
            {
                bound = None;
            }

            let found = match network::tailscale_ipv4_checked() {
                Ok(found) => {
                    read_failed = false;
                    found
                }
                Err(e) => {
                    // A failed read says nothing about Tailscale: keep the listener as it is.
                    if !read_failed {
                        error!("Kynthos could not read the network adapters: {e}");
                        read_failed = true;
                    }
                    bound.as_ref().map(|(ip, _)| *ip)
                }
            };
            let action = plan(bound.as_ref().map(|(ip, _)| *ip), found);

            if let Action::Unbind(old) | Action::Rebind { old, .. } = action
                && let Some((_, handle)) = bound.take()
            {
                handle.abort();
                // Wait for the task to drop its listener so the rebind sees a free port.
                let _ = handle.await;
                info!("Kynthos remote API stopped listening on {old}:{REMOTE_PORT}");
            }

            if let Action::Bind(new) | Action::Rebind { new, .. } = action {
                let addr = SocketAddr::new(IpAddr::V4(new), REMOTE_PORT);
                let router = crate::lan::with_standard_limits(routes::router(state.clone()));
                match tokio::net::TcpListener::bind(addr).await {
                    Ok(listener) => {
                        info!("Kynthos remote API listening on {addr}");
                        let options = crate::serve::ServeOptions {
                            tls: None,
                            peer_ok: Some(network::is_tailnet_peer),
                        };
                        let handle = tokio::spawn(crate::serve::serve(listener, router, options));
                        bound = Some((new, handle));
                        last_failed = None;
                    }
                    Err(e) => {
                        if last_failed != Some(new) {
                            error!("Kynthos remote API could not bind {addr}: {e}");
                            last_failed = Some(new);
                        }
                    }
                }
            }

            if found.is_none() {
                last_failed = None;
            }
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_plan() {
        let ip1 = Ipv4Addr::new(100, 64, 0, 1);
        let ip2 = Ipv4Addr::new(100, 64, 0, 2);

        assert_eq!(plan(None, None), Action::Keep);
        assert_eq!(plan(None, Some(ip1)), Action::Bind(ip1));
        assert_eq!(plan(Some(ip1), None), Action::Unbind(ip1));
        assert_eq!(plan(Some(ip1), Some(ip1)), Action::Keep);
        assert_eq!(
            plan(Some(ip1), Some(ip2)),
            Action::Rebind { old: ip1, new: ip2 }
        );
    }
}
