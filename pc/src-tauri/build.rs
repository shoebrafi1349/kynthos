use std::process::Command;

use tauri_build::WindowsAttributes;

/// IST wall-clock fields (UTC+5:30), read plainly, never through a UTC string.
fn ist_now() -> chrono::DateTime<chrono::FixedOffset> {
    let ist = chrono::FixedOffset::east_opt(5 * 3600 + 30 * 60).expect("IST offset is valid");
    chrono::Utc::now().with_timezone(&ist)
}

/// The short git hash of the checkout, "unknown" when git or the repo is missing.
fn git_short_hash() -> String {
    Command::new("git")
        .args(["rev-parse", "--short", "HEAD"])
        .current_dir(env!("CARGO_MANIFEST_DIR"))
        .output()
        .ok()
        .filter(|o| o.status.success())
        .map(|o| String::from_utf8_lossy(&o.stdout).trim().to_string())
        .filter(|h| !h.is_empty())
        .unwrap_or_else(|| "unknown".to_string())
}

/// Stamps the build for the About page: `KYNTHOS_BUILD_ID` (yymmdd.hhmm, IST),
/// `KYNTHOS_BUILT_AT` (ISO-like, with its +05:30 offset) and `KYNTHOS_COMMIT`.
fn emit_build_info() {
    let now = ist_now();
    println!(
        "cargo:rustc-env=KYNTHOS_BUILD_ID={}",
        now.format("%y%m%d.%H%M")
    );
    println!(
        "cargo:rustc-env=KYNTHOS_BUILT_AT={}",
        now.format("%Y-%m-%dT%H:%M:%S+05:30")
    );
    println!("cargo:rustc-env=KYNTHOS_COMMIT={}", git_short_hash());
    // A rebuild after any source change or a new commit gets a fresh stamp.
    println!("cargo:rerun-if-changed=src");
    println!("cargo:rerun-if-changed=../.git/HEAD");
}

fn main() {
    emit_build_info();

    let tauri_options = tauri_helper::TauriHelperOptions::new(true, None);
    tauri_helper::generate_command_file(tauri_options);

    // NOTE: The main GUI app now runs WITHOUT elevation (asInvoker).
    // There is no elevated helper any more.
    // We still include Common-Controls for modern UI rendering.
    let win_attr = if tauri_build::is_dev() {
        WindowsAttributes::new()
    } else {
        WindowsAttributes::new().app_manifest(
            r#"
<assembly xmlns="urn:schemas-microsoft-com:asm.v1" manifestVersion="1.0">
  <dependency>
    <dependentAssembly>
      <assemblyIdentity
        type="win32"
        name="Microsoft.Windows.Common-Controls"
        version="6.0.0.0"
        processorArchitecture="*"
        publicKeyToken="6595b64144ccf1df"
        language="*"
      />
    </dependentAssembly>
  </dependency>
  <compatibility xmlns="urn:schemas-microsoft-com:compatibility.v1">
    <application>
      <!-- Windows 10/11 -->
      <supportedOS Id="{8e0f7a12-bfb3-4fe8-b9a5-48fd50a15a9a}"/>
    </application>
  </compatibility>
</assembly>
"#,
        )
    };

    tauri_build::try_build(tauri_build::Attributes::new().windows_attributes(win_attr))
        .expect("failed to run build script");
}
