//! Brings "the tile changed" from the background thread to the thread of LogonUI.
//!
//! LogonUI's own object must not be called any more after `UnAdvise`, not even by a call that was already on its way.
//! So the background thread never holds it. It calls this small object of ours, which belongs to LogonUI's thread. COM
//! runs that call on LogonUI's thread, the same one that runs `UnAdvise`. The two can therefore never overlap: either
//! the call comes first, or it finds the relay retired and does nothing.
//!
//! This needs a single-threaded apartment, which `ThreadingModel = Apartment` asks for. [`Relay::new`] checks it.

use std::cell::RefCell;

use windows::Win32::Foundation::E_UNEXPECTED;
use windows::Win32::System::Com::{
    APTTYPE, APTTYPE_MAINSTA, APTTYPE_STA, APTTYPEQUALIFIER, CoGetApartmentType,
};
use windows::Win32::UI::Shell::{ICredentialProviderEvents, ICredentialProviderEvents_Impl};
use windows::core::{Error, Result, implement};

use crate::guard;

/// Not agile, so COM never runs it on another thread.
#[implement(ICredentialProviderEvents, Agile = false)]
pub struct Relay {
    target: RefCell<Option<(ICredentialProviderEvents, usize)>>,
}

impl Relay {
    /// Fails outside a single-threaded apartment, because nothing would keep the calls apart there.
    pub fn new(events: ICredentialProviderEvents, context: usize) -> Result<Relay> {
        let (mut kind, mut detail) = (APTTYPE::default(), APTTYPEQUALIFIER::default());
        // SAFETY: both out pointers are valid.
        unsafe { CoGetApartmentType(&mut kind, &mut detail) }?;
        if !matches!(kind, APTTYPE_STA | APTTYPE_MAINSTA) {
            return Err(Error::from_hresult(E_UNEXPECTED));
        }
        Ok(Relay {
            target: RefCell::new(Some((events, context))),
        })
    }

    /// From now on nothing reaches LogonUI any more. Gives its object back on its own thread.
    pub fn retire(&self) {
        let target = self.target.try_borrow_mut().ok().and_then(|mut t| t.take());
        drop(target);
    }
}

impl ICredentialProviderEvents_Impl for Relay_Impl {
    fn CredentialsChanged(&self, _context: usize) -> Result<()> {
        guard(|| {
            // Copied out first: LogonUI may call back into this DLL, even `UnAdvise`, before this call returns.
            let target = self.target.try_borrow().ok().and_then(|t| t.clone());
            match target {
                // SAFETY: a plain COM call on LogonUI's own thread, between `Advise` and `UnAdvise`.
                Some((events, context)) => unsafe { events.CredentialsChanged(context) },
                None => Ok(()),
            }
        })
    }
}
