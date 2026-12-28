//! What must outlive a restart: wrong tries, so that switching the PC off and on gives nobody new ones.

use kynthos_signin_core::events::{self, Event};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::io;
use std::path::PathBuf;

/// Per public key, so that a phone the owner allows again with a new key starts at zero.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct WrongTries(pub BTreeMap<String, u32>);

pub struct Store {
    tries: PathBuf,
    log: PathBuf,
}

impl Store {
    pub fn new(state: PathBuf, log: PathBuf) -> Store {
        Store {
            tries: state.join("wrong-tries.json"),
            log,
        }
    }

    pub fn note(&self, event: Event) -> io::Result<()> {
        events::add(&self.log, event)
    }

    /// No file means nobody tried. A damaged one is an error, and then nobody gets in.
    pub fn load(&self) -> io::Result<WrongTries> {
        match std::fs::read(&self.tries) {
            Ok(bytes) => serde_json::from_slice(&bytes).map_err(io::Error::other),
            Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(WrongTries::default()),
            Err(error) => Err(error),
        }
    }

    pub fn save(&self, tries: &WrongTries) -> io::Result<()> {
        let fresh = self.tries.with_extension("new");
        std::fs::write(&fresh, serde_json::to_vec(tries)?)?;
        std::fs::rename(&fresh, &self.tries)
    }
}
