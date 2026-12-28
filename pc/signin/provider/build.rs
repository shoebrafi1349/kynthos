fn main() {
    // LogonUI runs as SYSTEM: look for other DLLs only in System32, never beside this file.
    println!("cargo:rustc-link-arg-cdylib=/DEPENDENTLOADFLAG:0x800");
    // The linker would like the two COM exports to be marked PRIVATE. That only matters for import libraries.
    println!("cargo:rustc-link-arg-cdylib=/IGNORE:4104");
    println!("cargo:rerun-if-changed=build.rs");
}
