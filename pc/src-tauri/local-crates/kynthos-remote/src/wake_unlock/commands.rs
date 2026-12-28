//! What the PC app's "Wake and unlock" page calls (re-exported at the crate root).

use super::engine::{Engine, PcView, THIS_PC};
#[cfg(windows)]
use super::power_on::{self, Facts, Wish};
use super::setup::{self, Job, Outcome};
use crate::Shared;
use crate::auth::PairedDevice;
use specta::specta;
use std::sync::Arc;
use tauri::State;

/// How a change on the page ended. `message` is empty when there is nothing to say.
#[derive(Debug, Clone, PartialEq, Eq, serde::Serialize, specta::Type)]
#[serde(rename_all = "camelCase")]
pub struct UnlockChange {
    pub done: bool,
    pub message: String,
    pub state: PcView,
}

/// The engine asks Windows, which can block, so it runs off the app's own threads.
async fn off_thread<T: Send + 'static>(
    work: impl FnOnce() -> Result<T, String> + Send + 'static,
) -> Result<T, String> {
    tauri::async_runtime::spawn_blocking(work)
        .await
        .map_err(|e| {
            tracing::error!("wake and unlock stopped: {e}");
            "Something went wrong. Try again.".to_string()
        })?
}

async fn devices(state: &Shared) -> Vec<PairedDevice> {
    state.devices.lock().await.devices()
}

#[tauri::command]
#[specta]
pub async fn unlock_state(state: State<'_, Shared>) -> Result<PcView, String> {
    let (engine, devices) = (state.unlock.clone(), devices(&state).await);
    off_thread(move || Ok(engine.pc_view(&devices))).await
}

fn change(engine: &Engine, devices: &[PairedDevice], outcome: Outcome) -> UnlockChange {
    let (done, message) = match outcome {
        Outcome::Done => (true, String::new()),
        Outcome::Cancelled => (false, "Nothing was changed.".to_string()),
        Outcome::Failed(why) => (false, why),
    };
    UnlockChange {
        done,
        message,
        state: engine.pc_view(devices),
    }
}

#[cfg(windows)]
fn run_setup(job: &Job) -> Outcome {
    match setup::Shipped::find() {
        Ok(shipped) => setup::run(&shipped, job, &setup::Elevated),
        Err(why) => Outcome::Failed(why),
    }
}

#[cfg(windows)]
fn set_up(engine: &Engine) -> Outcome {
    if let Some(why) = engine.folder_problem() {
        return Outcome::Failed(why);
    }
    // A first setup starts with every phone off; a new password keeps the switches.
    if !engine.sign_in().installed
        && let Err(why) = engine.switch_all_off()
    {
        return Outcome::Failed(why);
    }
    match setup::install_job() {
        Ok(job) => run_setup(&job),
        Err(why) => Outcome::Failed(why),
    }
}

#[cfg(windows)]
fn take_away(engine: &Engine) -> Outcome {
    let outcome = run_setup(&Job::Remove);
    if outcome != Outcome::Cancelled
        && !engine.sign_in().installed
        && let Err(why) = engine.switch_all_off()
    {
        return Outcome::Failed(why);
    }
    outcome
}

#[cfg(not(windows))]
fn set_up(_: &Engine) -> Outcome {
    Outcome::Failed("Wake and unlock needs Windows.".into())
}

#[cfg(not(windows))]
fn take_away(_: &Engine) -> Outcome {
    Outcome::Failed("Wake and unlock needs Windows.".into())
}

/// Turn on, and also "needs a new password". Windows asks for permission, then for the password.
#[tauri::command]
#[specta]
pub async fn unlock_set_up(state: State<'_, Shared>) -> Result<UnlockChange, String> {
    let (engine, devices) = (state.unlock.clone(), devices(&state).await);
    off_thread(move || Ok(change(&engine, &devices, set_up(&engine)))).await
}

#[tauri::command]
#[specta]
pub async fn unlock_remove(state: State<'_, Shared>) -> Result<UnlockChange, String> {
    let (engine, devices) = (state.unlock.clone(), devices(&state).await);
    off_thread(move || Ok(change(&engine, &devices, take_away(&engine)))).await
}

/// A phone's switch. `check_number` is the number the page showed next to it.
#[tauri::command]
#[specta]
pub async fn unlock_allow_phone(
    state: State<'_, Shared>,
    device_id: String,
    allowed: bool,
    check_number: Option<String>,
) -> Result<UnlockChange, String> {
    let engine = state.unlock.clone();
    let facts = facts(&state).await;
    off_thread(move || {
        let devices = &facts.devices;
        let device = devices
            .iter()
            .find(|d| d.id == device_id)
            .ok_or("This phone is not paired any more.")?;
        engine.set_allowed(device, allowed, check_number.as_deref())?;
        let listed = engine.sign_in().power_on.unwrap_or_default();
        if allowed || !listed.phones.iter().any(|p| p.id == device_id) {
            return Ok(change(&engine, devices, Outcome::Done));
        }
        // The switch is off already. Now the list that only an administrator can change.
        let outcome = match power_on::change(&engine, &facts, Wish::Drop(&device_id), run_setup) {
            Outcome::Done => Outcome::Done,
            _ => Outcome::Failed(format!(
                "{} is off, but it could not be removed from the power-on list. It can still do the first sign-in. Turn it on and off again, and choose Yes when Windows asks.",
                device.name
            )),
        };
        Ok(change(&engine, devices, outcome))
    })
    .await
}

#[cfg(windows)]
async fn facts(state: &Shared) -> Facts {
    let (devices, token_hashes) = {
        let store = state.devices.lock().await;
        (store.devices(), store.token_hashes())
    };
    let cert = crate::lan_config::cert_path();
    let file = crate::lan_key_file::DpapiFileKeyStore::beside(&cert);
    Facts {
        devices,
        token_hashes,
        pc_id: state.pair.info.host_id.clone(),
        pc_name: crate::identity::computer_name(),
        pc_kind: crate::identity::pc_kind().to_string(),
        app_version: state.pair.info.version.clone(),
        port: state.lan.port(),
        home_network: state.lan.enabled(),
        pair: crate::lan_tls::LanTls::saved_pair(
            &cert,
            &[&file, &crate::lan_tls::CredentialKeyStore],
        ),
        list_file: crate::lan_config::data_dir()
            .join("remote")
            .join("power-on-list.tmp"),
    }
}

#[cfg(windows)]
async fn change_power_on(state: &Shared, wish: Wish<'_>) -> Result<UnlockChange, String> {
    let (engine, facts) = (state.unlock.clone(), facts(state).await);
    let phone = match wish {
        Wish::Add(id) | Wish::Drop(id) => id.to_string(),
        _ => String::new(),
    };
    let away = match wish {
        Wish::Away(away) => Some(away),
        _ => None,
    };
    let add = matches!(wish, Wish::Add(_));
    off_thread(move || {
        let wish = match away {
            Some(away) => Wish::Away(away),
            None if phone.is_empty() => Wish::Tidy,
            None if add => Wish::Add(&phone),
            None => Wish::Drop(&phone),
        };
        let outcome = power_on::change(&engine, &facts, wish, run_setup);
        Ok(change(&engine, &facts.devices, outcome))
    })
    .await
}

/// "Also after power-on" for one phone. Windows asks for permission each time.
#[tauri::command]
#[specta]
pub async fn unlock_power_on(
    state: State<'_, Shared>,
    device_id: String,
    on: bool,
) -> Result<UnlockChange, String> {
    let wish = if on {
        Wish::Add(&device_id)
    } else {
        Wish::Drop(&device_id)
    };
    change_power_on(&state, wish).await
}

#[tauri::command]
#[specta]
pub async fn unlock_power_on_away(
    state: State<'_, Shared>,
    on: bool,
) -> Result<UnlockChange, String> {
    change_power_on(&state, Wish::Away(on)).await
}

/// Takes phones off the list that may not unlock any more.
#[tauri::command]
#[specta]
pub async fn unlock_power_on_tidy(state: State<'_, Shared>) -> Result<UnlockChange, String> {
    change_power_on(&state, Wish::Tidy).await
}

/// After a phone was removed from Kynthos or the home network was turned off. Asks Windows only when a phone is on
/// the list that should not be.
pub fn tidy_power_on_later(state: Shared) {
    tauri::async_runtime::spawn(async move {
        let (engine, devices) = (state.unlock.clone(), devices(&state).await);
        let home_off = !state.lan.enabled();
        let left = off_thread(move || {
            let on = engine.sign_in().power_on.is_some();
            Ok(on && (home_off || !engine.pc_view(&devices).power_on_left.is_empty()))
        })
        .await;
        if left == Ok(true)
            && let Ok(change) = change_power_on(&state, Wish::Tidy).await
            && !change.done
        {
            tracing::warn!(
                "a removed phone is still on the power-on list: {}",
                change.message
            );
        }
    });
}

#[tauri::command]
#[specta]
pub async fn unlock_lock_now(state: State<'_, Shared>) -> Result<(), String> {
    let engine: Arc<Engine> = state.unlock.clone();
    off_thread(move || engine.lock_now(THIS_PC)).await
}
