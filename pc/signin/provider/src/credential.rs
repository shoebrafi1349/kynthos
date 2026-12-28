//! ICredentialProviderCredential2: the one tile. It has no input fields, it signs in by itself.

use std::ffi::c_void;
use std::sync::{Arc, Mutex};

use kynthos_signin_core::gate::{Gate, Opening};
use kynthos_signin_core::ident::Sid;
use kynthos_signin_core::names::CLSID;
use kynthos_signin_core::outcome::{Outcome, classify};
use kynthos_signin_core::sys::{Event, wide};
use windows::Win32::Foundation::{
    E_FAIL, E_INVALIDARG, E_NOTIMPL, E_OUTOFMEMORY, E_POINTER, NTSTATUS,
};
use windows::Win32::Graphics::Gdi::HBITMAP;
use windows::Win32::Security::Authentication::Identity::KERB_LOGON_SUBMIT_TYPE;
use windows::Win32::System::Com::{CoTaskMemAlloc, CoTaskMemFree};
use windows::Win32::UI::Shell::{
    CPFG_CREDENTIAL_PROVIDER_LABEL, CPFIS_NONE, CPFS_DISPLAY_IN_BOTH,
    CPFS_DISPLAY_IN_SELECTED_TILE, CPFS_HIDDEN, CPFT_LARGE_TEXT, CPFT_SMALL_TEXT,
    CPFT_SUBMIT_BUTTON, CPGSR_NO_CREDENTIAL_NOT_FINISHED, CPGSR_RETURN_CREDENTIAL_FINISHED,
    CPSI_ERROR, CPSI_NONE, CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION,
    CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR, CREDENTIAL_PROVIDER_FIELD_INTERACTIVE_STATE,
    CREDENTIAL_PROVIDER_FIELD_STATE, CREDENTIAL_PROVIDER_FIELD_TYPE,
    CREDENTIAL_PROVIDER_GET_SERIALIZATION_RESPONSE, CREDENTIAL_PROVIDER_STATUS_ICON,
    ICredentialProviderCredential_Impl, ICredentialProviderCredential2,
    ICredentialProviderCredential2_Impl, ICredentialProviderCredentialEvents,
};
use windows::core::{BOOL, Error, GUID, PCWSTR, PWSTR, Ref, Result, implement};

use crate::host::Host;
use crate::pack::pack;
use crate::{guard, lock};

pub struct Field {
    kind: CREDENTIAL_PROVIDER_FIELD_TYPE,
    group: GUID,
    label: &'static str,
    text: &'static str,
    state: CREDENTIAL_PROVIDER_FIELD_STATE,
}

const TITLE_FIELD: u32 = 1;
const BUTTON_FIELD: u32 = 3;

/// The same order as in Microsoft's sample: a hidden name for the "Sign-in options" row, title, text, button.
pub static FIELDS: [Field; 4] = [
    Field {
        kind: CPFT_SMALL_TEXT,
        group: CPFG_CREDENTIAL_PROVIDER_LABEL,
        label: "Name",
        text: "Kynthos",
        state: CPFS_HIDDEN,
    },
    Field {
        kind: CPFT_LARGE_TEXT,
        group: GUID::zeroed(),
        label: "Title",
        text: "Kynthos",
        state: CPFS_DISPLAY_IN_BOTH,
    },
    Field {
        kind: CPFT_SMALL_TEXT,
        group: GUID::zeroed(),
        label: "Text",
        text: "Unlocking from your phone",
        state: CPFS_DISPLAY_IN_SELECTED_TILE,
    },
    Field {
        kind: CPFT_SUBMIT_BUTTON,
        group: GUID::zeroed(),
        label: "Unlock",
        text: "Unlock",
        state: CPFS_DISPLAY_IN_SELECTED_TILE,
    },
];

const FAILED_TEXT: &str = "Kynthos could not sign you in. Use your PIN or password.";

fn invalid() -> Error {
    Error::from_hresult(E_INVALIDARG)
}

fn field(index: u32) -> Result<&'static Field> {
    FIELDS.get(index as usize).ok_or_else(invalid)
}

/// Copies bytes into memory that LogonUI frees.
fn give(bytes: &[u8]) -> Result<*mut u8> {
    // SAFETY: the new block is exactly as long as the bytes copied into it, and is checked for null.
    unsafe {
        let block = CoTaskMemAlloc(bytes.len()).cast::<u8>();
        if block.is_null() {
            return Err(Error::from_hresult(E_OUTOFMEMORY));
        }
        std::ptr::copy_nonoverlapping(bytes.as_ptr(), block, bytes.len());
        Ok(block)
    }
}

/// Copies text into memory that LogonUI frees.
fn give_text(text: &str) -> Result<PWSTR> {
    let bytes: Vec<u8> = wide(text).into_iter().flat_map(u16::to_le_bytes).collect();
    Ok(PWSTR(give(&bytes)?.cast()))
}

/// Reads text COM gave us and frees it.
///
/// # Safety
/// `text` must be null, or text that ends in a zero and was made with CoTaskMemAlloc. It is gone afterwards.
pub unsafe fn com_text(text: PWSTR) -> Option<String> {
    if text.is_null() {
        return None;
    }
    // SAFETY: the caller promises valid text that we may free.
    unsafe {
        let copy = PCWSTR(text.0).to_string().ok();
        CoTaskMemFree(Some(text.0.cast::<c_void>().cast_const()));
        copy
    }
}

pub fn describe_field(index: u32) -> Result<*mut CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR> {
    let field = field(index)?;
    let label = give_text(field.label)?;
    // SAFETY: the block is made for exactly this structure and checked for null. CoTaskMemAlloc memory is aligned
    // for every normal type.
    unsafe {
        let block = CoTaskMemAlloc(size_of::<CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR>())
            .cast::<CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR>();
        if block.is_null() {
            CoTaskMemFree(Some(label.0.cast::<c_void>().cast_const()));
            return Err(Error::from_hresult(E_OUTOFMEMORY));
        }
        block.write(CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR {
            dwFieldID: index,
            cpft: field.kind,
            pszLabel: label,
            guidFieldType: field.group,
        });
        Ok(block)
    }
}

#[implement(ICredentialProviderCredential2, Agile = false)]
pub struct Credential {
    pub(crate) host: Arc<dyn Host>,
    pub(crate) gate: &'static Mutex<Gate>,
    pub(crate) opening: Opening,
    pub(crate) poke: Arc<Event>,
    pub(crate) kind: KERB_LOGON_SUBMIT_TYPE,
    pub(crate) user: Sid,
}

impl Credential {
    fn is_ready(&self) -> Result<bool> {
        let tick = self.host.now().tick;
        Ok(lock(self.gate)?.is_ready(self.opening, tick))
    }

    fn build(&self) -> Result<CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION> {
        let failed = || Error::from_hresult(E_FAIL);
        let package = self.host.sign_in_package()?;
        let account = self.host.account(&self.user)?;
        let password = self.host.password()?.ok_or_else(failed)?;
        let sealed = self.host.protect(&password)?;
        drop(password);
        let block = pack(self.kind, &account.domain, &account.name, &sealed).ok_or_else(failed)?;
        Ok(CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION {
            ulAuthenticationPackage: package,
            clsidCredentialProvider: CLSID,
            cbSerialization: block.len() as u32,
            // From here on the block belongs to LogonUI. The password in it is protected.
            rgbSerialization: self.hand_over(&block)?,
        })
    }

    /// Marks the try before the block leaves our hands. Without the mark nothing is handed over.
    fn hand_over(&self, block: &[u8]) -> Result<*mut u8> {
        let now = self.host.now().wall;
        let next = self.host.attempts()?.one_more(now);
        self.host
            .set_attempts(next.ok_or_else(|| Error::from_hresult(E_FAIL))?)?;
        give(block)
    }

    /// `None` when there is no pass to use, or when something is missing.
    fn use_pass(&self) -> Result<Option<CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION>> {
        let tick = self.host.now().tick;
        if !lock(self.gate)?.take(self.opening, tick) {
            return Ok(None);
        }
        let built = guard(|| self.build());
        if let Err(error) = &built {
            lock(self.gate)?.nothing_sent(self.opening);
            // Only a note for Kynthos: nothing was tried.
            let _ = self.host.note("not_sent", error.code().0);
            // The pass is gone, so the tile has to go too.
            self.poke.signal();
        }
        Ok(built.ok())
    }
}

impl ICredentialProviderCredential_Impl for Credential_Impl {
    fn Advise(&self, _events: Ref<ICredentialProviderCredentialEvents>) -> Result<()> {
        // The tile never changes while it is shown, so there is nothing to tell.
        Ok(())
    }

    fn UnAdvise(&self) -> Result<()> {
        Ok(())
    }

    fn SetSelected(&self) -> Result<BOOL> {
        Ok(guard(|| self.is_ready()).unwrap_or(false).into())
    }

    fn SetDeselected(&self) -> Result<()> {
        Ok(())
    }

    fn GetFieldState(
        &self,
        index: u32,
        state: *mut CREDENTIAL_PROVIDER_FIELD_STATE,
        interactive: *mut CREDENTIAL_PROVIDER_FIELD_INTERACTIVE_STATE,
    ) -> Result<()> {
        let field = field(index)?;
        if state.is_null() || interactive.is_null() {
            return Err(Error::from_hresult(E_POINTER));
        }
        // SAFETY: checked for null above, and COM promises that such pointers are valid.
        unsafe {
            *state = field.state;
            *interactive = CPFIS_NONE;
        }
        Ok(())
    }

    fn GetStringValue(&self, index: u32) -> Result<PWSTR> {
        guard(|| give_text(field(index)?.text))
    }

    fn GetBitmapValue(&self, _index: u32) -> Result<HBITMAP> {
        Err(Error::from_hresult(E_NOTIMPL))
    }

    fn GetCheckboxValue(&self, _: u32, _: *mut BOOL, _: *mut PWSTR) -> Result<()> {
        Err(Error::from_hresult(E_NOTIMPL))
    }

    /// The button sits next to the title.
    fn GetSubmitButtonValue(&self, index: u32) -> Result<u32> {
        if index == BUTTON_FIELD {
            Ok(TITLE_FIELD)
        } else {
            Err(invalid())
        }
    }

    fn GetComboBoxValueCount(&self, _: u32, _: *mut u32, _: *mut u32) -> Result<()> {
        Err(Error::from_hresult(E_NOTIMPL))
    }

    fn GetComboBoxValueAt(&self, _: u32, _: u32) -> Result<PWSTR> {
        Err(Error::from_hresult(E_NOTIMPL))
    }

    fn SetStringValue(&self, _: u32, _: &PCWSTR) -> Result<()> {
        Err(Error::from_hresult(E_NOTIMPL))
    }

    fn SetCheckboxValue(&self, _: u32, _: BOOL) -> Result<()> {
        Err(Error::from_hresult(E_NOTIMPL))
    }

    fn SetComboBoxSelectedValue(&self, _: u32, _: u32) -> Result<()> {
        Err(Error::from_hresult(E_NOTIMPL))
    }

    fn CommandLinkClicked(&self, _: u32) -> Result<()> {
        Err(Error::from_hresult(E_NOTIMPL))
    }

    fn GetSerialization(
        &self,
        response: *mut CREDENTIAL_PROVIDER_GET_SERIALIZATION_RESPONSE,
        serialization: *mut CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION,
        text: *mut PWSTR,
        icon: *mut CREDENTIAL_PROVIDER_STATUS_ICON,
    ) -> Result<()> {
        if response.is_null() || serialization.is_null() {
            return Err(Error::from_hresult(E_POINTER));
        }
        clear_message(text, icon);
        let ready = guard(|| self.use_pass()).unwrap_or(None);
        // SAFETY: checked for null above, and COM promises that such pointers are valid.
        unsafe {
            *response = if ready.is_some() {
                CPGSR_RETURN_CREDENTIAL_FINISHED
            } else {
                CPGSR_NO_CREDENTIAL_NOT_FINISHED
            };
            *serialization = ready.unwrap_or_default();
        }
        Ok(())
    }

    fn ReportResult(
        &self,
        status: NTSTATUS,
        substatus: NTSTATUS,
        text: *mut PWSTR,
        icon: *mut CREDENTIAL_PROVIDER_STATUS_ICON,
    ) -> Result<()> {
        clear_message(text, icon);
        guard(|| {
            let outcome = classify(status.0, substatus.0);
            lock(self.gate)?.report(self.opening, outcome);
            // If this cannot be written, the open try from before the hand-over still counts, so tries stay few.
            // Without a good record there are none at all until LogonUI starts again.
            if self.host.record(outcome, status.0).is_err() && outcome == Outcome::SignedIn {
                lock(self.gate)?.report(self.opening, Outcome::Failed);
            }
            if outcome != Outcome::SignedIn {
                if !text.is_null() && !icon.is_null() {
                    let message = give_text(FAILED_TEXT)?;
                    // SAFETY: checked for null above, and COM promises that such pointers are valid.
                    unsafe {
                        *text = message;
                        *icon = CPSI_ERROR;
                    }
                }
                self.poke.signal();
            }
            Ok(())
        })
    }
}

fn clear_message(text: *mut PWSTR, icon: *mut CREDENTIAL_PROVIDER_STATUS_ICON) {
    // SAFETY: COM promises that pointers which are not null are valid.
    unsafe {
        if !text.is_null() {
            *text = PWSTR::null();
        }
        if !icon.is_null() {
            *icon = CPSI_NONE;
        }
    }
}

impl ICredentialProviderCredential2_Impl for Credential_Impl {
    /// Puts the tile under the right person.
    fn GetUserSid(&self) -> Result<PWSTR> {
        guard(|| give_text(self.user.as_str()))
    }
}
