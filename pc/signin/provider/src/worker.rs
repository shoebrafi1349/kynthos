//! The background thread: serves the pipe, lets passes run out, and tells LogonUI when the tile comes or goes.

use std::panic::{AssertUnwindSafe, catch_unwind};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use kynthos_signin_core::config::Config;
use kynthos_signin_core::gate::{Gate, Opening};
use kynthos_signin_core::pass::{Refusal, parse};
use kynthos_signin_core::pipe::{Server, Step, check_peer};
use kynthos_signin_core::sys::Event;
use windows::Win32::System::Com::{COINIT_MULTITHREADED, CoInitializeEx, CoUninitialize};
use windows::Win32::UI::Shell::ICredentialProviderEvents;
use windows::core::AgileReference;

use crate::host::Host;
use crate::lock;

/// Pause after a pipe problem, for example when the last sign-in screen has not let go of the name yet.
const PAUSE_MS: u64 = 300;

pub struct Worker {
    pub host: Arc<dyn Host>,
    pub gate: &'static Mutex<Gate>,
    pub opening: Opening,
    pub config: Config,
    /// False when LogonUI told us its users and ours is not one of them.
    pub on_screen: Arc<AtomicBool>,
    /// Our own relay, not LogonUI's object. See [`crate::relay`].
    pub relay: AgileReference<ICredentialProviderEvents>,
    pub stop: Arc<Event>,
    pub poke: Arc<Event>,
}

impl Worker {
    /// Starts the thread and does not wait for it.
    pub fn start(self) -> std::io::Result<()> {
        std::thread::Builder::new()
            .name("kynthos-signin".to_owned())
            .spawn(move || {
                // SAFETY: matched by CoUninitialize below when it worked.
                let com = unsafe { CoInitializeEx(None, COINIT_MULTITHREADED) };
                let _ = catch_unwind(AssertUnwindSafe(|| self.run()));
                if let Ok(mut gate) = self.gate.lock() {
                    gate.close(self.opening);
                }
                // COM objects go before COM itself.
                drop(self);
                if com.is_ok() {
                    // SAFETY: matches the call above, on the same thread.
                    unsafe { CoUninitialize() };
                }
            })
            .map(drop)
    }

    fn run(&self) -> Option<()> {
        let session = self.host.session().ok()?;
        let name = self.host.pipe_name(session);
        let rules = self.host.pipe_rules(&self.config);
        let mut server = None;
        loop {
            if server.is_none() {
                server = Server::create(&name, &rules).ok();
            }
            let Some(open) = &server else {
                if self.pause() {
                    return None;
                }
                self.pass_ran_out()?;
                continue;
            };
            let left = lock(self.gate)
                .ok()?
                .time_left(self.opening, self.host.now().tick);
            let step = open.next(
                &self.stop,
                &self.poke,
                left.map(Duration::from_millis),
                &|peer| {
                    check_peer(&self.config, session, peer, || {
                        self.host.nobody_signed_in(session)
                    })
                },
                &mut |line| self.decide(line),
            );
            match step {
                Ok(Step::Stopped) => return None,
                Ok(Step::Answered { accepted: true } | Step::Poked) => self.tile_changed(),
                Ok(Step::Answered { accepted: false } | Step::TimedOut) => {}
                Err(_) => {
                    server = None;
                    // Not at once again, or an error that stays would keep a processor busy.
                    if self.pause() {
                        return None;
                    }
                }
            }
            self.pass_ran_out()?;
        }
    }

    /// True when it is time to end.
    fn pause(&self) -> bool {
        self.stop.wait(Duration::from_millis(PAUSE_MS))
    }

    fn tile_changed(&self) {
        if let Ok(relay) = self.relay.resolve() {
            // SAFETY: a plain COM call. The relay knows the real context and ignores this one.
            let _ = unsafe { relay.CredentialsChanged(0) };
        }
    }

    fn pass_ran_out(&self) -> Option<()> {
        // The lock is let go before LogonUI is called: its answer may come back into this DLL.
        let over = lock(self.gate)
            .ok()?
            .expire(self.opening, self.host.now().tick);
        if over {
            self.tile_changed();
        }
        Some(())
    }

    fn decide(&self, line: &[u8]) -> Result<(), Refusal> {
        let pass = parse(line)?;
        if !self.on_screen.load(Ordering::SeqCst) {
            return Err(Refusal::NotOnScreen);
        }
        match self.host.password_rejected() {
            Ok(false) => {}
            Ok(true) => return Err(Refusal::PasswordRejected),
            Err(_) => return Err(Refusal::Internal),
        }
        let attempts = self.host.attempts().map_err(|_| Refusal::Internal)?;
        if attempts.one_more(self.host.now().wall).is_none() {
            return Err(Refusal::TooManyTries);
        }
        // Looked up now, so Kynthos hears about a problem. The password is read again, and only then kept, when
        // Windows asks for it.
        self.host
            .account(&self.config.user)
            .map_err(|_| Refusal::WrongUser)?;
        match self.host.password() {
            Ok(Some(_)) => {}
            Ok(None) => return Err(Refusal::PasswordMissing),
            Err(_) => return Err(Refusal::Internal),
        }
        self.gate.lock().map_err(|_| Refusal::Internal)?.accept(
            self.opening,
            &pass,
            self.host.now(),
        )
    }
}
