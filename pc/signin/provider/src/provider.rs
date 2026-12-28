//! ICredentialProvider: tells LogonUI how many tiles there are. Zero, unless a valid pass is held.

use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};

use kynthos_signin_core::config::Config;
use kynthos_signin_core::gate::{Gate, Opening};
use kynthos_signin_core::ident::Sid;
use kynthos_signin_core::sys::Event;
use windows::Win32::Foundation::{E_INVALIDARG, E_NOTIMPL, E_POINTER};
use windows::Win32::Security::Authentication::Identity::{
    KERB_LOGON_SUBMIT_TYPE, KerbInteractiveLogon, KerbWorkstationUnlockLogon,
};
use windows::Win32::UI::Shell::{
    CPUS_LOGON, CPUS_UNLOCK_WORKSTATION, CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION,
    CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR, CREDENTIAL_PROVIDER_NO_DEFAULT,
    CREDENTIAL_PROVIDER_USAGE_SCENARIO, ICredentialProvider, ICredentialProvider_Impl,
    ICredentialProviderCredential, ICredentialProviderCredential2, ICredentialProviderEvents,
    ICredentialProviderSetUserArray, ICredentialProviderSetUserArray_Impl,
    ICredentialProviderUserArray,
};
use windows::core::{AgileReference, BOOL, ComObject, Error, Interface, Ref, Result, implement};

use crate::credential::{Credential, FIELDS, com_text, describe_field};
use crate::host::Host;
use crate::relay::Relay;
use crate::worker::Worker;
use crate::{guard, lock};

/// Set between `Advise` and `UnAdvise`.
struct Live {
    opening: Opening,
    stop: Arc<Event>,
    poke: Arc<Event>,
    relay: ComObject<Relay>,
}

struct Scenario {
    kind: KERB_LOGON_SUBMIT_TYPE,
    config: Option<Config>,
}

/// Not agile: all calls come on the one thread COM made it for.
#[implement(ICredentialProvider, ICredentialProviderSetUserArray, Agile = false)]
pub struct Provider {
    host: Arc<dyn Host>,
    gate: &'static Mutex<Gate>,
    scenario: Mutex<Option<Scenario>>,
    live: Mutex<Option<Live>>,
    on_screen: Arc<AtomicBool>,
}

impl Provider {
    pub fn new(host: Arc<dyn Host>, gate: &'static Mutex<Gate>) -> Provider {
        Provider {
            host,
            gate,
            scenario: Mutex::new(None),
            live: Mutex::new(None),
            on_screen: Arc::new(AtomicBool::new(true)),
        }
    }

    /// Tells the worker to end and wipes the pass. Waits for nothing.
    fn shut(&self) -> Result<()> {
        // Taken out first, so that no lock is held while LogonUI's object is let go.
        let live = lock(&self.live)?.take();
        if let Some(live) = live {
            live.relay.retire();
            live.stop.signal();
            lock(self.gate)?.close(live.opening);
        }
        Ok(())
    }

    fn start(&self, events: &ICredentialProviderEvents, context: usize) -> Result<()> {
        self.shut()?;
        let Some(config) = lock(&self.scenario)?
            .as_ref()
            .and_then(|s| s.config.clone())
        else {
            // Not set up, or set up badly: stay quiet and offer nothing.
            return Ok(());
        };
        let relay = ComObject::new(Relay::new(events.clone(), context)?);
        let for_worker = AgileReference::new(&relay.to_interface::<ICredentialProviderEvents>())?;
        let stop = Arc::new(Event::latch()?);
        let poke = Arc::new(Event::pulse()?);
        let opening = lock(self.gate)?.open();
        *lock(&self.live)? = Some(Live {
            opening,
            stop: stop.clone(),
            poke: poke.clone(),
            relay,
        });
        let worker = Worker {
            host: self.host.clone(),
            gate: self.gate,
            opening,
            config,
            on_screen: self.on_screen.clone(),
            relay: for_worker,
            stop,
            poke,
        };
        Ok(worker.start()?)
    }

    fn has_tile(&self) -> Result<bool> {
        let Some(opening) = lock(&self.live)?.as_ref().map(|live| live.opening) else {
            return Ok(false);
        };
        let tick = self.host.now().tick;
        Ok(self.on_screen.load(Ordering::SeqCst) && lock(self.gate)?.is_ready(opening, tick))
    }
}

impl Drop for Provider {
    fn drop(&mut self) {
        // LogonUI should have called UnAdvise. If not, the worker must still end.
        let _ = guard(|| self.shut());
    }
}

impl ICredentialProvider_Impl for Provider_Impl {
    fn SetUsageScenario(
        &self,
        scenario: CREDENTIAL_PROVIDER_USAGE_SCENARIO,
        _flags: u32,
    ) -> Result<()> {
        guard(|| {
            let kind = match scenario {
                CPUS_LOGON => KerbInteractiveLogon,
                CPUS_UNLOCK_WORKSTATION => KerbWorkstationUnlockLogon,
                _ => return Err(Error::from_hresult(E_NOTIMPL)),
            };
            *lock(&self.scenario)? = Some(Scenario {
                kind,
                config: self.host.config(),
            });
            Ok(())
        })
    }

    fn SetSerialization(
        &self,
        _: *const CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION,
    ) -> Result<()> {
        Err(Error::from_hresult(E_NOTIMPL))
    }

    fn Advise(&self, events: Ref<ICredentialProviderEvents>, context: usize) -> Result<()> {
        guard(|| self.start(events.ok()?, context))
    }

    fn UnAdvise(&self) -> Result<()> {
        guard(|| self.shut())
    }

    fn GetFieldDescriptorCount(&self) -> Result<u32> {
        Ok(FIELDS.len() as u32)
    }

    fn GetFieldDescriptorAt(
        &self,
        index: u32,
    ) -> Result<*mut CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR> {
        guard(|| describe_field(index))
    }

    fn GetCredentialCount(
        &self,
        count: *mut u32,
        default: *mut u32,
        auto: *mut BOOL,
    ) -> Result<()> {
        if count.is_null() || default.is_null() || auto.is_null() {
            return Err(Error::from_hresult(E_POINTER));
        }
        // Any problem means no tile, never an error LogonUI has to deal with.
        let ready = guard(|| self.has_tile()).unwrap_or(false);
        // SAFETY: checked for null above, and COM promises that such pointers are valid.
        unsafe {
            *count = u32::from(ready);
            *default = if ready {
                0
            } else {
                CREDENTIAL_PROVIDER_NO_DEFAULT
            };
            *auto = ready.into();
        }
        Ok(())
    }

    fn GetCredentialAt(&self, index: u32) -> Result<ICredentialProviderCredential> {
        guard(|| {
            if index != 0 || !self.has_tile()? {
                return Err(Error::from_hresult(E_INVALIDARG));
            }
            let live = lock(&self.live)?;
            let scenario = lock(&self.scenario)?;
            let (Some(live), Some(scenario)) = (live.as_ref(), scenario.as_ref()) else {
                return Err(Error::from_hresult(E_INVALIDARG));
            };
            let Some(config) = &scenario.config else {
                return Err(Error::from_hresult(E_INVALIDARG));
            };
            let credential: ICredentialProviderCredential2 = Credential {
                host: self.host.clone(),
                gate: self.gate,
                opening: live.opening,
                poke: live.poke.clone(),
                kind: scenario.kind,
                user: config.user.clone(),
            }
            .into();
            credential.cast()
        })
    }
}

impl ICredentialProviderSetUserArray_Impl for Provider_Impl {
    /// LogonUI says which users it shows. Without ours there is nothing to offer.
    fn SetUserArray(&self, users: Ref<ICredentialProviderUserArray>) -> Result<()> {
        guard(|| {
            let config = lock(&self.scenario)?
                .as_ref()
                .and_then(|s| s.config.clone());
            let (Some(users), Some(config)) = (users.as_ref(), config) else {
                return Ok(());
            };
            // Until the list is read, say no.
            self.on_screen.store(false, Ordering::SeqCst);
            // SAFETY: plain COM calls on an object LogonUI gave us. Each SID text is ours to free.
            let found = unsafe {
                (0..users.GetCount()?).any(|i| {
                    users
                        .GetAt(i)
                        .and_then(|user| user.GetSid())
                        .ok()
                        .and_then(|sid| com_text(sid))
                        .and_then(|sid| Sid::parse(&sid))
                        .is_some_and(|sid| sid == config.user)
                })
            };
            self.on_screen.store(found, Ordering::SeqCst);
            Ok(())
        })
    }
}
