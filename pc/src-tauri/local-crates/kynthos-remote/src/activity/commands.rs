//! Tauri commands for the PC Activity timeline (re-exported at the `kynthos_remote` crate root).

use super::listeners::{emit_changed, store};
use super::model::{ActivityEntry, ActivityFixReply, MAX_ENTRIES};
use crate::setup_health::{FixResult, Status, recheck, run_fix};
use specta::specta;
use tauri::AppHandle;

const DEFAULT_LIMIT: usize = 200;

/// Lists recent Activity entries, newest first.
#[tauri::command]
#[specta]
pub async fn activity_list(limit: Option<u32>) -> Result<Vec<ActivityEntry>, String> {
    let take = limit
        .map(|n| (n as usize).clamp(1, MAX_ENTRIES))
        .unwrap_or(DEFAULT_LIMIT);
    let g = store().lock().unwrap_or_else(|e| e.into_inner());
    Ok(g.list(take))
}

/// Runs the setup-and-health fix for an Activity problem entry and marks it fixed when resolved.
#[tauri::command]
#[specta]
pub async fn activity_fix(app: AppHandle, id: String) -> Result<ActivityFixReply, String> {
    let (entry, fix_id) = {
        let g = store().lock().unwrap_or_else(|e| e.into_inner());
        let entry = g
            .get(&id)
            .cloned()
            .ok_or_else(|| "Activity item was not found.".to_string())?;
        let fix_id = entry
            .fix_id
            .clone()
            .ok_or_else(|| "This activity item has no automatic fix.".to_string())?;
        (entry, fix_id)
    };

    let fix_result = run_fix(&fix_id).await?;
    let report = recheck(&fix_id).await;
    let is_ready = report
        .items
        .iter()
        .any(|item| item.id == fix_id && item.status == Status::Ready);

    if fix_result == FixResult::Done || is_ready {
        let updated = {
            let mut g = store().lock().unwrap_or_else(|e| e.into_inner());
            g.mark_entry_fixed(&id)?
        }
        .unwrap_or(ActivityEntry {
            fixed: true,
            ..entry
        });
        emit_changed(&app);
        return Ok(ActivityFixReply {
            state: "done".to_string(),
            message: String::new(),
            entry: updated,
        });
    }

    let (state, message) = match fix_result {
        FixResult::WaitingOnPc(msg) => ("waitingOnPc".to_string(), msg),
        FixResult::Failed(msg) => ("failed".to_string(), msg),
        FixResult::Done => ("done".to_string(), String::new()),
    };

    Ok(ActivityFixReply {
        state,
        message,
        entry,
    })
}
