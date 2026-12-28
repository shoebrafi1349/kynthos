//! The one-time pass: one JSON line from Kynthos, one JSON line back.

use serde::{Deserialize, Serialize};

pub const PROTOCOL_VERSION: u32 = 1;
/// A pass never lives longer than this, whatever it says itself.
pub const MAX_LIFE_MS: u64 = 120_000;
/// Room for rounding between "now" in Kynthos and "now" in the DLL. Both read the same clock.
pub const CLOCK_SLACK_MS: u64 = 5_000;
/// A real request is about 110 bytes.
pub const MAX_LINE: usize = 512;

pub type Nonce = [u8; 32];

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Pass {
    pub nonce: Nonce,
    /// Unix time in milliseconds.
    pub expires_ms: u64,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Wire {
    v: u32,
    nonce: String,
    expires: u64,
}

/// Why a pass was not accepted.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Refusal {
    BadRequest,
    WrongVersion,
    Expired,
    TooFarAhead,
    AlreadyUsed,
    Busy,
    WrongUser,
    WrongProgram,
    WrongSession,
    NotOnScreen,
    PasswordMissing,
    PasswordRejected,
    BlockedForNow,
    TooManyTries,
    Closed,
    Internal,
}

impl Refusal {
    pub const ALL: [Refusal; 16] = [
        Refusal::BadRequest,
        Refusal::WrongVersion,
        Refusal::Expired,
        Refusal::TooFarAhead,
        Refusal::AlreadyUsed,
        Refusal::Busy,
        Refusal::WrongUser,
        Refusal::WrongProgram,
        Refusal::WrongSession,
        Refusal::NotOnScreen,
        Refusal::PasswordMissing,
        Refusal::PasswordRejected,
        Refusal::BlockedForNow,
        Refusal::TooManyTries,
        Refusal::Closed,
        Refusal::Internal,
    ];

    pub fn code(self) -> &'static str {
        match self {
            Refusal::BadRequest => "bad_request",
            Refusal::WrongVersion => "wrong_version",
            Refusal::Expired => "expired",
            Refusal::TooFarAhead => "too_far_ahead",
            Refusal::AlreadyUsed => "already_used",
            Refusal::Busy => "busy",
            Refusal::WrongUser => "wrong_user",
            Refusal::WrongProgram => "wrong_program",
            Refusal::WrongSession => "wrong_session",
            Refusal::NotOnScreen => "not_on_screen",
            Refusal::PasswordMissing => "password_missing",
            Refusal::PasswordRejected => "password_rejected",
            Refusal::BlockedForNow => "blocked_for_now",
            Refusal::TooManyTries => "too_many_tries",
            Refusal::Closed => "closed",
            Refusal::Internal => "internal",
        }
    }

    pub fn from_code(code: &str) -> Option<Refusal> {
        Refusal::ALL.into_iter().find(|r| r.code() == code)
    }

    pub fn message(self) -> &'static str {
        match self {
            Refusal::BadRequest => "The sign-in part did not understand the pass.",
            Refusal::WrongVersion => {
                "Kynthos and its sign-in part are different versions. Set up unlock again in Kynthos on the PC."
            }
            Refusal::Expired => "The pass ran out before Windows could use it. Try again.",
            Refusal::TooFarAhead => "The pass is valid for too long, so it was not accepted.",
            Refusal::AlreadyUsed => "This pass was already used.",
            Refusal::Busy => "The PC is already signing in.",
            Refusal::WrongUser => "Unlock is set up for a different Windows account.",
            Refusal::WrongProgram => {
                "The pass did not come from the installed Kynthos. Set up unlock again in Kynthos on the PC."
            }
            Refusal::WrongSession => "The account is not signed in on this screen.",
            Refusal::NotOnScreen => "The Windows sign-in screen does not offer this account.",
            Refusal::PasswordMissing => {
                "The Windows password is not saved. Set up unlock again in Kynthos on the PC."
            }
            Refusal::PasswordRejected => {
                "Windows did not take the saved password. If it was changed, set up unlock again in Kynthos on the PC."
            }
            Refusal::BlockedForNow => {
                "The last try did not work. Sign in with your PIN or password this time."
            }
            Refusal::TooManyTries => {
                "The last tries had no good end, so unlocking is paused for a day. Set up unlock again in Kynthos on the PC to use it sooner."
            }
            Refusal::Closed => "The sign-in screen just closed.",
            Refusal::Internal => {
                "The sign-in part had a problem. Sign in with your PIN or password."
            }
        }
    }
}

/// Reads one request line. The time is checked later, by the gate.
pub fn parse(line: &[u8]) -> Result<Pass, Refusal> {
    if line.len() > MAX_LINE {
        return Err(Refusal::BadRequest);
    }
    let line = line.strip_suffix(b"\n").unwrap_or(line);
    // A newer Kynthos may add fields, so the version is read first and on its own.
    #[derive(Deserialize)]
    struct Version {
        v: u32,
    }
    let version: Version = serde_json::from_slice(line).map_err(|_| Refusal::BadRequest)?;
    if version.v != PROTOCOL_VERSION {
        return Err(Refusal::WrongVersion);
    }
    let wire: Wire = serde_json::from_slice(line).map_err(|_| Refusal::BadRequest)?;
    Ok(Pass {
        nonce: nonce_from_hex(&wire.nonce).ok_or(Refusal::BadRequest)?,
        expires_ms: wire.expires,
    })
}

pub fn encode(pass: &Pass) -> Vec<u8> {
    let nonce: String = pass.nonce.iter().map(|b| format!("{b:02x}")).collect();
    let mut line = serde_json::json!({
        "v": PROTOCOL_VERSION,
        "nonce": nonce,
        "expires": pass.expires_ms,
    })
    .to_string()
    .into_bytes();
    line.push(b'\n');
    line
}

fn nonce_from_hex(text: &str) -> Option<Nonce> {
    fn digit(c: u8) -> Option<u8> {
        char::from(c)
            .to_digit(16)
            .and_then(|d| u8::try_from(d).ok())
    }
    let (pairs, rest) = text.as_bytes().as_chunks::<2>();
    if pairs.len() != 32 || !rest.is_empty() {
        return None;
    }
    let mut nonce = [0u8; 32];
    for (out, [high, low]) in nonce.iter_mut().zip(pairs) {
        *out = digit(*high)? << 4 | digit(*low)?;
    }
    Some(nonce)
}

/// The answer to one request.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Reply {
    pub ok: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
}

impl Reply {
    pub fn from_result(result: Result<(), Refusal>) -> Reply {
        Reply {
            ok: result.is_ok(),
            reason: result.err().map(|r| r.code().to_owned()),
        }
    }

    pub fn into_result(self) -> Result<(), Refusal> {
        if self.ok {
            return Ok(());
        }
        Err(self
            .reason
            .as_deref()
            .and_then(Refusal::from_code)
            .unwrap_or(Refusal::Internal))
    }

    pub fn encode(&self) -> Vec<u8> {
        let mut line = serde_json::to_vec(self).unwrap_or_else(|_| br#"{"ok":false}"#.to_vec());
        line.push(b'\n');
        line
    }

    pub fn parse(line: &[u8]) -> Option<Reply> {
        serde_json::from_slice(line).ok()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample() -> Pass {
        let mut nonce = [0xabu8; 32];
        nonce[0] = 0x01;
        Pass {
            nonce,
            expires_ms: 1_766_400_000_000,
        }
    }

    #[test]
    fn a_pass_survives_the_trip() {
        let line = encode(&sample());
        assert!(line.len() < MAX_LINE);
        assert_eq!(line.last(), Some(&b'\n'));
        assert_eq!(parse(&line), Ok(sample()));
    }

    #[test]
    fn bad_lines_are_refused() {
        let nonce = "ab".repeat(32);
        for line in [
            String::new(),
            "hello".into(),
            "{}".into(),
            r#"{"v":1}"#.into(),
            r#"{"v":1,"nonce":"abcd","expires":5}"#.into(),
            format!(r#"{{"v":1,"nonce":"{nonce}0","expires":5}}"#),
            format!(r#"{{"v":1,"nonce":"{}","expires":5}}"#, "zz".repeat(32)),
            format!(r#"{{"v":1,"nonce":"{}","expires":5}}"#, "+1".repeat(32)),
            format!(r#"{{"v":1,"nonce":"{nonce}","expires":-5}}"#),
            format!(r#"{{"v":1,"nonce":"{nonce}","expires":5,"password":"x"}}"#),
            format!(
                r#"{{"v":1,"nonce":"{nonce}","expires":5}}{}"#,
                " ".repeat(600)
            ),
        ] {
            assert_eq!(parse(line.as_bytes()), Err(Refusal::BadRequest), "{line}");
        }
        assert_eq!(parse(&[0xff, 0xfe, 0]), Err(Refusal::BadRequest));
    }

    #[test]
    fn another_version_is_named_as_such() {
        assert_eq!(
            parse(br#"{"v":2,"extra":true}"#),
            Err(Refusal::WrongVersion)
        );
    }

    #[test]
    fn every_reason_survives_the_trip_and_has_words() {
        for refusal in Refusal::ALL {
            let line = Reply::from_result(Err(refusal)).encode();
            assert_eq!(Reply::parse(&line).unwrap().into_result(), Err(refusal));
            assert!(refusal.message().ends_with('.'));
        }
        let ok = Reply::from_result(Ok(())).encode();
        assert_eq!(ok, b"{\"ok\":true}\n");
        assert_eq!(Reply::parse(&ok).unwrap().into_result(), Ok(()));
        let odd = Reply::parse(br#"{"ok":false,"reason":"new thing"}"#).unwrap();
        assert_eq!(odd.into_result(), Err(Refusal::Internal));
    }
}
