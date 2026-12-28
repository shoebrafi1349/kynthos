//! Comparing accounts and programs.

use std::fmt;

/// A security identifier in its text form, checked and in one spelling.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Sid(String);

impl Sid {
    pub fn parse(text: &str) -> Option<Sid> {
        let mut parts = text.trim().split('-');
        if !parts.next()?.eq_ignore_ascii_case("S") {
            return None;
        }
        let numbers = parts
            .map(|p| {
                let plain = !p.is_empty() && p.bytes().all(|b| b.is_ascii_digit());
                plain.then(|| p.parse::<u64>().ok()).flatten()
            })
            .collect::<Option<Vec<u64>>>()?;
        // Revision, authority, then 1 to 15 parts of 32 bits.
        let [1, authority, rest @ ..] = numbers.as_slice() else {
            return None;
        };
        let fits = *authority < 1 << 48
            && (1..=15).contains(&rest.len())
            && rest.iter().all(|n| u32::try_from(*n).is_ok());
        fits.then(|| {
            let tail: Vec<String> = numbers.iter().map(u64::to_string).collect();
            Sid(format!("S-{}", tail.join("-")))
        })
    }

    /// Accounts of a PC or a classic domain look like S-1-5-21-a-b-c-n. Cloud accounts (S-1-12-1-...) do not.
    pub fn is_person_account(&self) -> bool {
        self.0.starts_with("S-1-5-21-") && self.0.split('-').count() == 8
    }

    pub fn as_str(&self) -> &str {
        &self.0
    }
}

impl fmt::Display for Sid {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.0)
    }
}

/// The full path of a program on a local drive.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct AppPath(String);

impl AppPath {
    pub fn parse(text: &str) -> Option<AppPath> {
        let text = text
            .strip_prefix(r"\\?\")
            .unwrap_or(text)
            .replace('/', r"\");
        let bytes = text.as_bytes();
        let on_drive = bytes.len() > 3
            && bytes[0].is_ascii_alphabetic()
            && bytes[1] == b':'
            && bytes[2] == b'\\';
        if !on_drive || !text.to_ascii_lowercase().ends_with(".exe") {
            return None;
        }
        let clean = text[3..].split('\\').all(|part| {
            !part.is_empty()
                && !part.ends_with(['.', ' '])
                && !part.contains(['<', '>', ':', '"', '|', '?', '*'])
                && !part.contains(char::is_control)
        });
        clean.then_some(AppPath(text))
    }

    pub fn as_str(&self) -> &str {
        &self.0
    }

    /// Windows paths do not care about upper and lower case.
    pub fn is_same(&self, other: &AppPath) -> bool {
        self.0
            .chars()
            .flat_map(char::to_lowercase)
            .eq(other.0.chars().flat_map(char::to_lowercase))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sids_compare_in_one_spelling() {
        let a = Sid::parse("S-1-5-21-1-2-3-1001").unwrap();
        assert_eq!(Some(a.clone()), Sid::parse(" s-1-5-21-1-2-3-01001 "));
        assert_ne!(Some(a.clone()), Sid::parse("S-1-5-21-1-2-3-1002"));
        assert_ne!(Some(a), Sid::parse("S-1-5-21-1-2-3-10010"));
    }

    #[test]
    fn broken_sids_are_refused() {
        for text in [
            "",
            "S",
            "S-1",
            "S-1-5",
            "S-2-5-18",
            "S-1-5-",
            "S-1-5-x",
            "S-1-5-+18",
            "S-1-5-4294967296",
            "S-1-5-21-1-2-3-1001)(A;;GA;;;WD",
            "S-1-5-1-1-1-1-1-1-1-1-1-1-1-1-1-1-1-1",
        ] {
            assert_eq!(Sid::parse(text), None, "{text}");
        }
    }

    #[test]
    fn only_person_accounts_can_be_set_up() {
        assert!(
            Sid::parse("S-1-5-21-1-2-3-1001")
                .unwrap()
                .is_person_account()
        );
        for text in [
            "S-1-5-18",
            "S-1-5-32-544",
            "S-1-12-1-1-2-3-4",
            "S-1-5-21-1-2-3",
        ] {
            assert!(!Sid::parse(text).unwrap().is_person_account(), "{text}");
        }
    }

    #[test]
    fn paths_compare_like_windows_does() {
        let app = AppPath::parse(r"C:\Software\Kynthos\Kynthos.exe").unwrap();
        for same in [
            r"c:\software\kynthos\KYNTHOS.EXE",
            r"\\?\C:\Software\Kynthos\Kynthos.exe",
            "C:/Software/Kynthos/Kynthos.exe",
        ] {
            assert!(app.is_same(&AppPath::parse(same).unwrap()), "{same}");
        }
        for other in [
            r"C:\Software\Kynthos\Kynthos.exe.exe",
            r"C:\Software\Kynthos2\Kynthos.exe",
            r"D:\Software\Kynthos\Kynthos.exe",
        ] {
            assert!(!app.is_same(&AppPath::parse(other).unwrap()), "{other}");
        }
    }

    #[test]
    fn unclear_paths_are_refused() {
        for text in [
            "",
            "Kynthos.exe",
            r"\Kynthos.exe",
            "C:Kynthos.exe",
            r"C:\",
            r"C:\Kynthos.dll",
            r"\\server\share\Kynthos.exe",
            r"\\?\UNC\server\share\Kynthos.exe",
            r"C:\a\..\Kynthos.exe",
            r"C:\a\\Kynthos.exe",
            r"C:\a:b\Kynthos.exe",
            "C:\\a\0\\Kynthos.exe",
        ] {
            assert_eq!(AppPath::parse(text), None, "{text}");
        }
    }
}
