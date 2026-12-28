//! Writes the SHA-256 of the shipped sign-in setup program into the app, so Kynthos only ever starts the
//! very file it was built with (see `wake_unlock/setup.rs`). `tools/build-signin.mjs` puts it there.

use sha2::{Digest, Sha256};
use std::path::Path;

fn main() {
    let dir = Path::new(env!("CARGO_MANIFEST_DIR")).join("../../resources/signin");
    println!("cargo:rerun-if-changed={}", dir.display());
    let file = dir.join("kynthos-signin-setup.exe");
    println!("cargo:rerun-if-changed={}", file.display());
    // Empty means "not in this build": the app then says so instead of starting anything.
    let hash = std::fs::read(&file)
        .map(|bytes| {
            Sha256::digest(bytes)
                .iter()
                .map(|b| format!("{b:02x}"))
                .collect::<String>()
        })
        .unwrap_or_default();
    println!("cargo:rustc-env=KYNTHOS_SIGNIN_SETUP_SHA256={hash}");
}
