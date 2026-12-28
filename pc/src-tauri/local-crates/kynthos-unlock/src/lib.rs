//! What a phone must prove before this PC signs in for it. Shared, so that Kynthos (a locked session) and the
//! power-on service (the first sign-in after a start) can never follow different rules.

pub mod proof;
