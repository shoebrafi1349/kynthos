//! CPU and graphics card readings for `GET /pc/hardware`. Anything unreadable is `None`.

use crate::hw_amd;

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct CpuReading {
    pub name: Option<String>,
    pub celsius: Option<f32>,
    pub load_percent: Option<u8>,
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct GpuReading {
    pub name: Option<String>,
    pub celsius: Option<f32>,
    pub load_percent: Option<u8>,
    pub mem_used_mb: Option<u32>,
    pub mem_total_mb: Option<u32>,
    pub fan_rpm: Option<u32>,
}

/// AMD through ADLX, else NVIDIA through `nvidia-smi`, else only what Windows counters give.
pub fn read_gpu() -> GpuReading {
    if let Some(a) = hw_amd::read() {
        return GpuReading {
            name: a.name,
            celsius: a.celsius,
            load_percent: a.load_percent,
            mem_used_mb: a.mem_used_mb,
            mem_total_mb: a.mem_total_mb,
            fan_rpm: a.fan_rpm,
        };
    }
    if let Some(n) = read_nvidia() {
        return n;
    }
    let mem = crate::pc_live::gpu_memory_mb();
    GpuReading {
        mem_used_mb: mem.map(|m| m.0),
        mem_total_mb: mem.map(|m| m.1),
        ..Default::default()
    }
}

fn read_nvidia() -> Option<GpuReading> {
    let exe = kynthos_setup::elevate::system32_dir().join("nvidia-smi.exe");
    let text = crate::pc_live::run_hidden(
        &exe.to_string_lossy(),
        &[
            "--query-gpu=name,temperature.gpu,utilization.gpu,memory.used,memory.total",
            "--format=csv,noheader,nounits",
        ],
    )?;
    parse_nvidia(&text)
}

/// "NVIDIA GeForce RTX 3060, 51, 9, 2400, 12288" (the first card).
pub fn parse_nvidia(text: &str) -> Option<GpuReading> {
    let line = text.lines().next()?;
    let f: Vec<&str> = line.split(',').map(str::trim).collect();
    if f.len() < 5 || f[0].is_empty() {
        return None;
    }
    Some(GpuReading {
        name: Some(f[0].to_string()),
        celsius: f[1].parse().ok(),
        load_percent: f[2].parse::<u32>().ok().map(|v| v.min(100) as u8),
        mem_used_mb: f[3].parse().ok(),
        mem_total_mb: f[4].parse().ok(),
        // nvidia-smi gives the fan as a percent, never rpm.
        fan_rpm: None,
    })
}

pub fn read_cpu() -> CpuReading {
    CpuReading {
        name: cpu_name(),
        celsius: crate::pc_live::read_sensors().cpu_celsius,
        load_percent: cpu_load(),
    }
}

#[cfg(windows)]
fn cpu_name() -> Option<String> {
    use winreg::{RegKey, enums::HKEY_LOCAL_MACHINE};
    let key = RegKey::predef(HKEY_LOCAL_MACHINE)
        .open_subkey(r"HARDWARE\DESCRIPTION\System\CentralProcessor\0")
        .ok()?;
    let name: String = key.get_value("ProcessorNameString").ok()?;
    let name = name.split_whitespace().collect::<Vec<_>>().join(" ");
    (!name.is_empty()).then_some(name)
}

#[cfg(not(windows))]
fn cpu_name() -> Option<String> {
    None
}

/// Busy share between two `GetSystemTimes` samples; the first call waits a moment for a second.
#[cfg(windows)]
fn cpu_load() -> Option<u8> {
    use std::sync::Mutex;
    use windows::Win32::Foundation::FILETIME;
    use windows::Win32::System::Threading::GetSystemTimes;
    static LAST: Mutex<Option<(u64, u64)>> = Mutex::new(None);
    fn sample() -> Option<(u64, u64)> {
        let (mut idle, mut kernel, mut user) = (
            FILETIME::default(),
            FILETIME::default(),
            FILETIME::default(),
        );
        // SAFETY: three valid out pointers.
        unsafe { GetSystemTimes(Some(&mut idle), Some(&mut kernel), Some(&mut user)) }.ok()?;
        let n = |f: FILETIME| (u64::from(f.dwHighDateTime) << 32) | u64::from(f.dwLowDateTime);
        // Kernel time already includes idle time.
        Some((n(idle), n(kernel) + n(user)))
    }
    let mut last = LAST.lock().unwrap_or_else(|e| e.into_inner());
    let before = match *last {
        Some(prev) => prev,
        None => {
            let first = sample()?;
            std::thread::sleep(std::time::Duration::from_millis(200));
            first
        }
    };
    let now = sample()?;
    *last = Some(now);
    load_between(before, now)
}

#[cfg(not(windows))]
fn cpu_load() -> Option<u8> {
    None
}

/// Percent busy from (idle, total) tick counts at two moments.
pub fn load_between(before: (u64, u64), now: (u64, u64)) -> Option<u8> {
    let total = now.1.checked_sub(before.1)?;
    let idle = now.0.checked_sub(before.0)?;
    if total == 0 {
        return None;
    }
    let busy = total.saturating_sub(idle);
    Some(((busy * 100 + total / 2) / total).min(100) as u8)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nvidia_smi_line_is_parsed() {
        let g = parse_nvidia("NVIDIA GeForce RTX 3060, 51, 9, 2400, 12288\n").unwrap();
        assert_eq!(g.name.as_deref(), Some("NVIDIA GeForce RTX 3060"));
        assert_eq!(g.celsius, Some(51.0));
        assert_eq!(g.load_percent, Some(9));
        assert_eq!((g.mem_used_mb, g.mem_total_mb), (Some(2400), Some(12288)));
        assert_eq!(g.fan_rpm, None);
    }

    #[test]
    fn unreadable_nvidia_output_gives_nothing() {
        assert!(parse_nvidia("").is_none());
        assert!(parse_nvidia("No devices were found").is_none());
        let g = parse_nvidia("Card, [N/A], [N/A], 1, 2").unwrap();
        assert_eq!((g.celsius, g.load_percent), (None, None));
    }

    #[test]
    fn cpu_load_is_the_busy_share_of_the_ticks() {
        assert_eq!(load_between((0, 0), (750, 1000)), Some(25));
        assert_eq!(load_between((0, 0), (0, 1000)), Some(100));
        assert_eq!(load_between((5, 5), (5, 5)), None);
        assert_eq!(load_between((10, 10), (5, 20)), None);
    }
}
