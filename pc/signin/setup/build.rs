use std::path::{Path, PathBuf};
use std::time::SystemTime;
use std::{env, fs};

const BUILD_IT: &str =
    "In pc/signin run first: cargo build --release -p kynthos_signin -p kynthos-wake";

fn main() {
    // This program runs with administrator rights: look for DLLs only in System32, never beside this file.
    println!("cargo:rustc-link-arg-bins=/DEPENDENTLOADFLAG:0x800");
    // "status" has to work without administrator rights, so Windows must not guess from the word "setup".
    println!("cargo:rustc-link-arg-bins=/MANIFEST:EMBED");
    println!("cargo:rustc-link-arg-bins=/MANIFESTUAC:level='asInvoker' uiAccess='false'");
    println!("cargo:rerun-if-changed=build.rs");

    let parts = [
        Part {
            file: "kynthos_signin.dll",
            env: "KYNTHOS_SIGNIN_DLL",
            sources: &["core", "provider"],
        },
        Part {
            file: "kynthos-wake.exe",
            env: "KYNTHOS_WAKE_EXE",
            sources: &["core", "wake", "../src-tauri/local-crates/kynthos-unlock"],
        },
    ];
    if let Err(problem) = parts.iter().try_for_each(put_inside) {
        println!("cargo:warning={problem}");
        println!("cargo:warning={BUILD_IT}");
        eprintln!("{problem}. {BUILD_IT}");
        std::process::exit(1);
    }
}

/// A finished program that is carried inside this one.
struct Part {
    file: &'static str,
    /// Can name another file.
    env: &'static str,
    sources: &'static [&'static str],
}

/// Copies a finished part to where `include_bytes!` finds it. A debug build gets an empty one and cannot install.
fn put_inside(part: &Part) -> Result<(), String> {
    let out = PathBuf::from(env::var_os("OUT_DIR").ok_or("no OUT_DIR")?).join(part.file);
    if env::var("PROFILE").as_deref() != Ok("release") {
        return fs::write(out, b"").map_err(|e| e.to_string());
    }
    let root = Path::new(env!("CARGO_MANIFEST_DIR")).join("..");
    println!("cargo:rerun-if-env-changed={}", part.env);
    let dll = env::var_os(part.env).map_or_else(
        || root.join("target/release").join(part.file),
        PathBuf::from,
    );
    println!("cargo:rerun-if-changed={}", dll.display());
    let bytes = fs::read(&dll).map_err(|e| format!("{} is missing ({e})", dll.display()))?;
    if !bytes.starts_with(b"MZ") {
        return Err(format!("{} is not a Windows program", dll.display()));
    }
    let built = changed(&dll)?;
    let mut sources = vec![root.join("Cargo.toml"), root.join("Cargo.lock")];
    for source in part.sources {
        sources.push(root.join(source).join("Cargo.toml"));
        sources.push(root.join(source).join("build.rs"));
        let folder = root.join(source).join("src");
        println!("cargo:rerun-if-changed={}", folder.display());
        for file in fs::read_dir(&folder).map_err(|e| e.to_string())? {
            sources.push(file.map_err(|e| e.to_string())?.path());
        }
    }
    for source in sources.iter().filter(|s| s.exists()) {
        if changed(source)? > built {
            return Err(format!(
                "{} is older than {}",
                dll.display(),
                source.display()
            ));
        }
    }
    fs::write(out, bytes).map_err(|e| e.to_string())
}

fn changed(path: &Path) -> Result<SystemTime, String> {
    fs::metadata(path)
        .and_then(|m| m.modified())
        .map_err(|e| format!("{}: {e}", path.display()))
}
