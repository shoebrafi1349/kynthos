//! Shared rules of the Kynthos sign-in part ("Wake and unlock").
//!
//! The decisions are in plain modules without Windows calls ([`pass`], [`gate`], [`config`], [`ident`],
//! [`outcome`]). The Windows calls they need are in [`reg`], [`sys`] and [`pipe`]. The Kynthos app only needs
//! [`client`].

pub mod attempts;
pub mod client;
pub mod config;
pub mod events;
pub mod folder;
pub mod gate;
pub mod ident;
pub mod names;
pub mod outcome;
pub mod pass;
pub mod pipe;
pub mod reg;
#[cfg(feature = "secret")]
pub mod secret;
pub mod sys;
pub mod trust;
