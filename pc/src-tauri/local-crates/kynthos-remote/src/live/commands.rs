//! Tauri commands for Live now (re-exported at the `kynthos_remote` crate root).

use super::model::{LiveView, MESSAGE_MAX_CHARS, PcMessage};
use super::store;
use crate::Shared;
use crate::playtime::model::format_local;
use chrono::Local;
use kynthos_apollo::ApolloService;
use specta::specta;
use std::sync::Arc;
use tauri::{Emitter, Manager, State};

/// Returns the current merged `LiveView` when a stream is connected, or `None`.
#[tauri::command]
#[specta]
pub async fn live_now(state: State<'_, Shared>) -> Result<Option<LiveView>, String> {
    Ok(store::current_live_view(&state).await)
}

/// Sends a short message (max 120 chars) to the currently connected streaming device.
#[tauri::command]
#[specta]
pub async fn live_send_message(
    state: State<'_, Shared>,
    text: String,
) -> Result<PcMessage, String> {
    let trimmed = text.trim();
    if trimmed.is_empty() {
        return Err("Write a message first.".to_string());
    }
    if trimmed.chars().count() > MESSAGE_MAX_CHARS {
        return Err("Keep messages under 120 characters.".to_string());
    }

    let apollo = state
        .app
        .try_state::<Arc<ApolloService>>()
        .ok_or_else(|| "The streaming host link is still starting.".to_string())?
        .inner()
        .clone();
    let session = apollo
        .current_session()
        .await
        .ok_or_else(|| "No stream is running right now.".to_string())?;
    if !session.connected || session.device.trim().is_empty() {
        return Err("No device is connected to the stream right now.".to_string());
    }

    let msg = PcMessage {
        text: trimmed.to_string(),
        to_device: session.device,
        at: format_local(Local::now()),
    };
    state
        .app
        .emit("pc::message", &msg)
        .map_err(|e| format!("Could not send message: {e}"))?;
    Ok(msg)
}
