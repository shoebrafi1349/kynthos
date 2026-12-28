//! Removes anything private before text leaves the app ("Copy details",
//! `setup.log`): logins, tokens, passphrases, pairing codes, other devices'
//! addresses and the Windows user name.

use crate::pins::ENGINE_PIN;
use once_cell::sync::Lazy;
use regex::Regex;

const HIDDEN: &str = "[hidden]";
const PIN_SENTINEL: &str = "\u{1}ENGINEPIN\u{1}";

static KEYED: Lazy<Regex> = Lazy::new(|| {
    Regex::new(
        r#"(?i)(password|passwd|pwd|passphrase|secret|token|authorization|cookie|otp)(["'\s:=]+)[^\s"',;}\]]+"#,
    )
    .expect("keyed regex")
});
static BEARER: Lazy<Regex> =
    Lazy::new(|| Regex::new(r#"(?i)\bbearer\s+[^\s"',;}\]]+"#).expect("bearer regex"));
static SESSION: Lazy<Regex> =
    Lazy::new(|| Regex::new(r"__Host-apollo_session=[^;\s]+").expect("session regex"));
static LOGIN_NAME: Lazy<Regex> =
    Lazy::new(|| Regex::new(r"(?i)\bkynthos-[0-9a-f]{6}\b").expect("login regex"));
static HEX64: Lazy<Regex> = Lazy::new(|| Regex::new(r"\b[0-9a-fA-F]{64}\b").expect("hex regex"));
static LONG_ALNUM: Lazy<Regex> =
    Lazy::new(|| Regex::new(r"\b[A-Za-z0-9]{24,}\b").expect("alnum regex"));
static CODE6: Lazy<Regex> = Lazy::new(|| Regex::new(r"\b\d{6}\b").expect("code regex"));
static IPV4: Lazy<Regex> =
    Lazy::new(|| Regex::new(r"\b(?:\d{1,3}\.){3}\d{1,3}\b").expect("ip regex"));
static USER_PATH: Lazy<Regex> =
    Lazy::new(|| Regex::new(r"(?i)([A-Z]:\\Users\\)[^\\/\s]+").expect("user regex"));

/// Tailscale sign-in links carry a one-time key (`login.tailscale.com/a/...`).
static TS_LOGIN: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r#"(?i)(?:https?://)?login\.tailscale\.com/[^\s"'<>)\]]*"#).expect("ts login regex")
});
/// Tailnet machine and tailnet names (`pc.tail1234.ts.net`).
static TS_NET: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r"(?i)\b[a-z0-9-]+(?:\.[a-z0-9-]+)*\.ts\.net\b").expect("ts.net regex")
});
static EMAIL: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r"\b[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}\b")
        .expect("email regex")
});
/// Full (eight groups) and `::`-compressed IPv6 addresses. Times, MAC addresses and
/// Rust paths (`a::b`) do not match.
static IPV6: Lazy<Regex> = Lazy::new(|| {
    Regex::new(
        r"(?i)\b(?:[0-9a-f]{1,4}:){7}[0-9a-f]{1,4}\b|\b(?:[0-9a-f]{1,4}:){1,7}(?::[0-9a-f]{1,4}){1,7}\b",
    )
    .expect("ipv6 regex")
});

/// `extra` are literal values to remove wherever they occur.
pub fn redact(text: &str, extra: &[&str]) -> String {
    let mut out = text.replace(ENGINE_PIN.sha256, PIN_SENTINEL);
    for secret in extra.iter().filter(|s| s.len() >= 4) {
        out = out.replace(secret, HIDDEN);
    }
    out = BEARER
        .replace_all(&out, format!("Bearer {HIDDEN}"))
        .into_owned();
    out = KEYED
        .replace_all(&out, format!("${{1}}${{2}}{HIDDEN}"))
        .into_owned();
    out = SESSION.replace_all(&out, HIDDEN).into_owned();
    out = TS_LOGIN.replace_all(&out, HIDDEN).into_owned();
    out = TS_NET.replace_all(&out, HIDDEN).into_owned();
    out = EMAIL.replace_all(&out, "[email]").into_owned();
    out = IPV6.replace_all(&out, "[address]").into_owned();
    out = LOGIN_NAME.replace_all(&out, HIDDEN).into_owned();
    out = HEX64.replace_all(&out, HIDDEN).into_owned();
    out = LONG_ALNUM.replace_all(&out, HIDDEN).into_owned();
    out = CODE6.replace_all(&out, "[code]").into_owned();
    out = IPV4
        .replace_all(&out, |c: &regex::Captures| {
            if &c[0] == "127.0.0.1" {
                c[0].to_string()
            } else {
                "[address]".to_string()
            }
        })
        .into_owned();
    out = USER_PATH.replace_all(&out, "${1}[user]").into_owned();
    out.replace(PIN_SENTINEL, ENGINE_PIN.sha256)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keyed_secrets_are_removed() {
        let r = redact(
            "password=Abc123xyz token: deadbeef Authorization: Bearer abcdefgh",
            &[],
        );
        assert!(!r.contains("Abc123xyz"));
        assert!(!r.contains("deadbeef"));
        assert!(!r.contains("abcdefgh"));
        assert!(r.contains("password=[hidden]"));
    }

    #[test]
    fn json_fields_are_removed() {
        let r = redact(
            r#"{"newPassword":"s3cretvalue","passphrase": "pp-1234x"}"#,
            &[],
        );
        assert!(!r.contains("s3cretvalue"));
        assert!(!r.contains("pp-1234x"));
    }

    #[test]
    fn literal_extras_and_long_random_strings_are_removed() {
        let pw = "Xk3Zp9Qw2Lm8Vb5Nc7Rt4Yh6Jd1Sf0A";
        let r = redact(&format!("login failed for pw {pw} at x"), &[]);
        assert!(!r.contains(pw));
        let r = redact("the value hunter2! was used", &["hunter2!"]);
        assert!(!r.contains("hunter2"));
    }

    #[test]
    fn login_names_session_cookies_and_device_tokens_are_removed() {
        let tok = "a".repeat(64);
        let r = redact(
            &format!("user kynthos-1a2b3c cookie __Host-apollo_session=abc123 dev {tok}"),
            &[],
        );
        assert!(!r.contains("kynthos-1a2b3c"));
        assert!(!r.contains("abc123"));
        assert!(!r.contains(&tok));
    }

    #[test]
    fn pairing_codes_and_other_addresses_are_removed_but_loopback_stays() {
        let r = redact(
            "code 482917 from 192.168.1.44 host 127.0.0.1 version 2.0.0",
            &[],
        );
        assert!(!r.contains("482917"));
        assert!(!r.contains("192.168.1.44"));
        assert!(r.contains("127.0.0.1"));
        assert!(r.contains("2.0.0"));
    }

    #[test]
    fn tailscale_login_links_and_tailnet_names_are_removed() {
        let r = redact(
            "open https://login.tailscale.com/a/1a2b3c4d5e6f then pc-1.tail1234.ts.net (laptop.ts.net)",
            &[],
        );
        assert!(!r.contains("login.tailscale.com"));
        assert!(!r.contains("1a2b3c4d5e6f"));
        assert!(!r.contains("ts.net"));
        let bare = redact("go to login.tailscale.com/a/abc123 now", &[]);
        assert!(!bare.contains("abc123"));
        assert!(bare.ends_with("now"));
    }

    #[test]
    fn email_addresses_are_removed() {
        let r = redact("signed in as first.last+x@example.co.in ok", &[]);
        assert!(!r.contains("example"));
        assert!(!r.contains("first.last"));
        assert!(r.contains("[email]"));
    }

    #[test]
    fn ipv6_addresses_are_removed_but_times_macs_and_paths_stay() {
        let r = redact(
            "tailscale fd7a:115c:a1e0::1234 and 2001:db8:85a3:0:0:8a2e:370:7334 and fe80::1",
            &[],
        );
        assert!(!r.contains("fd7a"));
        assert!(!r.contains("8a2e"));
        assert!(!r.contains("fe80"));
        let keep = "at 10:20:30 mac aa:bb:cc:dd:ee:ff in crate::fit::run";
        assert_eq!(redact(keep, &[]), keep);
    }

    #[test]
    fn the_windows_user_name_is_removed_from_paths() {
        let r = redact(r"C:\Users\Someone Else\AppData\x", &[]);
        assert!(r.contains(r"C:\Users\[user]"));
        assert!(!r.contains("Someone"));
    }

    #[test]
    fn the_public_installer_hash_survives() {
        let r = redact(&format!("expected {}", ENGINE_PIN.sha256), &[]);
        assert!(r.contains(ENGINE_PIN.sha256));
    }

    #[test]
    fn ordinary_text_is_untouched() {
        let s = "Download the streaming engine: 45578024 bytes, VibepolloSetup-v2.0.0.exe";
        assert_eq!(redact(s, &[]), s);
    }
}
