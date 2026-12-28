//! The matching number: a 4 digit number the PC and the device each work out on their own and
//! the person compares before clicking Allow. A device that talks to the wrong PC (a rogue one
//! with its own certificate) works out a different number from the one the real PC shows.
//!
//! `number = first 4 bytes of SHA-256("Kynthos pairing v1\n" + fp + "\n" + secret)` as a big-endian
//! number, modulo 10000, shown with leading zeros.
//!
//! * `fp`: the SHA-256 of the PC's TLS certificate as 64 lowercase hex characters, as seen by the
//!   device on its connection. Empty text when the connection is not TLS (Tailscale, localhost).
//! * `secret`: the 6 digit pairing code the person typed or scanned when there is one, otherwise
//!   the request `nonce` the device chose.

use sha2::{Digest, Sha256};

const DOMAIN: &str = "Kynthos pairing v1\n";

/// The 4 digit number for this connection and secret.
pub fn pairing_number(fp: &str, secret: &str) -> String {
    let mut h = Sha256::new();
    h.update(DOMAIN.as_bytes());
    h.update(fp.to_ascii_lowercase().as_bytes());
    h.update(b"\n");
    h.update(secret.as_bytes());
    let d = h.finalize();
    let n = u32::from_be_bytes([d[0], d[1], d[2], d[3]]) % 10_000;
    format!("{n:04}")
}

const DOMAIN_V2: &str = "Kynthos pairing v2\n";
const COMMIT_DOMAIN: &str = "Kynthos commit v1\n";

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

/// `commit = lowercase hex SHA-256("Kynthos commit v1\n" + nonce)` (docs/pairing-v2-spec.md).
pub fn commit_hex(nonce: &str) -> String {
    let mut h = Sha256::new();
    h.update(COMMIT_DOMAIN.as_bytes());
    h.update(nonce.as_bytes());
    hex(&h.finalize())
}

/// A commit as the device sends it: 64 lowercase hex characters.
pub fn valid_commit(text: &str) -> bool {
    text.len() == 64 && text.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'))
}

/// The v2.1 number of the request flow: the nonce was committed before `pc_random` existed.
///
/// `first 4 bytes of SHA-256("Kynthos pairing v2\n" + fp + "\n" + nonce + "\n" + pc_random)`,
/// big-endian, modulo 1,000,000, 6 digits (docs/pairing-v2-spec.md, v2.1). The code flow keeps
/// the 4 digit `pairing_number`.
pub fn pairing_number_v2(fp: &str, nonce: &str, pc_random: &str) -> String {
    let mut h = Sha256::new();
    h.update(DOMAIN_V2.as_bytes());
    h.update(fp.to_ascii_lowercase().as_bytes());
    h.update(b"\n");
    h.update(nonce.as_bytes());
    h.update(b"\n");
    h.update(pc_random.as_bytes());
    let d = h.finalize();
    let n = u32::from_be_bytes([d[0], d[1], d[2], d[3]]) % 1_000_000;
    format!("{n:06}")
}

/// A number typed or clicked by the person, with stray spaces ignored.
pub fn clean_number(text: &str) -> String {
    text.chars().filter(|c| !c.is_whitespace()).collect()
}

/// Whether `text` (already cleaned) has the shape of a v2.1 number: exactly 6 digits.
pub fn is_v2_number_shape(text: &str) -> bool {
    text.len() == 6 && text.bytes().all(|b| b.is_ascii_digit())
}

#[cfg(test)]
mod tests {
    use super::*;

    const FP: &str = "6da8bcdb0d45a214cae0e8a88c2987ad48dec134bf04dffb9c05f1354c02b0b4";

    #[test]
    fn the_number_is_four_digits_and_stable() {
        let a = pairing_number(FP, "482917");
        assert_eq!(a.len(), 4);
        assert!(a.bytes().all(|b| b.is_ascii_digit()));
        assert_eq!(a, pairing_number(FP, "482917"));
    }

    #[test]
    fn a_known_vector_pins_the_algorithm_for_the_other_side() {
        // The Android app must produce exactly this (docs/family-edition-http.md).
        assert_eq!(
            pairing_number(FP, "482917"),
            pairing_number(&FP.to_uppercase(), "482917")
        );
        let n = pairing_number("", "k3J9x2Qw7Lm1");
        assert_eq!(n, pairing_number("", "k3J9x2Qw7Lm1"));
        assert_eq!(pairing_number(FP, "482917"), VECTOR_FP_CODE);
        assert_eq!(pairing_number("", "k3J9x2Qw7Lm1"), VECTOR_NO_FP_NONCE);
    }

    // Computed once with an independent implementation (python hashlib) and pasted here.
    const VECTOR_FP_CODE: &str = "8294";
    const VECTOR_NO_FP_NONCE: &str = "0881";

    #[test]
    fn a_different_certificate_or_secret_gives_another_number_almost_always() {
        let mut same = 0;
        for i in 0..200 {
            let other = format!("{:064x}", i + 1);
            if pairing_number(&other, "482917") == pairing_number(FP, "482917") {
                same += 1;
            }
        }
        assert!(same <= 2, "{same} of 200 collided");
        assert_ne!(pairing_number(FP, "482917"), pairing_number(FP, "482918"));
    }

    const PC_RANDOM: &str = "00112233445566778899aabbccddeeff";

    #[test]
    fn the_v2_1_vectors_of_the_spec_pass_exactly() {
        let long = "Zq81_mP4-aa7Xw0LkN3d2Rtv";
        let k = "k3J9x2Qw7Lm1Rt5Yp8Vb4Nc6";
        assert_eq!(pairing_number_v2(FP, k, PC_RANDOM), "317076");
        assert_eq!(pairing_number_v2(FP, long, PC_RANDOM), "387516");
        assert_eq!(pairing_number_v2("", k, PC_RANDOM), "533943");
        let other = "ffeeddccbbaa99887766554433221100";
        assert_eq!(pairing_number_v2(FP, k, other), "897579");
    }

    #[test]
    fn the_v2_number_has_six_digits_with_leading_zeros_kept() {
        for i in 0..300 {
            let n = pairing_number_v2(FP, &format!("nonce-{i:020}"), PC_RANDOM);
            assert_eq!(n.len(), 6);
            assert!(n.bytes().all(|b| b.is_ascii_digit()));
        }
    }

    #[test]
    fn the_commit_vectors_of_the_spec_pass_exactly() {
        assert_eq!(
            commit_hex("k3J9x2Qw7Lm1Rt5Yp8Vb4Nc6"),
            "b1668e272ff7149f70355fc037e98b254176e7e37d31037d486b34a23d23fec5"
        );
        assert_eq!(
            commit_hex("Zq81_mP4-aa7Xw0LkN3d2Rtv"),
            "431f946ca7e18078d5942a4387f6fc7a62d4a661cbc08ef6bb1b63f4f2795459"
        );
    }

    #[test]
    fn only_64_lowercase_hex_is_a_commit() {
        assert!(valid_commit(&commit_hex("k3J9x2Qw7Lm1")));
        assert!(!valid_commit(&commit_hex("k3J9x2Qw7Lm1").to_uppercase()));
        assert!(!valid_commit("abc"));
        assert!(!valid_commit(&"g".repeat(64)));
    }

    #[test]
    fn typed_numbers_ignore_spaces() {
        assert_eq!(clean_number(" 04 82 "), "0482");
        assert_eq!(clean_number("317 076"), "317076");
        assert!(is_v2_number_shape("317076"));
        assert!(!is_v2_number_shape("2936"));
        assert!(!is_v2_number_shape("29368a"));
    }
}
