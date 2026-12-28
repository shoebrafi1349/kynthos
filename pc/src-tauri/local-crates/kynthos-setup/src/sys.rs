//! Read-only questions to Windows: version, graphics cards, free space,
//! services, firewall. Nothing here changes anything.

use crate::check::GpuRaw;
use crate::commands::WindowsInfo;
use std::os::windows::process::CommandExt;
use std::path::Path;
use std::process::Command;
use windows::Win32::Graphics::Dxgi::{CreateDXGIFactory1, IDXGIFactory1};
use windows::Win32::Storage::FileSystem::GetDiskFreeSpaceExW;
use windows::core::PCWSTR;

const CREATE_NO_WINDOW: u32 = 0x0800_0000;
const DXGI_ADAPTER_FLAG_SOFTWARE: u32 = 2;
pub const TAILSCALE_EXE: &str = r"C:\Program Files\Tailscale\tailscale.exe";

/// Runs a program with no console window and returns its text output.
pub fn run_hidden(program: &str, args: &[&str]) -> Option<String> {
    let out = Command::new(program)
        .args(args)
        .creation_flags(CREATE_NO_WINDOW)
        .output()
        .ok()?;
    Some(String::from_utf8_lossy(&out.stdout).into_owned())
}

fn reg_value(name: &str) -> Option<String> {
    let out = run_hidden(
        "reg",
        &[
            "query",
            r"HKLM\SOFTWARE\Microsoft\Windows NT\CurrentVersion",
            "/v",
            name,
        ],
    )?;
    parse_reg_value(&out, name)
}

/// `    CurrentBuild    REG_SZ    26100` gives `26100`.
pub fn parse_reg_value(output: &str, name: &str) -> Option<String> {
    output.lines().find_map(|line| {
        let line = line.trim();
        let rest = line.strip_prefix(name)?;
        let (_, value) = rest.trim_start().split_once(char::is_whitespace)?;
        Some(value.trim().to_string())
    })
}

pub fn windows_info() -> WindowsInfo {
    let build = reg_value("CurrentBuild")
        .and_then(|b| b.parse::<u32>().ok())
        .unwrap_or(0);
    let product = reg_value("ProductName").unwrap_or_default();
    let edition = product
        .replace("Windows 11", "")
        .replace("Windows 10", "")
        .trim()
        .to_string();
    WindowsInfo {
        version: if build >= crate::check::WINDOWS_11_BUILD {
            "11".into()
        } else {
            "10".into()
        },
        build,
        // A 64-bit Windows has a 64-bit processor architecture variable.
        is64bit: cfg!(target_pointer_width = "64")
            || std::env::var("PROCESSOR_ARCHITEW6432").is_ok(),
        edition,
    }
}

/// Free bytes on a drive such as `C:`.
pub fn free_bytes(drive: &str) -> Option<u64> {
    let root = format!("{}\\", drive.trim_end_matches(['\\', '/']));
    let wide: Vec<u16> = root.encode_utf16().chain(std::iter::once(0)).collect();
    let mut free = 0u64;
    // SAFETY: `wide` is NUL terminated and outlives the call; `free` is a valid out pointer.
    unsafe {
        GetDiskFreeSpaceExW(PCWSTR(wide.as_ptr()), Some(&mut free), None, None).ok()?;
    }
    Some(free)
}

/// A fixed (not removable, not network) drive.
#[derive(Debug, Clone, PartialEq)]
pub struct DriveRaw {
    /// "C:"
    pub letter: String,
    pub free_bytes: u64,
    pub label: String,
}

/// Fixed drives with their free space and volume name.
pub fn fixed_drives() -> Vec<DriveRaw> {
    use windows::Win32::Storage::FileSystem::{
        GetDriveTypeW, GetLogicalDrives, GetVolumeInformationW,
    };
    const DRIVE_FIXED: u32 = 3;
    // SAFETY: plain Win32 queries with valid, NUL terminated buffers.
    let mask = unsafe { GetLogicalDrives() };
    let mut drives = Vec::new();
    for i in 0..26u32 {
        if mask & (1 << i) == 0 {
            continue;
        }
        let letter = format!("{}:", (b'A' + i as u8) as char);
        let root: Vec<u16> = format!("{letter}\\")
            .encode_utf16()
            .chain(std::iter::once(0))
            .collect();
        // SAFETY: `root` is NUL terminated and outlives the calls.
        let kind = unsafe { GetDriveTypeW(PCWSTR(root.as_ptr())) };
        if kind != DRIVE_FIXED {
            continue;
        }
        let mut name = [0u16; 261];
        // SAFETY: `name` is a valid buffer of the length passed.
        let label = unsafe {
            GetVolumeInformationW(
                PCWSTR(root.as_ptr()),
                Some(&mut name),
                None,
                None,
                None,
                None,
            )
        }
        .map(|_| {
            let len = name.iter().position(|&c| c == 0).unwrap_or(name.len());
            String::from_utf16_lossy(&name[..len])
        })
        .unwrap_or_default();
        drives.push(DriveRaw {
            free_bytes: free_bytes(&letter).unwrap_or(0),
            letter,
            label,
        });
    }
    drives
}

pub fn system_drive() -> String {
    std::env::var("SystemDrive").unwrap_or_else(|_| "C:".into())
}

/// Graphics cards through DXGI.
pub fn gpus() -> Vec<GpuRaw> {
    let mut found = Vec::new();
    // SAFETY: plain COM calls on interfaces we own; each result is checked.
    unsafe {
        let Ok(factory) = CreateDXGIFactory1::<IDXGIFactory1>() else {
            return found;
        };
        let mut index = 0;
        while let Ok(adapter) = factory.EnumAdapters1(index) {
            index += 1;
            let Ok(desc) = adapter.GetDesc1() else {
                continue;
            };
            let len = desc
                .Description
                .iter()
                .position(|&c| c == 0)
                .unwrap_or(desc.Description.len());
            found.push(GpuRaw {
                name: String::from_utf16_lossy(&desc.Description[..len]),
                vendor_id: desc.VendorId,
                vram_bytes: desc.DedicatedVideoMemory as u64,
                driver_version: String::new(),
                is_software: desc.Flags & DXGI_ADAPTER_FLAG_SOFTWARE != 0,
            });
        }
    }
    attach_driver_versions(&mut found);
    found
}

/// Driver versions by card name, from the video controller list.
fn attach_driver_versions(gpus: &mut [GpuRaw]) {
    let Some(text) = run_hidden(
        "powershell.exe",
        &[
            "-NoProfile",
            "-NonInteractive",
            "-Command",
            "Get-CimInstance Win32_VideoController | ForEach-Object { $_.Name + '|' + $_.DriverVersion }",
        ],
    ) else {
        return;
    };
    for line in text.lines() {
        if let Some((name, version)) = line.trim().split_once('|') {
            for g in gpus.iter_mut().filter(|g| g.name == name) {
                g.driver_version = version.to_string();
            }
        }
    }
}

pub fn service_installed(name: &str) -> bool {
    run_hidden("sc", &["query", name]).is_some_and(|o| o.contains("SERVICE_NAME"))
}

pub fn tailscale_installed() -> bool {
    Path::new(TAILSCALE_EXE).exists()
}

/// Whether the Kynthos firewall rule exists. `None` when it cannot be read.
pub fn firewall_rule_exists(rule: &str) -> Option<bool> {
    let out = run_hidden(
        "netsh",
        &[
            "advfirewall",
            "firewall",
            "show",
            "rule",
            &format!("name={rule}"),
        ],
    )?;
    Some(out.contains("Rule Name"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn registry_output_is_parsed() {
        let out = "\r\nHKEY_LOCAL_MACHINE\\SOFTWARE\\Microsoft\\Windows NT\\CurrentVersion\r\n    CurrentBuild    REG_SZ    26100\r\n";
        assert_eq!(
            parse_reg_value(out, "CurrentBuild").as_deref(),
            Some("26100")
        );
        assert_eq!(parse_reg_value(out, "ProductName"), None);
    }

    #[test]
    fn the_system_drive_reports_free_space() {
        assert!(free_bytes(&system_drive()).is_some());
    }
}
