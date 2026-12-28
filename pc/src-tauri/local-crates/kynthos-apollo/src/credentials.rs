//! Secrets live in Windows Credential Manager, never in the JSON settings.

use crate::error::ApolloError;

const SERVICE: &str = "kynthos";
/// Where older versions kept the same entries. Copied to [`SERVICE`] on start and still read as a
/// fallback; never changed or deleted, so an older Kynthos keeps working.
const OLD_SERVICE: &str = "fit-launcher-personal";
const APOLLO_USER: &str = "apollo-username";
const APOLLO_PASSWORD: &str = "apollo-password";
const STEAMGRIDDB_KEY: &str = "steamgriddb-api-key";
const VIBEPOLLO_TOKEN: &str = "vibepollo-token";
const APOLLO_READ_TOKEN: &str = "apollo-token";
const LAN_TLS_KEY: &str = "kynthos-lan-tls-key";
const WAKE_RELAY_TOKEN: &str = "kynthos-wake-relay-token";
/// Every secret the app keeps.
const ENTRIES: &[&str] = &[
    APOLLO_USER,
    APOLLO_PASSWORD,
    STEAMGRIDDB_KEY,
    VIBEPOLLO_TOKEN,
    APOLLO_READ_TOKEN,
    LAN_TLS_KEY,
    WAKE_RELAY_TOKEN,
];
/// Credential Manager names the retired Supabase relay used.
const RETIRED_RELAY_ENTRIES: [&str; 4] = [
    "kynthos-relay-url",
    "kynthos-relay-key",
    "kynthos-relay-device-id",
    "kynthos-relay-secret",
];

/// One place for secrets; a trait so the old-name rules can be tested without Windows.
trait Store {
    fn read(&self, service: &str, name: &str) -> Result<Option<String>, ApolloError>;
    fn write(&self, service: &str, name: &str, value: &str) -> Result<(), ApolloError>;
    fn delete(&self, service: &str, name: &str) -> Result<(), ApolloError>;
}

struct Windows;

fn entry(service: &str, name: &str) -> Result<keyring::Entry, ApolloError> {
    keyring::Entry::new(service, name).map_err(|e| ApolloError::Keyring(e.to_string()))
}

impl Store for Windows {
    fn read(&self, service: &str, name: &str) -> Result<Option<String>, ApolloError> {
        match entry(service, name)?.get_password() {
            Ok(v) => Ok(Some(v)),
            Err(keyring::Error::NoEntry) => Ok(None),
            Err(e) => Err(ApolloError::Keyring(e.to_string())),
        }
    }

    fn write(&self, service: &str, name: &str, value: &str) -> Result<(), ApolloError> {
        entry(service, name)?
            .set_password(value)
            .map_err(|e| ApolloError::Keyring(e.to_string()))
    }

    fn delete(&self, service: &str, name: &str) -> Result<(), ApolloError> {
        match entry(service, name)?.delete_credential() {
            Ok(()) | Err(keyring::Error::NoEntry) => Ok(()),
            Err(e) => Err(ApolloError::Keyring(e.to_string())),
        }
    }
}

/// The new entry wins; an empty one means "removed here", so the old one must not come back.
fn get_from(store: &impl Store, name: &str) -> Result<Option<String>, ApolloError> {
    let found = match store.read(SERVICE, name)? {
        Some(v) => Some(v),
        None => store.read(OLD_SERVICE, name)?,
    };
    Ok(found.filter(|v| !v.is_empty()))
}

/// An empty value removes the secret. While an old entry exists, an empty new one stays behind.
fn set_in(store: &impl Store, name: &str, value: &str) -> Result<(), ApolloError> {
    if value.is_empty() && store.read(OLD_SERVICE, name)?.is_none() {
        return store.delete(SERVICE, name);
    }
    store.write(SERVICE, name, value)
}

fn copy_old(store: &impl Store) -> Result<usize, ApolloError> {
    let mut copied = 0;
    for name in ENTRIES {
        if store.read(SERVICE, name)?.is_none()
            && let Some(value) = store.read(OLD_SERVICE, name)?
        {
            store.write(SERVICE, name, &value)?;
            copied += 1;
        }
    }
    Ok(copied)
}

/// Copies the secrets an older Kynthos saved to the new names. Returns how many were copied.
pub fn copy_old_entries() -> Result<usize, ApolloError> {
    copy_old(&Windows)
}

fn get(name: &str) -> Result<Option<String>, ApolloError> {
    get_from(&Windows, name)
}

fn set(name: &str, value: &str) -> Result<(), ApolloError> {
    set_in(&Windows, name, value)
}

pub fn apollo_login() -> Result<(String, String), ApolloError> {
    let user = get(APOLLO_USER)?.ok_or(ApolloError::MissingCredential("Host login"))?;
    let pass = get(APOLLO_PASSWORD)?.ok_or(ApolloError::MissingCredential("Host login"))?;
    Ok((user, pass))
}

pub fn set_apollo_login(username: &str, password: &str) -> Result<(), ApolloError> {
    set(APOLLO_USER, username)?;
    set(APOLLO_PASSWORD, password)
}

pub fn vibepollo_token() -> Result<Option<String>, ApolloError> {
    get(VIBEPOLLO_TOKEN)
}

pub fn set_vibepollo_token(token: &str) -> Result<(), ApolloError> {
    set(VIBEPOLLO_TOKEN, token)
}

pub fn token_saved() -> bool {
    vibepollo_token().unwrap_or(None).is_some()
}


pub fn steamgriddb_key() -> Result<String, ApolloError> {
    get(STEAMGRIDDB_KEY)?.ok_or(ApolloError::MissingCredential("SteamGridDB API key"))
}

pub fn set_steamgriddb_key(key: &str) -> Result<(), ApolloError> {
    set(STEAMGRIDDB_KEY, key)
}

/// Which secrets are present, without revealing them.
pub fn status() -> (bool, bool) {
    let apollo = apollo_login().is_ok();
    let sgdb = steamgriddb_key().is_ok();
    (apollo, sgdb)
}

/// Private key (base64 PKCS#8) of this PC's home-network TLS certificate. Per install; the
/// certificate itself is public and lives in `remote\lan-cert.der`.
pub fn lan_tls_key() -> Result<Option<String>, ApolloError> {
    get(LAN_TLS_KEY)
}

pub fn set_lan_tls_key(key: &str) -> Result<(), ApolloError> {
    set(LAN_TLS_KEY, key)
}

/// The read-only host token (Credential Manager target `apollo-token.kynthos`).
pub fn read_token() -> Result<Option<String>, ApolloError> {
    get(APOLLO_READ_TOKEN)
}

pub fn set_read_token(token: &str) -> Result<(), ApolloError> {
    set(APOLLO_READ_TOKEN, token)
}

pub fn read_token_saved() -> bool {
    read_token().unwrap_or(None).is_some()
}

/// Deletes the entries the retired Supabase relay left in Credential Manager (best effort).
pub fn clear_retired_relay_entries() {
    for name in RETIRED_RELAY_ENTRIES {
        // Retired secrets, deleted under both names (older versions already delete them).
        let _ = Windows.delete(SERVICE, name);
        let _ = Windows.delete(OLD_SERVICE, name);
    }
}


/// The shared token of the home-server wake relay, handed to paired phones (Credential Manager
/// target `kynthos-wake-relay-token.kynthos`).
pub fn wake_relay_token() -> Result<Option<String>, ApolloError> {
    get(WAKE_RELAY_TOKEN)
}

/// An empty token deletes the entry.
pub fn set_wake_relay_token(token: &str) -> Result<(), ApolloError> {
    set(WAKE_RELAY_TOKEN, token)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{cell::RefCell, collections::BTreeMap};

    #[derive(Default)]
    struct Fake(RefCell<BTreeMap<(String, String), String>>);

    impl Store for Fake {
        fn read(&self, s: &str, n: &str) -> Result<Option<String>, ApolloError> {
            Ok(self.0.borrow().get(&(s.into(), n.into())).cloned())
        }
        fn write(&self, s: &str, n: &str, v: &str) -> Result<(), ApolloError> {
            self.0.borrow_mut().insert((s.into(), n.into()), v.into());
            Ok(())
        }
        fn delete(&self, s: &str, n: &str) -> Result<(), ApolloError> {
            self.0.borrow_mut().remove(&(s.into(), n.into()));
            Ok(())
        }
    }

    #[test]
    fn old_entries_are_read_copied_and_kept() {
        let store = Fake::default();
        store.write(OLD_SERVICE, STEAMGRIDDB_KEY, "old").unwrap();
        assert_eq!(
            get_from(&store, STEAMGRIDDB_KEY).unwrap().as_deref(),
            Some("old")
        );
        assert_eq!(copy_old(&store).unwrap(), 1);
        assert_eq!(copy_old(&store).unwrap(), 0);
        assert_eq!(
            store.read(SERVICE, STEAMGRIDDB_KEY).unwrap().as_deref(),
            Some("old")
        );
        assert!(store.read(OLD_SERVICE, STEAMGRIDDB_KEY).unwrap().is_some());
    }

    #[test]
    fn a_removed_secret_does_not_come_back_from_the_old_name() {
        let store = Fake::default();
        store.write(OLD_SERVICE, VIBEPOLLO_TOKEN, "old").unwrap();
        set_in(&store, VIBEPOLLO_TOKEN, "").unwrap();
        assert_eq!(get_from(&store, VIBEPOLLO_TOKEN).unwrap(), None);
        assert_eq!(copy_old(&store).unwrap(), 0);
        assert!(store.read(OLD_SERVICE, VIBEPOLLO_TOKEN).unwrap().is_some());
    }

    #[test]
    fn removing_a_secret_with_no_old_entry_deletes_it() {
        let store = Fake::default();
        set_in(&store, LAN_TLS_KEY, "new").unwrap();
        set_in(&store, LAN_TLS_KEY, "").unwrap();
        assert!(store.0.borrow().is_empty());
    }
}
