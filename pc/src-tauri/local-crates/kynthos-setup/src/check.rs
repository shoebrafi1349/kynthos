//! Turning what the PC reports into the plain-words check screen. Pure: the
//! probing lives in `sys.rs` and the backends, so this is unit tested.

use crate::commands::{CheckItem, CheckReport, DiskInfo, GpuInfo, WindowsInfo};

pub const GIB: u64 = 1024 * 1024 * 1024;
/// What the engine itself needs on the system drive.
pub const ENGINE_REQUIRED_BYTES: u64 = GIB;
/// Below this, games will not fit comfortably: shown as needing attention.
pub const COMFORT_BYTES: u64 = 5 * GIB;
/// Windows 10 version 1809, the oldest the engine supports.
pub const MIN_WINDOWS_BUILD: u32 = 17763;
pub const WINDOWS_11_BUILD: u32 = 22000;
/// Dedicated memory below this counts as a limited card.
pub const MIN_GOOD_VRAM_MB: u32 = 2048;

pub const VENDOR_NVIDIA: u32 = 0x10DE;
pub const VENDOR_AMD_A: u32 = 0x1002;
pub const VENDOR_AMD_B: u32 = 0x1022;
pub const VENDOR_INTEL: u32 = 0x8086;

#[derive(Debug, Clone)]
pub struct GpuRaw {
    pub name: String,
    pub vendor_id: u32,
    pub vram_bytes: u64,
    pub driver_version: String,
    pub is_software: bool,
}

#[derive(Debug, Clone)]
pub struct CheckInputs {
    pub windows: WindowsInfo,
    pub gpus: Vec<GpuRaw>,
    pub drive: String,
    pub free_bytes: u64,
    pub system_free_bytes: u64,
    pub internet: bool,
    pub engine_installed: bool,
    pub other_host_installed: bool,
    pub use_own_engine: bool,
    pub tailscale_installed: bool,
    /// `None` when the firewall could not be read.
    pub firewall_rule: Option<bool>,
}

pub fn vendor_of(vendor_id: u32) -> &'static str {
    match vendor_id {
        VENDOR_NVIDIA => "nvidia",
        VENDOR_AMD_A | VENDOR_AMD_B => "amd",
        VENDOR_INTEL => "intel",
        _ => "unknown",
    }
}

/// The hardware video encoder a vendor's card offers ("" when the vendor is not known).
pub fn encoder_name_of(vendor: &str) -> &'static str {
    match vendor {
        "nvidia" => "NVENC",
        "amd" => "AMD AMF",
        "intel" => "Intel Quick Sync",
        _ => "",
    }
}

fn rank(g: &GpuRaw) -> (u8, u64) {
    let class = match vendor_of(g.vendor_id) {
        "nvidia" | "amd" => 2,
        "intel" => 1,
        _ => 0,
    };
    (class, g.vram_bytes)
}

/// The best real card; software adapters are ignored.
pub fn pick_gpu(gpus: &[GpuRaw]) -> GpuInfo {
    match gpus
        .iter()
        .filter(|g| !g.is_software)
        .max_by_key(|g| rank(g))
    {
        None => GpuInfo {
            name: "No graphics card found".into(),
            vendor: "unknown".into(),
            vram_mb: 0,
            driver_version: String::new(),
            encoder: "none".into(),
            encoder_name: String::new(),
        },
        Some(g) => {
            let vendor = vendor_of(g.vendor_id);
            let vram_mb = (g.vram_bytes / (1024 * 1024)).min(u32::MAX as u64) as u32;
            let strong = matches!(vendor, "nvidia" | "amd") && vram_mb >= MIN_GOOD_VRAM_MB;
            GpuInfo {
                name: g.name.clone(),
                vendor: vendor.into(),
                vram_mb,
                driver_version: g.driver_version.clone(),
                encoder: if strong { "good" } else { "limited" }.into(),
                encoder_name: encoder_name_of(vendor).into(),
            }
        }
    }
}

fn gb(bytes: u64) -> u64 {
    bytes / GIB
}

fn item(id: &str, status: &str, title: &str, detail: String, result: &str) -> CheckItem {
    CheckItem {
        id: id.into(),
        status: status.into(),
        title: title.into(),
        detail,
        result: result.into(),
    }
}

fn windows_item(w: &WindowsInfo) -> CheckItem {
    let bits = if w.is64bit { "64-bit" } else { "32-bit" };
    let name = if w.build >= WINDOWS_11_BUILD {
        "Windows 11"
    } else if w.build >= 10240 {
        "Windows 10"
    } else {
        "An old version of Windows"
    };
    if w.is64bit && w.build >= MIN_WINDOWS_BUILD {
        item(
            "windows",
            "ok",
            "Windows",
            format!("{name}, {bits}"),
            "Ready",
        )
    } else {
        item(
            "windows",
            "bad",
            "Windows",
            format!("{name}, {bits}. Kynthos needs 64-bit Windows 10 (version 1809) or newer."),
            "Needs attention",
        )
    }
}

fn gpu_item(g: &GpuInfo) -> CheckItem {
    let size = if g.vram_mb >= 1024 {
        format!(" ({} GB)", g.vram_mb / 1024)
    } else {
        String::new()
    };
    match g.encoder.as_str() {
        "good" => item(
            "gpu",
            "ok",
            "Graphics card",
            format!("{}{size}. Good enough to stream smoothly at 1080p.", g.name),
            "Ready",
        ),
        "limited" => item(
            "gpu",
            "warn",
            "Graphics card",
            format!(
                "{}{size}. It can stream, but games will look and feel limited, and heavy games may not run well.",
                g.name
            ),
            "Works, limited",
        ),
        _ => item(
            "gpu",
            "bad",
            "Graphics card",
            "Kynthos could not find a graphics card, so streaming may not work well.".into(),
            "Needs attention",
        ),
    }
}

fn disk_item(drive: &str, free: u64) -> CheckItem {
    if free >= COMFORT_BYTES {
        item(
            "disk",
            "ok",
            "Free space",
            format!("{} GB free on {drive}. Games can be stored here.", gb(free)),
            "Ready",
        )
    } else {
        item(
            "disk",
            "bad",
            "Free space",
            format!(
                "Only {} GB free on {drive}. The streaming engine needs about 1 GB, and games need much more. Choose another drive, or free some space.",
                gb(free)
            ),
            "Needs attention",
        )
    }
}

/// The engine always goes on the Windows drive, so a roomy second drive does not help here.
fn system_drive_short_item(free: u64) -> CheckItem {
    let drive = crate::sys::system_drive();
    item(
        "disk",
        "bad",
        "Free space",
        format!(
            "Only {} MB free on {drive}, where Windows is. The streaming engine needs about 1 GB there.",
            free / (1024 * 1024)
        ),
        "Needs attention",
    )
}

fn internet_item(online: bool, engine_installed: bool) -> CheckItem {
    match (online, engine_installed) {
        (true, false) => item(
            "internet",
            "ok",
            "Internet",
            "Connected. Needed once, to download the streaming engine.".into(),
            "Ready",
        ),
        (true, true) => item("internet", "ok", "Internet", "Connected.".into(), "Ready"),
        (false, false) => item(
            "internet",
            "bad",
            "Internet",
            "No connection. It is needed once, to download the streaming engine.".into(),
            "Needs attention",
        ),
        (false, true) => item(
            "internet",
            "warn",
            "Internet",
            "No connection right now. Setup can continue because the streaming engine is already here.".into(),
            "Offline",
        ),
    }
}

fn engine_item(installed: bool, replacing_other: bool) -> CheckItem {
    if installed {
        item(
            "engine",
            "ok",
            "Streaming engine",
            "Already on this PC. Kynthos will set it up and look after it from now on.".into(),
            "Ready",
        )
    } else if replacing_other {
        item(
            "engine",
            "todo",
            "Streaming engine",
            "Kynthos will replace Sunshine and look after the streaming engine from now on.".into(),
            "Will install",
        )
    } else {
        item(
            "engine",
            "todo",
            "Streaming engine",
            "The part that sends your screen to other devices. Kynthos will download it, install it and look after it from now on.".into(),
            "Will install",
        )
    }
}

fn other_host_item() -> CheckItem {
    item(
        "otherHost",
        "todo",
        "Another streaming app is installed: Sunshine. Only one can run.",
        "Choose whether to switch to Kynthos's own streaming engine or keep Sunshine and stop setup."
            .into(),
        "",
    )
}

fn firewall_item(rule: Option<bool>) -> CheckItem {
    match rule {
        Some(true) => item(
            "firewall",
            "ok",
            "Windows Firewall",
            "Windows already lets your phone and TV reach Kynthos on your home Wi-Fi.".into(),
            "Ready",
        ),
        _ => item(
            "firewall",
            "todo",
            "Windows Firewall",
            "Kynthos will let your phone and TV reach it on your home Wi-Fi.".into(),
            "Will set up",
        ),
    }
}

/// The whole report. `can_continue` is false only for things that would make
/// setup fail: an unsupported Windows, no way to get the engine, or no room
/// for the engine itself.
pub fn build_report(i: &CheckInputs) -> CheckReport {
    let gpu = pick_gpu(&i.gpus);
    let other_host_active = i.other_host_installed && !i.engine_installed;
    let other_host_blocked = other_host_active && !i.use_own_engine;
    let engine_row = if other_host_blocked {
        other_host_item()
    } else {
        engine_item(i.engine_installed, other_host_active && i.use_own_engine)
    };
    let has_room = i.engine_installed || i.system_free_bytes >= ENGINE_REQUIRED_BYTES;
    let items = vec![
        windows_item(&i.windows),
        gpu_item(&gpu),
        if has_room {
            disk_item(&i.drive, i.free_bytes)
        } else {
            system_drive_short_item(i.system_free_bytes)
        },
        internet_item(i.internet, i.engine_installed),
        engine_row,
        item(
            "away",
            "later",
            "Streaming away from home",
            "Optional. Lets you play when you're not on your home Wi-Fi. You can turn this on later in Settings.".into(),
            "Later",
        ),
        firewall_item(i.firewall_rule),
    ];
    let windows_ok = i.windows.is64bit && i.windows.build >= MIN_WINDOWS_BUILD;
    let can_get_engine = i.internet || i.engine_installed;
    CheckReport {
        items,
        windows: i.windows.clone(),
        gpu,
        disk: DiskInfo {
            drive: i.drive.clone(),
            free_bytes: i.free_bytes as f64,
            required_bytes: ENGINE_REQUIRED_BYTES as f64,
            system_short: !has_room,
        },
        can_continue: windows_ok && can_get_engine && has_room && !other_host_blocked,
    }
}

/// True when any row is a warning, a problem, or needs a choice (the "2b" screen).
pub fn needs_attention(r: &CheckReport) -> bool {
    r.items
        .iter()
        .any(|i| i.status == "warn" || i.status == "bad" || i.id == "otherHost")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn win11() -> WindowsInfo {
        WindowsInfo {
            version: "11".into(),
            build: 26100,
            is64bit: true,
            edition: "Home".into(),
        }
    }

    fn nvidia() -> GpuRaw {
        GpuRaw {
            name: "NVIDIA GeForce RTX 3050 Laptop".into(),
            vendor_id: VENDOR_NVIDIA,
            vram_bytes: 4 * GIB,
            driver_version: "560.1".into(),
            is_software: false,
        }
    }

    fn good() -> CheckInputs {
        CheckInputs {
            windows: win11(),
            gpus: vec![nvidia()],
            drive: "D:".into(),
            free_bytes: 39 * GIB,
            system_free_bytes: 50 * GIB,
            internet: true,
            engine_installed: false,
            other_host_installed: false,
            use_own_engine: false,
            tailscale_installed: false,
            firewall_rule: Some(false),
        }
    }

    fn status_of<'a>(r: &'a CheckReport, id: &str) -> &'a str {
        &r.items.iter().find(|i| i.id == id).unwrap().status
    }

    #[test]
    fn the_good_pc_matches_screen_2a() {
        let r = build_report(&good());
        let ids: Vec<_> = r.items.iter().map(|i| i.id.as_str()).collect();
        assert_eq!(
            ids,
            [
                "windows", "gpu", "disk", "internet", "engine", "away", "firewall"
            ]
        );
        assert_eq!(r.items[0].detail, "Windows 11, 64-bit");
        assert!(r.items[1].detail.contains("(4 GB)"));
        assert!(r.items[2].detail.starts_with("39 GB free on D:"));
        assert_eq!(status_of(&r, "engine"), "todo");
        assert_eq!(status_of(&r, "away"), "later");
        assert!(r.can_continue);
        assert!(!needs_attention(&r));
        assert_eq!(r.gpu.encoder, "good");
        assert_eq!(r.gpu.vendor, "nvidia");
    }

    #[test]
    fn a_weak_pc_matches_screen_2b_and_can_still_continue() {
        let mut i = good();
        i.windows.build = 19045;
        i.gpus = vec![GpuRaw {
            name: "Intel UHD Graphics".into(),
            vendor_id: VENDOR_INTEL,
            vram_bytes: 128 * 1024 * 1024,
            driver_version: String::new(),
            is_software: false,
        }];
        i.drive = "C:".into();
        i.free_bytes = 4 * GIB;
        i.system_free_bytes = 4 * GIB;
        let r = build_report(&i);
        assert_eq!(r.items[0].detail, "Windows 10, 64-bit");
        assert_eq!(status_of(&r, "gpu"), "warn");
        assert_eq!(r.items[1].result, "Works, limited");
        assert_eq!(status_of(&r, "disk"), "bad");
        assert!(r.items[2].detail.contains("Only 4 GB free on C:"));
        assert!(needs_attention(&r));
        assert!(r.can_continue);
    }

    #[test]
    fn real_blockers_stop_the_continue_button() {
        let mut i = good();
        i.windows.is64bit = false;
        assert!(!build_report(&i).can_continue);

        let mut i = good();
        i.windows.build = 9600;
        assert!(!build_report(&i).can_continue);
        assert_eq!(status_of(&build_report(&i), "windows"), "bad");

        let mut i = good();
        i.internet = false;
        let r = build_report(&i);
        assert!(!r.can_continue);
        assert_eq!(status_of(&r, "internet"), "bad");

        let mut i = good();
        i.system_free_bytes = GIB / 2;
        assert!(!build_report(&i).can_continue);
    }

    #[test]
    fn offline_is_fine_when_the_engine_is_already_there() {
        let mut i = good();
        i.internet = false;
        i.engine_installed = true;
        let r = build_report(&i);
        assert!(r.can_continue);
        assert_eq!(status_of(&r, "internet"), "warn");
        assert_eq!(status_of(&r, "engine"), "ok");
    }

    #[test]
    fn software_adapters_are_ignored_and_no_card_is_flagged() {
        let soft = GpuRaw {
            name: "Microsoft Basic Render Driver".into(),
            vendor_id: 0x1414,
            vram_bytes: 0,
            driver_version: String::new(),
            is_software: true,
        };
        let g = pick_gpu(std::slice::from_ref(&soft));
        assert_eq!(g.encoder, "none");
        let mut i = good();
        i.gpus = vec![soft];
        let r = build_report(&i);
        assert_eq!(status_of(&r, "gpu"), "bad");
        assert!(r.can_continue);
    }

    #[test]
    fn the_discrete_card_wins_over_integrated() {
        let intel = GpuRaw {
            name: "Intel UHD".into(),
            vendor_id: VENDOR_INTEL,
            vram_bytes: 128 * 1024 * 1024,
            driver_version: String::new(),
            is_software: false,
        };
        let g = pick_gpu(&[intel, nvidia()]);
        assert_eq!(g.vendor, "nvidia");
    }

    #[test]
    fn vendors_map_from_pci_ids() {
        assert_eq!(vendor_of(0x10DE), "nvidia");
        assert_eq!(vendor_of(0x1002), "amd");
        assert_eq!(vendor_of(0x1022), "amd");
        assert_eq!(vendor_of(0x8086), "intel");
        assert_eq!(vendor_of(1), "unknown");
    }

    #[test]
    fn the_encoder_is_named_by_vendor() {
        assert_eq!(encoder_name_of("nvidia"), "NVENC");
        assert_eq!(encoder_name_of("amd"), "AMD AMF");
        assert_eq!(encoder_name_of("intel"), "Intel Quick Sync");
        assert_eq!(encoder_name_of("unknown"), "");
        let mut amd = nvidia();
        amd.vendor_id = VENDOR_AMD_A;
        assert_eq!(pick_gpu(&[amd]).encoder_name, "AMD AMF");
        assert_eq!(pick_gpu(&[nvidia()]).encoder_name, "NVENC");
        assert_eq!(pick_gpu(&[]).encoder_name, "");
    }

    #[test]
    fn a_small_nvidia_card_is_limited() {
        let mut small = nvidia();
        small.vram_bytes = GIB;
        assert_eq!(pick_gpu(&[small]).encoder, "limited");
    }

    #[test]
    fn firewall_rule_state_changes_the_row() {
        let mut i = good();
        i.firewall_rule = Some(true);
        let r = build_report(&i);
        assert_eq!(status_of(&r, "firewall"), "ok");
        i.firewall_rule = None;
        assert_eq!(status_of(&build_report(&i), "firewall"), "todo");
    }

    #[test]
    fn no_text_contains_an_em_dash() {
        let r = build_report(&good());
        for it in r.items {
            assert!(!it.detail.contains('\u{2014}') && !it.title.contains('\u{2014}'));
        }
    }

    #[test]
    fn other_host_blocks_continue_until_use_own_engine_is_chosen() {
        let mut i = good();
        i.other_host_installed = true;
        let r = build_report(&i);
        assert!(!r.can_continue);
        assert!(needs_attention(&r));
        let row = r.items.iter().find(|it| it.id == "otherHost").unwrap();
        assert_eq!(row.status, "todo");
        assert!(row.title.contains("Sunshine"));
        assert!(row.detail.contains("keep Sunshine and stop setup"));
        assert!(r.items.iter().all(|it| it.id != "engine"));

        i.use_own_engine = true;
        let resolved = build_report(&i);
        assert!(resolved.can_continue);
        assert!(!needs_attention(&resolved));
        assert!(resolved.items.iter().all(|it| it.id != "otherHost"));
        let eng = resolved.items.iter().find(|it| it.id == "engine").unwrap();
        assert_eq!(eng.status, "todo");
        assert_eq!(
            eng.detail,
            "Kynthos will replace Sunshine and look after the streaming engine from now on."
        );
    }

    #[test]
    fn own_engine_installed_ignores_other_host() {
        let mut i = good();
        i.engine_installed = true;
        i.other_host_installed = true;
        let r = build_report(&i);
        assert!(r.can_continue);
        assert!(r.items.iter().all(|it| it.id != "otherHost"));
        assert_eq!(status_of(&r, "engine"), "ok");
    }

    #[test]
    fn space_under_engine_requirement_marks_disk_bad_and_blocks_continue() {
        let mut i = good();
        i.drive = "C:".into();
        i.free_bytes = ENGINE_REQUIRED_BYTES / 2;
        i.system_free_bytes = ENGINE_REQUIRED_BYTES / 2;
        let r = build_report(&i);
        assert!(!r.can_continue);
        assert_eq!(status_of(&r, "disk"), "bad");
        assert!(r.disk.system_short);
        assert!(r.items[2].detail.contains("Only 512 MB free on"));
    }

    #[test]
    fn a_roomy_second_drive_does_not_hide_a_full_windows_drive() {
        let mut i = good();
        i.drive = "D:".into();
        i.free_bytes = 500 * GIB;
        i.system_free_bytes = GIB / 2;
        let r = build_report(&i);
        assert!(!r.can_continue);
        assert!(r.disk.system_short);
        assert_eq!(status_of(&r, "disk"), "bad");
        assert!(!r.items[2].detail.contains("another drive"));

        i.engine_installed = true;
        let r = build_report(&i);
        assert!(!r.disk.system_short);
        assert_eq!(status_of(&r, "disk"), "ok");
    }
}
