//! Reads whether Windows Firewall has the "Kynthos" inbound rule. Check only:
//! adding the rule is part of the elevated setup step (WP-A).

/// Name of the rule the setup creates.
pub const RULE_NAME: &str = "Kynthos";

/// State of the "Kynthos" inbound firewall rule as read from `netsh`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RuleState {
    /// Enabled inbound Allow rule covering Private, Domain, Public and both LocalSubnet and 100.64.0.0/10.
    Ok,
    /// No rule named "Kynthos" exists.
    Missing,
    /// At least one rule named "Kynthos" exists, but none matches all requirements.
    NeedsUpdate,
}

/// What one rule block of `netsh ... show rule verbose` says.
#[derive(Default)]
struct RuleBlock {
    enabled: bool,
    inbound: bool,
    allow: bool,
    all_profiles: bool,
    covers_lan_and_tailscale: bool,
}

impl RuleBlock {
    fn is_the_lan_rule(&self) -> bool {
        self.enabled
            && self.inbound
            && self.allow
            && self.all_profiles
            && self.covers_lan_and_tailscale
    }
}

fn value_of<'a>(line: &'a str, key: &str) -> Option<&'a str> {
    let rest = line.trim_start().strip_prefix(key)?;
    Some(rest.trim())
}

fn covers_lan_and_tailscale(remote_ip_lower: &str) -> bool {
    let mut has_lan = false;
    let mut has_tailscale = false;
    for token in remote_ip_lower
        .split(',')
        .map(str::trim)
        .filter(|t| !t.is_empty())
    {
        if token == "localsubnet" {
            has_lan = true;
        } else if token == "100.64.0.0/10" || token == "100.64.0.0/255.192.0.0" {
            has_tailscale = true;
        } else {
            return false;
        }
    }
    has_lan && has_tailscale
}

/// Reads `netsh ... show rule verbose` output into a `RuleState`, or `None` when the text is
/// not recognisable.
pub fn parse_rule_state(output: &str) -> Option<RuleState> {
    let lower = output.to_ascii_lowercase();
    if lower.contains("no rules match") {
        return Some(RuleState::Missing);
    }
    if !lower.contains("rule name:") {
        return None;
    }
    let mut blocks: Vec<RuleBlock> = Vec::new();
    for line in lower.lines() {
        if line.trim_start().starts_with("rule name:") {
            blocks.push(RuleBlock::default());
        }
        let Some(block) = blocks.last_mut() else {
            continue;
        };
        if let Some(v) = value_of(line, "enabled:") {
            block.enabled = v == "yes";
        } else if let Some(v) = value_of(line, "direction:") {
            block.inbound = v == "in";
        } else if let Some(v) = value_of(line, "action:") {
            block.allow = v == "allow";
        } else if let Some(v) = value_of(line, "profiles:") {
            block.all_profiles = v == "any"
                || v == "all"
                || ["private", "domain", "public"]
                    .iter()
                    .all(|n| v.contains(n));
        } else if let Some(v) = value_of(line, "remoteip:") {
            block.covers_lan_and_tailscale = covers_lan_and_tailscale(v);
        }
    }
    if blocks.is_empty() {
        return None;
    }
    if blocks.iter().any(RuleBlock::is_the_lan_rule) {
        Some(RuleState::Ok)
    } else {
        Some(RuleState::NeedsUpdate)
    }
}

/// Reads `netsh ... show rule verbose` output: `Some(true)` when an enabled inbound Allow rule
/// exists that covers the Private, Domain and Public profiles and admits both `LocalSubnet` and
/// `100.64.0.0/10` (the rule Kynthos adds), `Some(false)` when none matches (missing, disabled,
/// private-only, missing Tailscale range, or open to anyone), `None` when the text is not
/// recognisable.
pub fn parse_rule_output(output: &str) -> Option<bool> {
    parse_rule_state(output).map(|s| s == RuleState::Ok)
}

/// Runs the read-only query and returns the rule state. Blocking; call from a blocking task.
#[cfg(windows)]
pub fn check_state_blocking() -> Option<RuleState> {
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    // Full path in System32, never a lookalike found through PATH or the working folder.
    let netsh = kynthos_setup::elevate::system32_dir().join("netsh.exe");
    let out = std::process::Command::new(netsh)
        .args([
            "advfirewall",
            "firewall",
            "show",
            "rule",
            &format!("name={RULE_NAME}"),
            "verbose",
        ])
        .creation_flags(CREATE_NO_WINDOW)
        .output()
        .ok()?;
    parse_rule_state(&String::from_utf8_lossy(&out.stdout))
}

#[cfg(not(windows))]
pub fn check_state_blocking() -> Option<RuleState> {
    None
}

/// Runs the read-only query. Blocking; call from a blocking task.
pub fn check_blocking() -> Option<bool> {
    check_state_blocking().map(|s| s == RuleState::Ok)
}

/// `Some(true)` rule present and enabled, `Some(false)` missing, `None` unknown.
pub async fn check() -> Option<bool> {
    tokio::task::spawn_blocking(check_blocking)
        .await
        .ok()
        .flatten()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_listed_enabled_rule_with_lan_and_tailscale_is_ok() {
        let text = "\r\n\
Rule Name:                            Kynthos\r\n\
----------------------------------------------------------------------\r\n\
Enabled:                              Yes\r\n\
Direction:                            In\r\n\
Profiles:                             Domain,Private,Public\r\n\
Grouping:\r\n\
LocalIP:                              Any\r\n\
RemoteIP:                             LocalSubnet,100.64.0.0/255.192.0.0\r\n\
Protocol:                             TCP\r\n\
LocalPort:                            47110\r\n\
RemotePort:                           Any\r\n\
Edge traversal:                       No\r\n\
Program:                              C:\\Program Files\\Kynthos\\Kynthos.exe\r\n\
Action:                               Allow\r\n\
Ok.\r\n";
        assert_eq!(parse_rule_output(text), Some(true));
        assert_eq!(parse_rule_state(text), Some(RuleState::Ok));

        let cidr_reversed = text.replace(
            "LocalSubnet,100.64.0.0/255.192.0.0",
            "100.64.0.0/10, localsubnet",
        );
        assert_eq!(parse_rule_output(&cidr_reversed), Some(true));

        let mask_suffix = text.replace(
            "LocalSubnet,100.64.0.0/255.192.0.0",
            "LocalSubnet/255.255.255.0,100.64.0.0/10",
        );
        assert_eq!(parse_rule_output(&mask_suffix), Some(false));
    }

    #[test]
    fn a_rule_with_only_local_subnet_needs_update() {
        let text = "\r\n\
Rule Name:                            Kynthos\r\n\
----------------------------------------------------------------------\r\n\
Enabled:                              Yes\r\n\
Direction:                            In\r\n\
Profiles:                             Domain,Private,Public\r\n\
RemoteIP:                             LocalSubnet\r\n\
Protocol:                             TCP\r\n\
LocalPort:                            47110\r\n\
Action:                               Allow\r\n";
        assert_eq!(parse_rule_output(text), Some(false));
        assert_eq!(parse_rule_state(text), Some(RuleState::NeedsUpdate));
    }

    #[test]
    fn a_disabled_rule_is_not_ok() {
        let text = "Rule Name: Kynthos\nEnabled: No\nDirection: In\nAction: Allow\nProfiles: Domain,Private,Public\nRemoteIP: LocalSubnet,100.64.0.0/10\n";
        assert_eq!(parse_rule_output(text), Some(false));
    }

    #[test]
    fn a_block_or_outbound_rule_is_not_ok() {
        let block = "Rule Name: Kynthos\nEnabled: Yes\nDirection: In\nAction: Block\nProfiles: Domain,Private,Public\nRemoteIP: LocalSubnet,100.64.0.0/10\n";
        assert_eq!(parse_rule_output(block), Some(false));
        let out = "Rule Name: Kynthos\nEnabled: Yes\nDirection: Out\nAction: Allow\nProfiles: Domain,Private,Public\nRemoteIP: LocalSubnet,100.64.0.0/10\n";
        assert_eq!(parse_rule_output(out), Some(false));
    }

    #[test]
    fn a_private_only_rule_is_not_ok() {
        let text = "Rule Name: Kynthos\nEnabled: Yes\nDirection: In\nAction: Allow\nProfiles: Private\nRemoteIP: LocalSubnet,100.64.0.0/10\n";
        assert_eq!(parse_rule_output(text), Some(false));
    }

    #[test]
    fn a_rule_open_to_any_address_is_not_ok() {
        let text = "Rule Name: Kynthos\nEnabled: Yes\nDirection: In\nAction: Allow\nProfiles: Domain,Private,Public\nRemoteIP: Any\n";
        assert_eq!(parse_rule_output(text), Some(false));
    }

    #[test]
    fn no_matching_rule_is_missing_and_false() {
        let missing = "\r\nNo rules match the specified criteria.\r\n";
        assert_eq!(parse_rule_output(missing), Some(false));
        assert_eq!(parse_rule_state(missing), Some(RuleState::Missing));
    }

    #[test]
    fn unknown_text_is_unknown() {
        assert_eq!(parse_rule_output("access denied"), None);
        assert_eq!(parse_rule_output(""), None);
    }
}
