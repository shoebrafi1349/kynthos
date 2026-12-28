//! Shapes shared with the UI (camelCase JSON, see docs/family-edition-tech.md section (b)).

use serde::{Deserialize, Serialize};
use specta::Type;

#[derive(Debug, Clone, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct HealthError {
    pub code: String,
    pub message: String,
    pub details: Option<String>,
}

impl HealthError {
    pub fn new(code: &str, message: impl Into<String>) -> Self {
        Self {
            code: code.into(),
            message: message.into(),
            details: None,
        }
    }

    pub fn with_details(mut self, details: impl Into<String>) -> Self {
        self.details = Some(details.into());
        self
    }

    pub fn internal(details: impl std::fmt::Display) -> Self {
        Self::new("internal", "Something went wrong inside Kynthos.")
            .with_details(details.to_string())
    }
}

impl std::fmt::Display for HealthError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{}: {}", self.code, self.message)
    }
}

impl std::error::Error for HealthError {}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct HealthItem {
    /// "engine" | "devices" | "away" | "graphics" | "firewall" | "lan" | "network"
    pub id: String,
    /// "ok" | "warn" | "bad"
    pub status: String,
    pub title: String,
    pub detail: String,
    pub fixable: bool,
    /// One button that helps when Kynthos cannot fix the problem itself. Older UIs ignore it.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub help_action: Option<HelpAction>,
}

/// A button label and the address it opens (only `ms-settings:` addresses are used today).
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct HelpAction {
    pub label: String,
    pub uri: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct HealthReport {
    /// "ok" | "attention" | "broken"
    pub overall: String,
    pub items: Vec<HealthItem>,
    pub engine_version: Option<String>,
    pub tested_latest: Option<String>,
    pub last_checked_at: String,
    pub auto_update: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct FixStep {
    /// "restartEngine" | "checkFirewall" | "checkPhoneReach" | "reinstallEngine"
    pub id: String,
    /// "todo" | "active" | "done" | "failed" | "skipped"
    pub status: String,
    pub message: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct FixRun {
    pub id: String,
    pub steps: Vec<FixStep>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct RecentFix {
    pub id: String,
    pub title: String,
    pub detail: String,
    /// RFC3339
    pub at: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct AwayStatus {
    /// "notInstalled" | "installed" | "needsLogin" | "waiting" | "running" | "stopped" | "error"
    pub state: String,
    pub installed_version: Option<String>,
    pub latest_version: Option<String>,
    pub auth_url: Option<String>,
    pub ips: Option<Vec<String>>,
    pub dns_name: Option<String>,
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn health_report_serializes_camel_case() {
        let report = HealthReport {
            overall: "ok".into(),
            items: vec![],
            engine_version: Some("2.0.0".into()),
            tested_latest: None,
            last_checked_at: "x".into(),
            auto_update: true,
        };
        let json = serde_json::to_value(&report).unwrap();
        assert!(json.get("engineVersion").is_some());
        assert!(json.get("lastCheckedAt").is_some());
        assert!(json.get("autoUpdate").is_some());
    }

    fn plain_item() -> HealthItem {
        HealthItem {
            id: "lan".into(),
            status: "ok".into(),
            title: "t".into(),
            detail: "d".into(),
            fixable: false,
            help_action: None,
        }
    }

    #[test]
    fn help_action_is_left_out_when_none() {
        let json = serde_json::to_value(plain_item()).unwrap();
        assert!(json.get("helpAction").is_none());
    }

    #[test]
    fn help_action_serializes_camel_case_and_older_json_still_reads() {
        let mut item = plain_item();
        item.help_action = Some(HelpAction {
            label: "Open".into(),
            uri: "ms-settings:network-wifi".into(),
        });
        let json = serde_json::to_value(&item).unwrap();
        assert_eq!(json["helpAction"]["uri"], "ms-settings:network-wifi");
        let old = r#"{"id":"lan","status":"ok","title":"t","detail":"d","fixable":false}"#;
        let back: HealthItem = serde_json::from_str(old).unwrap();
        assert!(back.help_action.is_none());
    }
}
