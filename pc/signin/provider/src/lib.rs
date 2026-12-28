//! `kynthos_signin.dll`: the tile "Kynthos" on the Windows sign-in screen.
//!
//! It only ever adds a tile, and only while it holds a valid one-time pass. The PIN and password tiles are never
//! touched. LogonUI calls the functions in this file and in [`provider`] and [`credential`]. All of them catch
//! panics, and none of them waits for another thread.

// The windows crate gives the COM methods as safe functions with raw pointers. Each one checks for null, and COM
// promises the rest.
#![allow(clippy::not_unsafe_ptr_arg_deref)]

#[cfg(not(any(target_feature = "crt-static", debug_assertions)))]
compile_error!("run cargo from pc/signin, so .cargo/config.toml builds the C runtime in");

pub mod credential;
pub mod factory;
pub mod host;
pub mod pack;
pub mod provider;
mod relay;
mod worker;

use std::panic::{AssertUnwindSafe, catch_unwind};
use std::sync::{Mutex, MutexGuard};

use kynthos_signin_core::gate::Gate;
use windows::Win32::Foundation::{E_UNEXPECTED, S_FALSE};
use windows::core::{Error, Result};
use windows_core::{GUID, HRESULT};

/// The gate of this LogonUI process. It outlives every provider, so used passes and failed tries are remembered.
pub static GATE: Mutex<Gate> = Mutex::new(Gate::new());

/// A thread that panicked while it held the lock leaves unclear state behind, so then nothing is offered.
pub(crate) fn lock<T>(mutex: &Mutex<T>) -> Result<MutexGuard<'_, T>> {
    mutex.lock().map_err(|_| Error::from_hresult(E_UNEXPECTED))
}

/// Turns a panic into an error code. A panic must never reach LogonUI.
pub(crate) fn guard<T>(work: impl FnOnce() -> Result<T>) -> Result<T> {
    catch_unwind(AssertUnwindSafe(work)).unwrap_or_else(|_| Err(Error::from_hresult(E_UNEXPECTED)))
}

/// COM asks here for the class factory.
///
/// # Safety
/// Called by COM with pointers that are valid or null.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn DllGetClassObject(
    class: *const GUID,
    interface: *const GUID,
    object: *mut *mut std::ffi::c_void,
) -> HRESULT {
    // SAFETY: COM promises valid pointers, and `get_class_object` checks for null.
    match guard(|| unsafe { factory::get_class_object(class, interface, object) }) {
        Ok(()) => HRESULT(0),
        Err(error) => error.code(),
    }
}

/// Our worker thread may still run when LogonUI is done with us, so the DLL stays loaded until LogonUI ends.
#[unsafe(no_mangle)]
pub extern "system" fn DllCanUnloadNow() -> HRESULT {
    S_FALSE
}
