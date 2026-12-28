//! The COM class factory.

use std::ffi::c_void;
use std::sync::Arc;

use kynthos_signin_core::names::CLSID;
use windows::Win32::Foundation::{
    CLASS_E_CLASSNOTAVAILABLE, CLASS_E_NOAGGREGATION, E_POINTER, HMODULE,
};
use windows::Win32::System::Com::{IClassFactory, IClassFactory_Impl};
use windows::Win32::System::LibraryLoader::{
    GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS, GET_MODULE_HANDLE_EX_FLAG_PIN, GetModuleHandleExW,
};
use windows::Win32::UI::Shell::ICredentialProvider;
use windows::core::{BOOL, Error, GUID, IUnknown, Interface, PCWSTR, Ref, Result, implement};

use crate::host::Windows;
use crate::provider::Provider;
use crate::{GATE, guard};

/// # Safety
/// The pointers must be valid or null.
pub(crate) unsafe fn get_class_object(
    class: *const GUID,
    interface: *const GUID,
    object: *mut *mut c_void,
) -> Result<()> {
    if class.is_null() || interface.is_null() || object.is_null() {
        return Err(Error::from_hresult(E_POINTER));
    }
    // SAFETY: not null, and the caller promises that such pointers are valid.
    unsafe {
        *object = std::ptr::null_mut();
        if *class != CLSID {
            return Err(Error::from_hresult(CLASS_E_CLASSNOTAVAILABLE));
        }
        pin()?;
        let factory: IClassFactory = Factory.into();
        factory.query(interface, object).ok()
    }
}

/// Keeps this DLL loaded until the process ends. LogonUI ends after each sign-in.
fn pin() -> Result<()> {
    static HERE: u8 = 0;
    let mut module = HMODULE::default();
    // SAFETY: with this flag the "name" is any address inside our own module, and the out pointer is valid.
    unsafe {
        GetModuleHandleExW(
            GET_MODULE_HANDLE_EX_FLAG_PIN | GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS,
            PCWSTR((&raw const HERE).cast()),
            &mut module,
        )
    }
}

#[implement(IClassFactory)]
struct Factory;

impl IClassFactory_Impl for Factory_Impl {
    fn CreateInstance(
        &self,
        outer: Ref<IUnknown>,
        interface: *const GUID,
        object: *mut *mut c_void,
    ) -> Result<()> {
        guard(|| {
            if interface.is_null() || object.is_null() {
                return Err(Error::from_hresult(E_POINTER));
            }
            // SAFETY: not null, and COM promises that such pointers are valid.
            unsafe { *object = std::ptr::null_mut() };
            if !outer.is_null() {
                return Err(Error::from_hresult(CLASS_E_NOAGGREGATION));
            }
            let provider: ICredentialProvider = Provider::new(Arc::new(Windows), &GATE).into();
            // SAFETY: both pointers were checked above.
            unsafe { provider.query(interface, object).ok() }
        })
    }

    fn LockServer(&self, _lock: BOOL) -> Result<()> {
        // The DLL stays loaded anyway.
        Ok(())
    }
}
