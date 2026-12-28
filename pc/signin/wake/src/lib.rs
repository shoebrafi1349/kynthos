//! The power-on service: between the start of the PC and the first sign-in it lets an allowed phone sign in once,
//! after a fingerprint. See `docs/plan-2026-12-23-first-sign-in.md`.
//!
//! It has few rights and never sees the password: it only asks the sign-in part, which decides again itself.

pub mod net;
pub mod rules;
pub mod server;
pub mod store;
pub mod web;
pub mod windows_pc;
