//! Good starting settings for a new host: 1080p, 60 frames a second, and the
//! controller ready to use.
//!
//! Careful by design. The host rewrites its config file from what it is sent,
//! so the whole current config is read, changed in memory and sent back, and
//! only when something actually needs to change. Keys the host does not have
//! are never added, and list values in an unexpected shape are left alone.

use kynthos_apollo::client::ApolloClient;
use serde_json::{Value, json};

pub const WANTED_FPS: u64 = 60;
pub const WANTED_RESOLUTION: &str = "1920x1080";
pub const WANTED_GAMEPAD: &str = "auto";
/// Read-only facts the host adds to its config answer; never sent back.
const READ_ONLY_KEYS: [&str; 3] = ["platform", "version", "status"];

fn array_contains(v: &Value, wanted: &Value) -> bool {
    v.as_array().is_some_and(|a| a.contains(wanted))
}

/// The full config to send, or `None` when nothing needs to change.
pub fn plan_defaults(current: &Value) -> Option<Value> {
    let obj = current.as_object()?;
    let mut next = obj.clone();
    let mut changed = false;

    if let Some(v) = obj.get("gamepad")
        && v.as_str().is_some_and(|s| s != WANTED_GAMEPAD)
    {
        next.insert("gamepad".into(), json!(WANTED_GAMEPAD));
        changed = true;
    }
    if let Some(v) = obj.get("fps")
        && v.is_array()
        && !array_contains(v, &json!(WANTED_FPS))
    {
        let mut list = v.as_array().cloned().unwrap_or_default();
        list.push(json!(WANTED_FPS));
        next.insert("fps".into(), Value::Array(list));
        changed = true;
    }
    if let Some(v) = obj.get("resolutions")
        && v.is_array()
        && !array_contains(v, &json!(WANTED_RESOLUTION))
    {
        let mut list = v.as_array().cloned().unwrap_or_default();
        list.push(json!(WANTED_RESOLUTION));
        next.insert("resolutions".into(), Value::Array(list));
        changed = true;
    }
    if !changed {
        return None;
    }
    for key in READ_ONLY_KEYS {
        next.remove(key);
    }
    Some(Value::Object(next))
}

/// Reads the config, and writes it back changed when needed. Returns whether
/// anything was written.
pub async fn apply(client: &ApolloClient) -> Result<bool, String> {
    let current = client.config().await.map_err(|e| e.to_string())?;
    match plan_defaults(&current) {
        None => Ok(false),
        Some(next) => {
            client.set_config(&next).await.map_err(|e| e.to_string())?;
            Ok(true)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nothing_to_change_means_no_write() {
        let c = json!({ "gamepad": "auto", "fps": [30, 60], "resolutions": ["1920x1080"], "port": 47989 });
        assert_eq!(plan_defaults(&c), None);
        assert_eq!(plan_defaults(&json!({})), None);
        assert_eq!(plan_defaults(&json!(null)), None);
    }

    #[test]
    fn a_wrong_gamepad_and_missing_values_are_fixed_and_the_rest_kept() {
        let c = json!({
            "gamepad": "ds4", "fps": [30], "resolutions": ["1280x720"],
            "port": 47989, "platform": "windows", "version": "2.0.0"
        });
        let n = plan_defaults(&c).unwrap();
        assert_eq!(n["gamepad"], "auto");
        assert_eq!(n["fps"], json!([30, 60]));
        assert_eq!(n["resolutions"], json!(["1280x720", "1920x1080"]));
        assert_eq!(n["port"], 47989);
        assert!(n.get("platform").is_none() && n.get("version").is_none());
    }

    #[test]
    fn keys_the_host_does_not_have_are_never_added() {
        let n = plan_defaults(&json!({ "gamepad": "x360" })).unwrap();
        assert!(n.get("fps").is_none());
        assert!(n.get("resolutions").is_none());
    }

    #[test]
    fn unexpected_shapes_are_left_alone() {
        let c = json!({ "fps": "[30]", "resolutions": "[1280x720]", "gamepad": 3 });
        assert_eq!(plan_defaults(&c), None);
    }
}
