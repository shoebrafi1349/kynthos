//! Power plan (quiet, balanced, performance) and "stay awake while streaming".
//!
//! The three plans map to the Windows built-in schemes:
//! quiet = Power saver, balanced = Balanced, performance = High performance (or Ultimate
//! Performance when the PC has no High performance scheme).

pub const PLANS: [&str; 3] = ["quiet", "balanced", "performance"];

const POWER_SAVER: &str = "a1841308-3541-4fab-bc81-f71556f20b4a";
const BALANCED: &str = "381b4222-f694-41f0-9685-ff5bb260df2e";
const HIGH_PERFORMANCE: &str = "8c5e7fda-e8bf-4a96-9a85-a6e23a8c635c";
const ULTIMATE: &str = "e9a42b02-d5df-448d-aa00-03f14749eb61";

/// The built-in scheme ids that stand for a plan, best first.
pub fn schemes_for(plan: &str) -> &'static [&'static str] {
    match plan {
        "quiet" => &[POWER_SAVER],
        "balanced" => &[BALANCED],
        "performance" => &[HIGH_PERFORMANCE, ULTIMATE],
        _ => &[],
    }
}

/// The plan a scheme id stands for; `None` for a custom scheme.
pub fn plan_for(scheme: &str) -> Option<&'static str> {
    let id = scheme
        .trim()
        .trim_matches(|c| c == '{' || c == '}')
        .to_ascii_lowercase();
    PLANS
        .iter()
        .copied()
        .find(|p| schemes_for(p).iter().any(|s| *s == id))
}

/// Scheme ids from `powercfg /list` ("Power Scheme GUID: <id>  (Name) *").
pub fn parse_scheme_list(text: &str) -> Vec<String> {
    text.lines()
        .filter_map(|l| l.split("GUID:").nth(1))
        .filter_map(|r| r.split_whitespace().next())
        .map(|g| g.to_ascii_lowercase())
        .collect()
}

/// The plans this PC offers: balanced always, the others when their scheme exists.
pub fn plans_available(installed: &[String]) -> Vec<&'static str> {
    PLANS
        .iter()
        .copied()
        .filter(|p| {
            *p == "balanced"
                || schemes_for(p)
                    .iter()
                    .any(|s| installed.iter().any(|i| i == s))
        })
        .collect()
}

fn installed_schemes() -> Vec<String> {
    crate::pc_live::run_hidden(
        &kynthos_setup::elevate::system32_dir()
            .join("powercfg.exe")
            .to_string_lossy(),
        &["/list"],
    )
    .map(|t| parse_scheme_list(&t))
    .unwrap_or_default()
}

pub fn available_plans() -> Vec<&'static str> {
    plans_available(&installed_schemes())
}

#[cfg(windows)]
pub fn current_plan() -> Option<&'static str> {
    use windows::Win32::Foundation::{HLOCAL, LocalFree};
    use windows::Win32::System::Power::PowerGetActiveScheme;
    use windows::core::GUID;
    let mut p: *mut GUID = std::ptr::null_mut();
    // SAFETY: `p` is a valid out pointer; on success Windows allocates the GUID, freed below.
    let code = unsafe { PowerGetActiveScheme(None, &mut p) };
    if code.0 != 0 || p.is_null() {
        return None;
    }
    // SAFETY: `p` points at a valid GUID until freed.
    let guid = unsafe { *p };
    // SAFETY: the buffer came from PowerGetActiveScheme, which says to free it with LocalFree.
    unsafe {
        let _ = LocalFree(Some(HLOCAL(p.cast())));
    }
    plan_for(&format!("{guid:?}"))
}

#[cfg(windows)]
pub fn set_plan(plan: &str) -> Result<&'static str, String> {
    use windows::Win32::System::Power::PowerSetActiveScheme;
    use windows::core::GUID;
    let installed = installed_schemes();
    let candidates = schemes_for(plan);
    if candidates.is_empty() {
        return Err("That power plan does not exist.".into());
    }
    let chosen = candidates
        .iter()
        .find(|s| installed.iter().any(|i| i == **s) || **s == BALANCED)
        .ok_or_else(|| "This PC does not have that power plan.".to_string())?;
    let guid = GUID::from_u128(
        u128::from_str_radix(&chosen.replace('-', ""), 16)
            .map_err(|_| "Windows would not change the power plan.".to_string())?,
    );
    // SAFETY: `guid` is a valid GUID for the duration of the call.
    let code = unsafe { PowerSetActiveScheme(None, Some(&guid)) };
    if code.0 != 0 {
        return Err("Windows would not change the power plan.".into());
    }
    plan_for(chosen).ok_or_else(|| "Windows would not change the power plan.".into())
}

#[cfg(not(windows))]
pub fn current_plan() -> Option<&'static str> {
    None
}

#[cfg(not(windows))]
pub fn set_plan(_plan: &str) -> Result<&'static str, String> {
    Err("Power plans are only available on Windows.".into())
}

/// Blocks (or allows) sleep while a stream runs: a `PowerCreateRequest` that shows up in
/// `powercfg /requests` with a reason.
#[cfg(windows)]
pub fn stay_awake(on: bool) -> Result<(), String> {
    use std::sync::Mutex;
    use windows::Win32::Foundation::{CloseHandle, HANDLE};
    use windows::Win32::System::Power::{
        PowerClearRequest, PowerCreateRequest, PowerRequestSystemRequired, PowerSetRequest,
    };
    use windows::Win32::System::Threading::{
        POWER_REQUEST_CONTEXT_SIMPLE_STRING, REASON_CONTEXT, REASON_CONTEXT_0,
    };
    use windows::core::PWSTR;
    static HELD: Mutex<Option<isize>> = Mutex::new(None);
    let mut held = HELD.lock().unwrap_or_else(|e| e.into_inner());
    match (on, *held) {
        (true, None) => {
            let mut reason: Vec<u16> = "Kynthos is streaming a game"
                .encode_utf16()
                .chain([0])
                .collect();
            let ctx = REASON_CONTEXT {
                Version: 0,
                Flags: POWER_REQUEST_CONTEXT_SIMPLE_STRING,
                Reason: REASON_CONTEXT_0 {
                    SimpleReasonString: PWSTR(reason.as_mut_ptr()),
                },
            };
            // SAFETY: `ctx` and the string it points at live through the call.
            let handle = unsafe { PowerCreateRequest(&ctx) }
                .map_err(|_| "Windows would not keep the PC awake.".to_string())?;
            // SAFETY: `handle` is the request just created.
            if unsafe { PowerSetRequest(handle, PowerRequestSystemRequired) }.is_err() {
                // SAFETY: closing the handle we own.
                unsafe {
                    let _ = CloseHandle(handle);
                }
                return Err("Windows would not keep the PC awake.".into());
            }
            *held = Some(handle.0 as isize);
        }
        (false, Some(raw)) => {
            let handle = HANDLE(raw as *mut _);
            // SAFETY: the handle was created above and is released exactly once.
            unsafe {
                let _ = PowerClearRequest(handle, PowerRequestSystemRequired);
                let _ = CloseHandle(handle);
            }
            *held = None;
        }
        _ => {}
    }
    Ok(())
}

#[cfg(not(windows))]
pub fn stay_awake(_on: bool) -> Result<(), String> {
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn plans_map_to_the_builtin_schemes_and_back() {
        assert_eq!(
            plan_for("{381B4222-F694-41F0-9685-FF5BB260DF2E}"),
            Some("balanced")
        );
        assert_eq!(plan_for(POWER_SAVER), Some("quiet"));
        assert_eq!(plan_for(HIGH_PERFORMANCE), Some("performance"));
        assert_eq!(plan_for(ULTIMATE), Some("performance"));
        assert_eq!(plan_for("12345678-0000-0000-0000-000000000000"), None);
        assert!(schemes_for("turbo").is_empty());
    }

    #[test]
    fn a_pc_offers_only_the_plans_it_has() {
        let text = "Existing Power Schemes (* Active)\r\n\
            -----------------------------------\r\n\
            Power Scheme GUID: 381b4222-f694-41f0-9685-ff5bb260df2e  (Balanced) *\r\n\
            Power Scheme GUID: a1841308-3541-4fab-bc81-f71556f20b4a  (Power saver)\r\n";
        let installed = parse_scheme_list(text);
        assert_eq!(installed.len(), 2);
        assert_eq!(plans_available(&installed), vec!["quiet", "balanced"]);
        assert_eq!(plans_available(&[]), vec!["balanced"]);
    }
}
