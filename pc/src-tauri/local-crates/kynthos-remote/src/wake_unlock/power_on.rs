//! The first sign-in after a start: works out which phones may do it, and asks the setup program, with
//! administrator rights, to write that list for the power-on service (`pc/signin/wake`).
//!
//! What is really there is read back from Windows (`SignIn::power_on`), never remembered here.

use super::engine::Engine;
use super::machine::PowerOn;
use super::setup::{Job, Outcome};
use crate::auth::{DeviceRole, PairedDevice};
use kynthos_signin_core::trust::{MAX_PHONES, Trust, TrustedPhone};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::Mutex;

/// One change at a time: each one replaces the whole list.
static CHANGING: Mutex<()> = Mutex::new(());

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Wish<'a> {
    Add(&'a str),
    Away(bool),
    /// Only takes out phones that may not unlock any more.
    Tidy,
    Drop(&'a str),
}

/// What only the running app knows.
pub struct Facts {
    pub devices: Vec<PairedDevice>,
    pub token_hashes: HashMap<String, String>,
    pub pc_id: String,
    pub pc_name: String,
    pub pc_kind: String,
    pub app_version: String,
    pub port: u16,
    pub home_network: bool,
    /// The certificate and its key.
    pub pair: Result<(String, String), String>,
    /// Where the list lies while the setup program reads it.
    pub list_file: PathBuf,
}

/// The new list; `None` when no phone is left on it.
fn wanted(
    engine: &Engine,
    facts: &Facts,
    now: &PowerOn,
    wish: Wish,
) -> Result<Option<Trust>, String> {
    let on_it = |id: &str| match wish {
        Wish::Add(add) if add == id => true,
        Wish::Drop(gone) if gone == id => false,
        _ => now.phones.iter().any(|p| p.id == id),
    };
    let phones: Vec<TrustedPhone> = facts
        .devices
        .iter()
        .filter(|d| d.role == DeviceRole::Phone && on_it(&d.id))
        .filter_map(|d| {
            Some(TrustedPhone {
                id: d.id.clone(),
                name: d.name.clone(),
                token_hash: facts.token_hashes.get(&d.id)?.clone(),
                key: engine.allowed_key(&d.id)?,
            })
        })
        .collect();
    if let Wish::Add(id) = wish
        && !phones.iter().any(|p| p.id == id)
    {
        return Err("Let this phone unlock the PC first.".into());
    }
    if phones.is_empty() {
        return Ok(None);
    }
    if phones.len() > MAX_PHONES {
        return Err("That is too many phones.".into());
    }
    let ready = if facts.home_network {
        facts.pair.clone()
    } else {
        Err("Turn on the home network under Devices first.".into())
    };
    let (cert, cert_key) = match (ready, wish) {
        (Ok(pair), _) => pair,
        (Err(why), Wish::Add(_) | Wish::Away(true)) => return Err(why),
        // Taking a phone away must always work. Without a new list the only safe one is none.
        (Err(why), _) => {
            tracing::warn!("no phone can do the first sign-in now: {why}");
            return Ok(None);
        }
    };
    Ok(Some(Trust {
        pc_id: facts.pc_id.clone(),
        pc_name: facts.pc_name.clone(),
        pc_kind: facts.pc_kind.clone(),
        app_version: facts.app_version.clone(),
        port: facts.port,
        cert,
        cert_key,
        away: if let Wish::Away(away) = wish {
            away
        } else {
            now.away
        },
        phones,
    }))
}

/// The list holds a private key, so it goes away again however this ends.
struct ShortLived<'a>(&'a Path);

impl Drop for ShortLived<'_> {
    fn drop(&mut self) {
        if let Err(e) = std::fs::remove_file(self.0)
            && e.kind() != std::io::ErrorKind::NotFound
        {
            tracing::error!("the power-on list could not be deleted: {e}");
        }
    }
}

/// `run` starts the setup program and waits for it.
pub fn change(
    engine: &Engine,
    facts: &Facts,
    wish: Wish,
    run: impl FnOnce(&Job) -> Outcome,
) -> Outcome {
    let _one = CHANGING.lock().unwrap_or_else(|e| e.into_inner());
    let sign_in = engine.sign_in();
    if sign_in.power_on.is_none() && !matches!(wish, Wish::Add(_)) {
        return Outcome::Done;
    }
    if !sign_in.installed && matches!(wish, Wish::Add(_)) {
        return Outcome::Failed("Turn on Wake and unlock first.".into());
    }
    let list = match wanted(engine, facts, &sign_in.power_on.unwrap_or_default(), wish) {
        Ok(Some(list)) => list,
        Ok(None) => return run(&Job::PowerOff),
        Err(why) => return Outcome::Failed(why),
    };
    let _gone_after = ShortLived(&facts.list_file);
    let write = || -> std::io::Result<String> {
        let bytes = serde_json::to_vec(&list)?;
        std::fs::write(&facts.list_file, &bytes)?;
        Ok(super::proof::to_hex(&Sha256::digest(&bytes)))
    };
    match write() {
        Ok(sha256) => run(&Job::PowerOn {
            list: facts.list_file.clone(),
            sha256,
        }),
        Err(e) => Outcome::Failed(format!("Kynthos could not write the power-on list ({e}).")),
    }
}

#[cfg(test)]
mod tests {
    use super::super::machine::{Machine, PowerOnPhone, SignIn};
    use super::super::proof::{check_number, parse_public_key, test_key::TestKey};
    use super::super::store::Files;
    use super::*;
    use crate::auth::DeviceStore;
    use std::sync::Arc;
    use std::time::{Duration, Instant};

    struct Pc(Mutex<SignIn>);

    impl Machine for Pc {
        fn sign_in(&self) -> SignIn {
            self.0.lock().unwrap().clone()
        }
        fn send_pass(&self) -> Result<(), String> {
            panic!("no pass may be sent")
        }
        fn locked(&self) -> Option<bool> {
            Some(false)
        }
        fn lock(&self) -> Result<(), String> {
            panic!("nothing may lock")
        }
        fn since_wake(&self) -> Option<Duration> {
            None
        }
        fn wait(&self, _: Duration) {}
        fn folder_problem(&self) -> Option<String> {
            None
        }
    }

    struct Scene {
        pc: Arc<Pc>,
        engine: Engine,
        facts: Facts,
        id: String,
        number: String,
    }

    fn scene(name: &str) -> Scene {
        let mut store = DeviceStore::default();
        let now = chrono::Utc::now();
        let phone = store
            .add_device("S24", DeviceRole::Phone, "local", None, now)
            .0;
        store.add_device("TV", DeviceRole::Tv, "local", None, now);
        let pc = Arc::new(Pc(Mutex::new(SignIn {
            installed: true,
            ..SignIn::default()
        })));
        let engine = Engine::new("pc1".into(), pc.clone(), Files::default());
        let key = TestKey::new().public_hex();
        let number = check_number(&parse_public_key(&key).unwrap());
        engine.register_key(&phone, &key, Instant::now()).unwrap();
        engine.set_allowed(&phone, true, Some(&number)).unwrap();
        let file = format!("kynthos-power-on-{name}-{}.tmp", std::process::id());
        let facts = Facts {
            devices: store.devices(),
            token_hashes: store.token_hashes(),
            pc_id: "pc1".into(),
            pc_name: "PC".into(),
            pc_kind: "desktop".into(),
            app_version: "4.2.0".into(),
            port: 47110,
            home_network: true,
            pair: Ok(("aa".into(), "bb".into())),
            list_file: std::env::temp_dir().join(file),
        };
        Scene {
            pc,
            engine,
            facts,
            id: phone.id,
            number,
        }
    }

    impl Scene {
        fn installed(&self, away: bool) {
            self.pc.0.lock().unwrap().power_on = Some(PowerOn {
                away,
                phones: vec![PowerOnPhone {
                    id: self.id.clone(),
                    name: "S24".into(),
                    number: self.number.clone(),
                }],
                events: Vec::new(),
            });
        }

        /// What the setup program would read; `None` when it is told to take everything away.
        fn asked(&self, wish: Wish) -> Option<Trust> {
            let mut read = None;
            let outcome = change(&self.engine, &self.facts, wish, |job| {
                if let Job::PowerOn { list, sha256 } = job {
                    let bytes = std::fs::read(list).unwrap();
                    let hash = super::super::proof::to_hex(&Sha256::digest(&bytes));
                    assert_eq!(&hash, sha256);
                    read = Some(Trust::parse(&bytes).unwrap());
                } else {
                    assert_eq!(job, &Job::PowerOff);
                }
                Outcome::Done
            });
            assert_eq!(outcome, Outcome::Done);
            assert!(!self.facts.list_file.exists(), "the key was left behind");
            read
        }

        fn never_asks(&self, wish: Wish) -> Outcome {
            change(&self.engine, &self.facts, wish, |_| {
                panic!("Windows was asked")
            })
        }
    }

    #[test]
    fn an_allowed_phone_is_added_and_the_list_does_not_stay() {
        let s = scene("add");
        let list = s.asked(Wish::Add(&s.id)).unwrap();
        assert_eq!((list.phones.len(), list.away), (1, false));
        assert_eq!(list.phones[0].token_hash, s.facts.token_hashes[&s.id]);
        assert_eq!(check_number(&list.phones[0].key), s.number);
        s.installed(false);
        assert!(s.asked(Wish::Away(true)).unwrap().away);
        s.installed(true);
        assert!(s.asked(Wish::Add(&s.id)).unwrap().away, "away is kept");
        assert_eq!(s.asked(Wish::Drop(&s.id)), None);
    }

    #[test]
    fn a_phone_that_may_not_unlock_is_never_added() {
        let mut s = scene("refuse");
        let tv = s.facts.devices.iter().find(|d| d.role == DeviceRole::Tv);
        let tv = tv.unwrap().id.clone();
        for id in [tv.as_str(), "nobody"] {
            assert!(matches!(s.never_asks(Wish::Add(id)), Outcome::Failed(_)));
        }
        s.facts.home_network = false;
        assert!(matches!(s.never_asks(Wish::Add(&s.id)), Outcome::Failed(_)));
        s.facts.home_network = true;
        s.engine.switch_all_off().unwrap();
        assert!(matches!(s.never_asks(Wish::Add(&s.id)), Outcome::Failed(_)));
        assert_eq!(s.never_asks(Wish::Tidy), Outcome::Done);
    }

    #[test]
    fn a_phone_that_lost_its_switch_or_key_shows_as_left_and_is_tidied() {
        let s = scene("left");
        let left = || s.engine.pc_view(&s.facts.devices).power_on_left;
        s.installed(false);
        assert!(left().is_empty());
        assert!(s.engine.pc_view(&s.facts.devices).phones[0].power_on);
        assert_eq!(s.engine.pc_view(&[]).power_on_left, ["S24"]);
        let phone = s.facts.devices.iter().find(|d| d.id == s.id).unwrap();
        let new = TestKey::new().public_hex();
        s.engine.register_key(phone, &new, Instant::now()).unwrap();
        assert_eq!(left(), ["S24"]);
        assert_eq!(s.asked(Wish::Tidy), None);
    }

    #[test]
    fn taking_away_works_without_a_network_or_certificate() {
        let mut s = scene("away");
        s.installed(true);
        assert!(s.asked(Wish::Tidy).is_some());
        s.facts.pair = Err("gone".into());
        assert_eq!(s.asked(Wish::Tidy), None);
        assert_eq!(s.asked(Wish::Away(false)), None);
        assert!(matches!(s.never_asks(Wish::Away(true)), Outcome::Failed(_)));
    }
}
