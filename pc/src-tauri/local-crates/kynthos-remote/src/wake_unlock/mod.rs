//! Wake and unlock (round 98): an allowed phone wakes this PC and, after a fingerprint, asks
//! Windows to unlock the session that is already signed in, once.
//!
//! - `proof`  the phone's key, the random challenge and the signature check
//! - `store`  which phone may unlock, and the unlock log (`remote\unlock.json`, `unlock-log.json`)
//! - `engine` the rules: who may ask, when, and what really happened
//! - `machine` the few Windows calls, behind a trait so tests never touch the lock screen
//! - `power_on` which phones may also do the first sign-in after a start
//! - `setup`  starts the sign-in setup program (`kynthos-signin-setup.exe`)
//! - `routes` what phones call, `commands` what the PC app calls
//!
//! A paired phone's API token alone never unlocks: every unlock needs a new signature from a key in
//! that phone which only a fingerprint can use, and the owner's switch for that phone on this PC.

pub mod commands;
pub mod engine;
#[cfg(test)]
mod engine_tests;
pub mod machine;
#[cfg(windows)]
pub mod power_on;
pub use kynthos_unlock::proof;
pub mod routes;
pub mod setup;
pub mod store;

pub use commands::*;
pub use routes::routes;
