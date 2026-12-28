//! Pairing a phone or TV with the streaming engine (not with Kynthos itself).
//! One-time code first: Kynthos asks the host for a code and a random passphrase
//! and hands both to the device, so nobody types a PIN. A PIN is the fallback.
//! The remote crate calls these; the passphrase is returned once and never logged.

use crate::first_login::generate_passphrase;
use kynthos_apollo::client::ApolloClient;
use kynthos_apollo::error::ApolloError;

/// The host says a code is good for about three minutes.
pub const OTP_VALID_SECONDS: u64 = 180;
const MAX_NAME_LENGTH: usize = 48;
const DEFAULT_NAME: &str = "Phone";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OtpPairing {
    pub otp: String,
    pub passphrase: String,
    pub expires_in_seconds: u64,
}

/// A device name the host will accept: no control characters, trimmed, short.
pub fn sanitize_device_name(name: &str) -> String {
    let cleaned: String = name
        .chars()
        .filter(|c| !c.is_control())
        .take(MAX_NAME_LENGTH)
        .collect();
    let cleaned = cleaned.trim();
    if cleaned.is_empty() {
        DEFAULT_NAME.to_string()
    } else {
        cleaned.to_string()
    }
}

pub async fn start_otp(
    client: &ApolloClient,
    device_name: &str,
) -> Result<OtpPairing, ApolloError> {
    let passphrase = generate_passphrase();
    let answer = client
        .create_otp(&passphrase, &sanitize_device_name(device_name))
        .await?;
    Ok(OtpPairing {
        otp: answer.otp,
        passphrase,
        expires_in_seconds: OTP_VALID_SECONDS,
    })
}

/// Returns false when the host had no pairing request waiting for the PIN.
pub async fn submit_pin(
    client: &ApolloClient,
    pin: &str,
    device_name: &str,
) -> Result<bool, ApolloError> {
    client
        .submit_pin(pin.trim(), &sanitize_device_name(device_name))
        .await
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_are_cleaned_and_never_empty() {
        assert_eq!(sanitize_device_name("  Galaxy S24 "), "Galaxy S24");
        assert_eq!(sanitize_device_name("a\u{0}b\nc"), "abc");
        assert_eq!(sanitize_device_name("   "), "Phone");
        assert_eq!(sanitize_device_name(&"x".repeat(200)).len(), 48);
    }
}
