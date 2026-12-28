//! Creating the host's first login without a browser. The username and a long
//! random password come from the operating system's random generator, go
//! straight into Windows Credential Manager and are never logged, returned or
//! written to a file.

use crate::backend::SetupBackend;
use crate::errors::{FailCode, Failure};
use kynthos_apollo::client::ApolloClient;

pub const PASSWORD_LENGTH: usize = 32;
pub const PASSPHRASE_LENGTH: usize = 12;
const ALPHABET: &[u8] = b"ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";

fn random_bytes(n: usize) -> Vec<u8> {
    let mut buf = vec![0u8; n];
    getrandom::fill(&mut buf).expect("the operating system has no random generator");
    buf
}

/// `len` characters from a 56 letter and digit alphabet, no modulo bias
/// (bytes at or above 224 are skipped).
pub fn random_string(len: usize) -> String {
    const LIMIT: u8 = (256 / ALPHABET.len() * ALPHABET.len()) as u8 - 1;
    let mut out = String::with_capacity(len);
    while out.len() < len {
        for b in random_bytes(len * 2) {
            if b <= LIMIT && out.len() < len {
                out.push(ALPHABET[b as usize % ALPHABET.len()] as char);
            }
        }
    }
    out
}

/// A user name like `kynthos-3fa91c`.
pub fn generate_username() -> String {
    let b = random_bytes(3);
    format!("kynthos-{:02x}{:02x}{:02x}", b[0], b[1], b[2])
}

pub fn generate_password() -> String {
    random_string(PASSWORD_LENGTH)
}

/// Passphrase for a one-time pairing code.
pub fn generate_passphrase() -> String {
    random_string(PASSPHRASE_LENGTH)
}

pub struct Login {
    pub username: String,
    pub password: String,
}

pub fn generate_login() -> Login {
    Login {
        username: generate_username(),
        password: generate_password(),
    }
}

const STEP: &str = "login";

/// Makes sure the host has a login Kynthos holds. Idempotent:
/// - host has no login: create one, save it first, then send it to the host;
/// - host has a login and the saved one works: nothing to do;
/// - host has a login we do not hold: `HostHasLogin`.
pub async fn ensure_login<B: SetupBackend>(backend: &B) -> Result<(), Failure> {
    let base = backend.host_base();
    let anon = ApolloClient::with_options(base.clone(), String::new(), String::new(), None)
        .map_err(|e| Failure::with(STEP, FailCode::Internal, e))?;
    let status = anon
        .auth_status()
        .await
        .map_err(|e| Failure::with(STEP, FailCode::HostNotStarting, e))?;

    if status.credentials_configured {
        return check_saved_login(backend, &base).await;
    }

    let login = generate_login();
    backend
        .save_login(&login.username, &login.password)
        .map_err(|e| Failure::with(STEP, FailCode::CredentialStore, e))?;
    if let Err(e) = anon
        .create_first_login(&login.username, &login.password)
        .await
    {
        return settle_after_lost_reply(backend, &base, &anon, &login, e).await;
    }
    sign_in_with(&base, &login.username, &login.password).await
}

/// Why a sign-in failed: the host said the login is wrong, or something else went wrong
/// (network, rate limit, a host that is busy).
#[derive(Debug)]
enum SignInError {
    Rejected,
    Other(String),
}

impl SignInError {
    fn into_failure(self) -> Failure {
        match self {
            SignInError::Rejected => Failure::new(STEP, FailCode::LoginFailed),
            SignInError::Other(d) => Failure::with(STEP, FailCode::LoginFailed, d),
        }
    }
}

/// The host may have stored our login even though its reply never arrived. Never wipe the saved
/// login on a guess: ask the host first.
/// - the saved login works: keep it and carry on (`Ok`);
/// - the host has a login that is not ours: forget ours, `HostHasLogin`;
/// - the host still has no login: forget ours, `LoginFailed` (a retry makes a fresh one);
/// - the host cannot be asked: keep ours (a retry finds out), `LoginFailed`.
async fn settle_after_lost_reply<B: SetupBackend>(
    backend: &B,
    base: &str,
    anon: &ApolloClient,
    login: &Login,
    cause: impl ToString,
) -> Result<(), Failure> {
    let Ok(status) = anon.auth_status().await else {
        return Err(Failure::with(STEP, FailCode::LoginFailed, cause));
    };
    if !status.credentials_configured {
        backend.clear_login();
        return Err(Failure::with(STEP, FailCode::LoginFailed, cause));
    }
    match sign_in_result(base, &login.username, &login.password).await {
        Ok(()) => Ok(()),
        Err(SignInError::Rejected) => {
            backend.clear_login();
            Err(Failure::with(STEP, FailCode::HostHasLogin, cause))
        }
        Err(SignInError::Other(_)) => Err(Failure::with(STEP, FailCode::LoginFailed, cause)),
    }
}

async fn check_saved_login<B: SetupBackend>(backend: &B, base: &str) -> Result<(), Failure> {
    let Some((user, pass)) = backend.load_login() else {
        return Err(Failure::new(STEP, FailCode::HostHasLogin));
    };
    match sign_in_result(base, &user, &pass).await {
        Ok(()) => Ok(()),
        // Only a "wrong login" answer means the host has a login we do not hold; a network
        // problem or a rate limit is just a failed try.
        Err(SignInError::Rejected) => Err(Failure::new(STEP, FailCode::HostHasLogin)),
        Err(other) => Err(other.into_failure()),
    }
}

async fn sign_in_result(base: &str, user: &str, pass: &str) -> Result<(), SignInError> {
    let client =
        ApolloClient::with_options(base.to_string(), user.to_string(), pass.to_string(), None)
            .map_err(|e| SignInError::Other(e.to_string()))?;
    match client.sign_in().await {
        Ok(()) => Ok(()),
        Err(kynthos_apollo::error::ApolloError::Auth(400 | 401 | 403)) => {
            Err(SignInError::Rejected)
        }
        Err(e) => Err(SignInError::Other(e.to_string())),
    }
}

async fn sign_in_with(base: &str, user: &str, pass: &str) -> Result<(), Failure> {
    sign_in_result(base, user, pass)
        .await
        .map_err(SignInError::into_failure)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn passwords_are_long_unique_and_alphanumeric() {
        let a = generate_password();
        let b = generate_password();
        assert!(a.len() >= 24 && a.len() == PASSWORD_LENGTH);
        assert_ne!(a, b);
        assert!(a.chars().all(|c| c.is_ascii_alphanumeric()));
    }

    #[test]
    fn the_alphabet_has_no_lookalikes() {
        for c in "0O1lI".chars() {
            assert!(!ALPHABET.contains(&(c as u8)), "{c}");
        }
    }

    #[test]
    fn every_alphabet_character_shows_up_over_many_draws() {
        let s = random_string(4000);
        for &c in ALPHABET {
            assert!(s.contains(c as char), "{}", c as char);
        }
    }

    #[test]
    fn usernames_look_like_kynthos_and_six_hex() {
        let u = generate_username();
        assert!(u.starts_with("kynthos-") && u.len() == 14);
        assert!(u[8..].chars().all(|c| c.is_ascii_hexdigit()));
        assert_ne!(u, generate_username());
    }

    #[test]
    fn passphrases_meet_the_hosts_minimum() {
        assert!(generate_passphrase().len() >= 4);
    }
}
