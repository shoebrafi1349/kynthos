//! The real PC, asked through the sign-in part.

use crate::rules::Pc;
use kynthos_signin_core::{client, sys};
use std::net::{Ipv4Addr, SocketAddr, TcpStream};
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

/// After a restart Windows can sign the owner in by itself, before this service hears about it. Kynthos needs a few
/// seconds more to show up, so until then the honest answer is "cannot say yet".
const SETTLE: Duration = Duration::from_secs(30);
const KYNTHOS_ANSWERS_WITHIN: Duration = Duration::from_millis(200);

/// What is known about the first sign-in. Windows lets few accounts ask who is signed in, and the account of this
/// service is not one of them, so there are two more signs: the sign-in message every service may get, and Kynthos itself.
pub struct ThisPc {
    signed_in: Arc<AtomicBool>,
    /// Set only when the service started together with the PC.
    settled_at: Option<Instant>,
    port: u16,
}

impl ThisPc {
    /// `signed_in` is set by the service when Windows reports a sign-in. `with_the_pc`: it started with the PC, so it
    /// would have heard of one.
    pub fn new(signed_in: Arc<AtomicBool>, with_the_pc: bool, port: u16) -> ThisPc {
        ThisPc {
            signed_in,
            settled_at: with_the_pc.then(|| Instant::now() + SETTLE),
            port,
        }
    }

    /// Kynthos listens here only after a sign-in, and this service never does.
    fn kynthos_runs(&self) -> bool {
        let at = SocketAddr::from((Ipv4Addr::LOCALHOST, self.port));
        TcpStream::connect_timeout(&at, KYNTHOS_ANSWERS_WITHIN).is_ok()
    }

    fn look(&self, windows: Option<bool>, now: Instant) -> Option<bool> {
        // Once somebody has signed in, this service is done until the next start.
        if self.signed_in.load(Ordering::SeqCst) {
            return Some(true);
        }
        if windows == Some(true) || self.kynthos_runs() {
            self.signed_in.store(true, Ordering::SeqCst);
            return Some(true);
        }
        // The sign-in part asks Windows again, with full rights, before it takes a pass.
        windows.or_else(|| {
            self.settled_at
                .is_some_and(|settled| now >= settled)
                .then_some(false)
        })
    }
}

impl Pc for ThisPc {
    fn somebody_signed_in(&self) -> Option<bool> {
        let windows = sys::console_session().and_then(sys::somebody_signed_in);
        self.look(windows, Instant::now())
    }

    fn needs_new_password(&self) -> bool {
        client::status().needs_new_password
    }

    fn last_result(&self) -> (Option<String>, Option<u64>) {
        let status = client::status();
        (status.last_result, status.last_result_at_unix_ms)
    }

    fn send_pass(&self) -> Result<(), String> {
        client::send_first_pass().map_err(|error| error.to_string())
    }

    fn wait(&self, time: Duration) {
        std::thread::sleep(time);
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;
    use std::net::TcpListener;

    /// A port nobody listens on.
    fn quiet_port() -> u16 {
        let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
        listener.local_addr().unwrap().port()
    }

    fn pc(with_the_pc: bool, port: u16) -> ThisPc {
        ThisPc::new(Arc::new(AtomicBool::new(false)), with_the_pc, port)
    }

    #[test]
    fn a_silent_windows_means_nobody_only_after_a_while() {
        let pc = pc(true, quiet_port());
        let now = Instant::now();
        assert_eq!(pc.look(None, now), None);
        assert_eq!(pc.look(None, now + SETTLE), Some(false));
    }

    #[test]
    fn a_service_started_later_never_claims_that_nobody_is_there() {
        let pc = pc(false, quiet_port());
        assert_eq!(pc.look(None, Instant::now() + SETTLE * 10), None);
    }

    #[test]
    fn the_message_from_windows_ends_the_wait() {
        let pc = pc(true, quiet_port());
        pc.signed_in.store(true, Ordering::SeqCst);
        assert_eq!(pc.look(None, Instant::now()), Some(true));
        assert_eq!(pc.look(Some(false), Instant::now()), Some(true));
    }

    #[test]
    fn a_running_kynthos_means_somebody_signed_in_and_it_stays_so() {
        let kynthos = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
        for with_the_pc in [true, false] {
            let pc = pc(with_the_pc, kynthos.local_addr().unwrap().port());
            assert_eq!(pc.look(None, Instant::now()), Some(true));
            assert!(pc.signed_in.load(Ordering::SeqCst));
        }
    }

    #[test]
    fn a_clear_answer_from_windows_counts() {
        let pc = pc(true, quiet_port());
        assert_eq!(pc.look(Some(false), Instant::now()), Some(false));
        assert_eq!(pc.look(Some(true), Instant::now()), Some(true));
    }
}
