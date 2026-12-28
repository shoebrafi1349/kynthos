//! What a phone has to prove: that a fingerprint just released its own key.
//!
//! The phone keeps an EC P-256 key in the Android Keystore that needs a strong fingerprint for every
//! use. It signs a text made of this PC's id, its own id, what it asks for and a random challenge.

use rand::Rng;
use ring::signature::{ECDSA_P256_SHA256_ASN1, UnparsedPublicKey};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::time::{Duration, Instant};

/// How long the phone has to sign a challenge. Its key was already released by then.
pub const CHALLENGE_LIFE: Duration = Duration::from_secs(30);

/// The fixed start of an EC P-256 public key as Android exports it (X.509 SubjectPublicKeyInfo).
const SPKI_PREFIX: [u8; 26] = [
    0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01, 0x06, 0x08, 0x2a,
    0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00,
];
/// An uncompressed point: 0x04, then X and Y.
const POINT_LEN: usize = 65;
/// The longest signature: two 33-byte numbers with their headers.
const MAX_SIGNATURE_LEN: usize = 72;

/// What the phone asks for. It is part of the signed text, so one cannot be used as the other.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Purpose {
    /// This phone just woke the PC. Only counts shortly after the PC really woke up.
    Wake,
    /// The PC was awake and locked, and the person pressed Unlock.
    Press,
}

impl Purpose {
    fn word(self) -> &'static str {
        match self {
            Purpose::Wake => "wake",
            Purpose::Press => "press",
        }
    }
}

pub fn to_hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

pub fn from_hex(text: &str) -> Option<Vec<u8>> {
    if !text.len().is_multiple_of(2) || !text.bytes().all(|b| b.is_ascii_hexdigit()) {
        return None;
    }
    (0..text.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&text[i..i + 2], 16).ok())
        .collect()
}

/// The key as Kynthos stores it (the point, in hex), from what the phone sends (the whole exported key,
/// in hex). `None` for any other kind of key.
pub fn parse_public_key(hex: &str) -> Option<String> {
    let bytes = from_hex(hex)?;
    let point = bytes.strip_prefix(&SPKI_PREFIX)?;
    (point.len() == POINT_LEN && point[0] == 4).then(|| to_hex(point))
}

/// Twenty digits made from the key. The phone works out the same number from its own key, so the owner
/// can see that the switch belongs to the phone in their hand and not to somebody with its token. Long
/// enough that nobody can search for another key with the same number.
pub fn check_number(point_hex: &str) -> String {
    let digest = Sha256::digest(from_hex(point_hex).unwrap_or_default());
    let number = digest[..16]
        .iter()
        .fold(0u128, |acc, b| (acc << 8) | u128::from(*b))
        % 100_000_000_000_000_000_000;
    let digits = format!("{number:020}");
    let groups: Vec<&str> = (0..5).map(|i| &digits[i * 4..i * 4 + 4]).collect();
    groups.join(" ")
}

/// The exact text the phone signs.
pub fn message(pc_id: &str, phone_id: &str, purpose: Purpose, challenge: &str) -> String {
    format!(
        "kynthos-unlock-v1\npc={pc_id}\nphone={phone_id}\npurpose={}\nchallenge={challenge}",
        purpose.word()
    )
}

pub fn verify(point_hex: &str, message: &str, signature_hex: &str) -> bool {
    let (Some(point), Some(signature)) = (from_hex(point_hex), from_hex(signature_hex)) else {
        return false;
    };
    signature.len() <= MAX_SIGNATURE_LEN
        && UnparsedPublicKey::new(&ECDSA_P256_SHA256_ASN1, point)
            .verify(message.as_bytes(), &signature)
            .is_ok()
}

/// Takes as long for a near miss as for a wrong first letter.
fn constant_time_eq(a: &str, b: &str) -> bool {
    a.len() == b.len()
        && a.bytes()
            .zip(b.bytes())
            .fold(0u8, |acc, (x, y)| acc | (x ^ y))
            == 0
}

struct Pending {
    challenge: String,
    purpose: Purpose,
    made: Instant,
}

/// The open challenges: at most one per phone, each works once.
#[derive(Default)]
pub struct Challenges(HashMap<String, Pending>);

impl Challenges {
    /// A new challenge for this phone. An older one stops working.
    pub fn issue(&mut self, phone_id: &str, purpose: Purpose, now: Instant) -> String {
        let bytes: [u8; 32] = rand::rng().random();
        let challenge = to_hex(&bytes);
        self.0.insert(
            phone_id.to_string(),
            Pending {
                challenge: challenge.clone(),
                purpose,
                made: now,
            },
        );
        challenge
    }

    /// Uses the phone's challenge up, whatever comes of it. `None` when it is not the open one or is
    /// too old.
    pub fn take(&mut self, phone_id: &str, challenge: &str, now: Instant) -> Option<Purpose> {
        let pending = self.0.remove(phone_id)?;
        let fresh = now.saturating_duration_since(pending.made) <= CHALLENGE_LIFE;
        (fresh && constant_time_eq(&pending.challenge, challenge)).then_some(pending.purpose)
    }
}

#[cfg(any(test, feature = "test-key"))]
pub mod test_key {
    use super::{SPKI_PREFIX, to_hex};
    use ring::rand::SystemRandom;
    use ring::signature::{ECDSA_P256_SHA256_ASN1_SIGNING, EcdsaKeyPair, KeyPair};

    /// A phone's key, without a phone.
    pub struct TestKey(EcdsaKeyPair);

    impl TestKey {
        #[allow(clippy::new_without_default)] // every key is a new random one
        pub fn new() -> Self {
            let rng = SystemRandom::new();
            let alg = &ECDSA_P256_SHA256_ASN1_SIGNING;
            let doc = EcdsaKeyPair::generate_pkcs8(alg, &rng).unwrap();
            Self(EcdsaKeyPair::from_pkcs8(alg, doc.as_ref(), &rng).unwrap())
        }

        /// As Android's `PublicKey.getEncoded()` gives it.
        pub fn public_hex(&self) -> String {
            to_hex(&[&SPKI_PREFIX, self.0.public_key().as_ref()].concat())
        }

        pub fn sign(&self, message: &str) -> String {
            let signature = self
                .0
                .sign(&SystemRandom::new(), message.as_bytes())
                .unwrap();
            to_hex(signature.as_ref())
        }
    }
}

#[cfg(test)]
mod tests {
    use super::test_key::TestKey;
    use super::*;

    #[test]
    fn a_signature_counts_only_for_its_own_text_and_key() {
        let (key, other) = (TestKey::new(), TestKey::new());
        let point = parse_public_key(&key.public_hex()).unwrap();
        let text = message("pc1", "phone1", Purpose::Wake, "aa");
        let signature = key.sign(&text);
        assert!(verify(&point, &text, &signature));
        for changed in [
            message("pc2", "phone1", Purpose::Wake, "aa"),
            message("pc1", "phone2", Purpose::Wake, "aa"),
            message("pc1", "phone1", Purpose::Press, "aa"),
            message("pc1", "phone1", Purpose::Wake, "ab"),
        ] {
            assert!(!verify(&point, &changed, &signature), "{changed}");
        }
        assert!(!verify(&point, &text, &other.sign(&text)));
        for junk in ["", "zz", "00", &"00".repeat(500)] {
            assert!(!verify(&point, &text, junk));
        }
    }

    #[test]
    fn only_a_p256_key_is_taken() {
        let good = TestKey::new().public_hex();
        assert_eq!(parse_public_key(&good).unwrap().len(), POINT_LEN * 2);
        assert_eq!(parse_public_key(&good[..good.len() - 2]), None);
        assert_eq!(parse_public_key(&format!("{good}00")), None);
        assert_eq!(parse_public_key(&good.replacen("3059", "3058", 1)), None);
        assert_eq!(parse_public_key("not hex"), None);
        assert_eq!(parse_public_key("é"), None);
    }

    #[test]
    fn a_challenge_works_once_for_one_phone_and_not_for_long() {
        let mut open = Challenges::default();
        let start = Instant::now();
        let a = open.issue("a", Purpose::Wake, start);
        assert_eq!(a.len(), 64);
        assert_eq!(open.take("b", &a, start), None);
        assert_eq!(open.take("a", &a, start), Some(Purpose::Wake));
        assert_eq!(open.take("a", &a, start), None, "used up");

        let old = open.issue("a", Purpose::Press, start);
        let new = open.issue("a", Purpose::Press, start);
        assert_ne!(old, new);
        assert_eq!(open.take("a", &old, start), None, "replaced");
        assert_eq!(open.take("a", &new, start), None, "a wrong try uses it up");

        let late = open.issue("a", Purpose::Press, start);
        let after = start + CHALLENGE_LIFE + Duration::from_millis(1);
        assert_eq!(open.take("a", &late, after), None);
    }

    /// The phone's unit test has the same key, number and text (`KynthosUnlockProofTest`).
    #[test]
    fn the_check_number_and_text_match_the_phone() {
        let point = format!("04{}{}", "11".repeat(32), "22".repeat(32));
        assert_eq!(check_number(&point), CHECK_NUMBER_OF_SAMPLE);
        assert_eq!(
            message("pc", "phone", Purpose::Press, "c0"),
            "kynthos-unlock-v1\npc=pc\nphone=phone\npurpose=press\nchallenge=c0"
        );
    }
    const CHECK_NUMBER_OF_SAMPLE: &str = "2036 5226 5746 3404 3913";
}
