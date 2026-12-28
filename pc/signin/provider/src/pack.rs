//! The sign-in message for Windows: a KERB_INTERACTIVE_UNLOCK_LOGON with its text behind it, in one block.

use std::mem::{offset_of, size_of};

use kynthos_signin_core::secret::Secret;
use windows::Win32::Security::Authentication::Identity::{
    KERB_INTERACTIVE_LOGON, KERB_INTERACTIVE_UNLOCK_LOGON, KERB_LOGON_SUBMIT_TYPE,
    LSA_UNICODE_STRING,
};
use zeroize::Zeroizing;

const HEAD: usize = size_of::<KERB_INTERACTIVE_UNLOCK_LOGON>();

// The block is written by hand, so make sure that it looks like the C structure.
const _: () = {
    assert!(HEAD == 64);
    assert!(offset_of!(KERB_INTERACTIVE_UNLOCK_LOGON, Logon) == 0);
    assert!(offset_of!(KERB_INTERACTIVE_LOGON, MessageType) == 0);
    assert!(offset_of!(KERB_INTERACTIVE_LOGON, LogonDomainName) == 8);
    assert!(offset_of!(KERB_INTERACTIVE_LOGON, UserName) == 24);
    assert!(offset_of!(KERB_INTERACTIVE_LOGON, Password) == 40);
    assert!(offset_of!(LSA_UNICODE_STRING, MaximumLength) == 2);
    assert!(offset_of!(LSA_UNICODE_STRING, Buffer) == 8);
};

/// `None` when a text is too long for the format.
///
/// The text positions count from the start of the block, as in Microsoft's sample (KerbInteractiveUnlockLogonPack).
/// The LogonId at the end stays zero, also as in the sample.
pub fn pack(
    kind: KERB_LOGON_SUBMIT_TYPE,
    domain: &str,
    user: &str,
    password: &Secret,
) -> Option<Zeroizing<Vec<u8>>> {
    let domain: Vec<u16> = domain.encode_utf16().collect();
    let user: Vec<u16> = user.encode_utf16().collect();
    let texts: [(usize, &[u16]); 3] = [(8, &domain), (24, &user), (40, password)];

    let total = HEAD
        + texts
            .iter()
            .map(|(_, text)| size_of_val(*text))
            .sum::<usize>();
    // Made in its full size at once, so no half copy with the password is left behind by growing.
    let mut block = Zeroizing::new(vec![0u8; total]);
    block[..4].copy_from_slice(&kind.0.to_le_bytes());
    let mut at = HEAD;
    for (field, text) in texts {
        let bytes = u16::try_from(size_of_val(text)).ok()?;
        block[field..field + 2].copy_from_slice(&bytes.to_le_bytes());
        block[field + 2..field + 4].copy_from_slice(&bytes.to_le_bytes());
        block[field + 8..field + 16].copy_from_slice(&(at as u64).to_le_bytes());
        for (out, unit) in block[at..].as_chunks_mut::<2>().0.iter_mut().zip(text) {
            *out = unit.to_le_bytes();
        }
        at += usize::from(bytes);
    }
    Some(block)
}

#[cfg(test)]
mod tests {
    use super::*;
    use windows::Win32::Security::Authentication::Identity::{
        KerbInteractiveLogon, KerbWorkstationUnlockLogon,
    };

    fn text(block: &[u8], field: usize) -> String {
        let number = |at: usize, n: usize| {
            block[at..at + n]
                .iter()
                .rev()
                .fold(0usize, |sum, b| sum << 8 | usize::from(*b))
        };
        assert_eq!(number(field, 2), number(field + 2, 2));
        let start = number(field + 8, 8);
        let units: Vec<u16> = block[start..start + number(field, 2)]
            .as_chunks::<2>()
            .0
            .iter()
            .map(|p| u16::from_le_bytes(*p))
            .collect();
        String::from_utf16(&units).unwrap()
    }

    #[test]
    fn the_block_holds_all_three_texts() {
        let password = Zeroizing::new("p\u{e4}ss \u{1f511}".encode_utf16().collect::<Vec<u16>>());
        let block = pack(KerbWorkstationUnlockLogon, "MY-PC", "Sam Rivers", &password).unwrap();
        assert_eq!(block[..4], 7i32.to_le_bytes());
        assert_eq!(text(&block, 8), "MY-PC");
        assert_eq!(text(&block, 24), "Sam Rivers");
        assert_eq!(text(&block, 40), "p\u{e4}ss \u{1f511}");
        assert_eq!(block[56..64], [0; 8]);
        assert_eq!(block.len(), 64 + 2 * (5 + 10 + 7));

        let block = pack(KerbInteractiveLogon, "", "u", &password).unwrap();
        assert_eq!(block[..4], 2i32.to_le_bytes());
        assert_eq!(text(&block, 8), "");
    }

    #[test]
    fn too_long_texts_are_refused() {
        let password = Zeroizing::new(vec![65u16; 40_000]);
        assert!(pack(KerbInteractiveLogon, "a", "b", &password).is_none());
    }
}
