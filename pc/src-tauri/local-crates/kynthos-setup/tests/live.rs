//! Live checks against this PC. Read only: GETs, hashing and a download into a
//! scratch folder that is never run. Start with
//! `cargo test -p kynthos-setup --test live -- --ignored --nocapture`.

use kynthos_apollo::client::ApolloClient;
use kynthos_apollo::credentials;
use kynthos_setup::backend::SetupBackend;
use kynthos_setup::dirs::{Dirs, Mode};
use kynthos_setup::download::{DownloadSpec, download_verified, verify_file};
use kynthos_setup::pins::ENGINE_PIN;
use kynthos_setup::real::RealBackend;
use std::sync::atomic::AtomicBool;

#[tokio::test]
#[ignore = "reads this PC"]
async fn live_check_report() {
    let backend = RealBackend::new(Dirs::from_env(Mode::Real));
    let inputs = backend.probe(&kynthos_setup::sys::system_drive()).await;
    let report = kynthos_setup::check::build_report(&inputs);
    for i in &report.items {
        println!("{:<9} {:<5} {} | {}", i.id, i.status, i.title, i.detail);
    }
    assert!(report.windows.build >= 17763);
    assert!(report.windows.is64bit);
    assert!(inputs.internet, "needs internet for this test");
    assert!(report.can_continue);
    assert!(!kynthos_setup::sys::fixed_drives().is_empty());
}

#[test]
#[ignore = "needs gh and internet"]
fn live_pin_matches_github_digest() {
    let out = std::process::Command::new("gh")
        .args([
            "api",
            "repos/Nonary/Vibepollo/releases/tags/2.0.0",
            "--jq",
            ".assets[] | select(.name==\"VibepolloSetup-v2.0.0.exe\") | .digest + \" \" + (.size|tostring)",
        ])
        .output()
        .expect("gh is installed");
    let text = String::from_utf8_lossy(&out.stdout);
    let (digest, size) = text.trim().split_once(' ').expect("digest and size");
    assert_eq!(digest, format!("sha256:{}", ENGINE_PIN.sha256));
    assert_eq!(size.parse::<u64>().unwrap(), ENGINE_PIN.size);
}

#[tokio::test]
#[ignore = "downloads about 45 MB into a scratch folder, never runs it"]
async fn live_download_hash_to_scratch() {
    let dir = std::env::temp_dir().join("kynthos-live-download-test");
    let _ = std::fs::remove_dir_all(&dir);
    let spec: DownloadSpec = ENGINE_PIN.into();
    let path = download_verified(&spec, &dir, &AtomicBool::new(false), |_, _| {})
        .await
        .expect("download and verify");
    verify_file(&path, &spec.sha256, spec.size).expect("hash matches the pin");
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
#[ignore = "reads the Authenticode signature of a downloaded file"]
fn live_authenticode_status() {
    // Runs after live_download_hash_to_scratch is not guaranteed, so fetch here too.
    let dir = std::env::temp_dir().join("kynthos-live-authenticode-test");
    let _ = std::fs::remove_dir_all(&dir);
    let rt = tokio::runtime::Runtime::new().unwrap();
    let spec: DownloadSpec = ENGINE_PIN.into();
    let path = rt
        .block_on(download_verified(
            &spec,
            &dir,
            &AtomicBool::new(false),
            |_, _| {},
        ))
        .expect("download");
    let script = format!(
        "(Get-AuthenticodeSignature -LiteralPath '{}').Status.ToString() + '|' + (Get-AuthenticodeSignature -LiteralPath '{}').SignerCertificate.Subject",
        path.display(),
        path.display()
    );
    let out = std::process::Command::new("powershell.exe")
        .args(["-NoProfile", "-Command", &script])
        .output()
        .expect("powershell");
    println!(
        "authenticode: {}",
        String::from_utf8_lossy(&out.stdout).trim()
    );
    let _ = std::fs::remove_dir_all(&dir);
}

#[tokio::test]
#[ignore = "reads the live host (GET only) with the saved login"]
async fn live_host_read_only() {
    let (user, pass) = credentials::apollo_login().expect("host login saved in Credential Manager");
    let base = kynthos_apollo::client::APOLLO_BASE_URL.to_string();
    let anon =
        ApolloClient::with_options(base.clone(), String::new(), String::new(), None).unwrap();
    let status = anon.auth_status().await.expect("auth status");
    assert!(
        status.credentials_configured,
        "the live host already has a login"
    );
    let client = ApolloClient::with_options(base, user, pass, None).unwrap();
    let metadata = client.metadata().await.expect("metadata");
    println!("encoder_status: {}", metadata["encoder_status"]);
    let config = client.config().await.expect("config");
    assert!(config.is_object());
    println!(
        "defaults would write: {}",
        kynthos_setup::defaults::plan_defaults(&config).is_some()
    );
}
