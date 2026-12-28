//! The PC tab's live panel: `/pc/screen` (a small JPEG of the main screen,
//! fetched by Kynthos only while the PC tab is open) and `/pc/sensors`
//! (CPU and GPU temperature, battery).
//!
//! Temperatures come from what Windows offers without admin rights: the ACPI
//! thermal zone (close to the CPU on a laptop) and `nvidia-smi`. GPU memory also
//! falls back to the Windows GPU counters, so AMD and Intel cards report it too.
//! Everything is cached briefly, so a phone polling every few seconds costs almost nothing.
//! A sensor that cannot be read stays empty and the reason is logged once.

use crate::Shared;
use crate::routes::{ApiError, ApiResult, internal};
use axum::{
    Json, Router,
    body::Body,
    extract::Query,
    http::{StatusCode, header},
    response::{IntoResponse, Response},
    routing::get,
};
use serde::{Deserialize, Serialize};
use std::sync::Mutex;
use std::time::{Duration, Instant};

/// Widest preview Kynthos may ask for.
const MAX_WIDTH: u32 = 1280;
const DEFAULT_WIDTH: u32 = 640;
const JPEG_QUALITY: u8 = 70;
/// How long a temperature reading is reused.
const SENSOR_CACHE: Duration = Duration::from_secs(10);

pub fn routes() -> Router<Shared> {
    Router::new()
        .route("/pc/screen", get(screen))
        .route("/pc/sensors", get(sensors))
}

// ---------------------------------------------------------------- Screen

#[derive(Deserialize)]
struct ScreenQuery {
    width: Option<u32>,
}

async fn screen(Query(q): Query<ScreenQuery>) -> Result<Response, ApiError> {
    let width = q.width.unwrap_or(DEFAULT_WIDTH).clamp(160, MAX_WIDTH);
    let jpeg = tokio::task::spawn_blocking(move || capture_jpeg(width))
        .await
        .map_err(internal)?
        .map_err(|e| ApiError(StatusCode::CONFLICT, e))?;
    Ok((
        [
            (header::CONTENT_TYPE, "image/jpeg"),
            (header::CACHE_CONTROL, "no-store"),
        ],
        Body::from(jpeg),
    )
        .into_response())
}

/// The main screen, scaled to `width`, as a JPEG.
fn capture_jpeg(width: u32) -> Result<Vec<u8>, String> {
    let (w, h, bgra) = capture::primary()?;
    let mut rgb = Vec::with_capacity((w * h * 3) as usize);
    for px in bgra.as_chunks::<4>().0 {
        rgb.extend_from_slice(&[px[2], px[1], px[0]]);
    }
    let full =
        image::RgbImage::from_raw(w, h, rgb).ok_or("The screen picture was the wrong size")?;
    let width = width.min(w);
    let height = (u64::from(h) * u64::from(width) / u64::from(w)).max(1) as u32;
    let small =
        image::imageops::resize(&full, width, height, image::imageops::FilterType::Triangle);
    let mut out = Vec::new();
    image::codecs::jpeg::JpegEncoder::new_with_quality(&mut out, JPEG_QUALITY)
        .encode_image(&small)
        .map_err(|e| e.to_string())?;
    Ok(out)
}

#[cfg(windows)]
mod capture {
    use windows::Win32::Graphics::Gdi::{
        BI_RGB, BITMAPINFO, BITMAPINFOHEADER, BitBlt, CreateCompatibleBitmap, CreateCompatibleDC,
        DIB_RGB_COLORS, DeleteDC, DeleteObject, GetDC, GetDIBits, ReleaseDC, SRCCOPY, SelectObject,
    };
    use windows::Win32::UI::WindowsAndMessaging::{GetSystemMetrics, SM_CXSCREEN, SM_CYSCREEN};

    /// Width, height and BGRA pixels of the primary screen.
    pub fn primary() -> Result<(u32, u32, Vec<u8>), String> {
        // SAFETY: plain GDI calls on this thread; every DC and bitmap made
        // here is released before returning.
        unsafe {
            let w = GetSystemMetrics(SM_CXSCREEN);
            let h = GetSystemMetrics(SM_CYSCREEN);
            if w <= 0 || h <= 0 {
                return Err("No screen to show".into());
            }
            let screen = GetDC(None);
            if screen.is_invalid() {
                return Err("The screen cannot be read right now".into());
            }
            let mem = CreateCompatibleDC(Some(screen));
            let bitmap = CreateCompatibleBitmap(screen, w, h);
            let old = SelectObject(mem, bitmap.into());
            let copied = BitBlt(mem, 0, 0, w, h, Some(screen), 0, 0, SRCCOPY);
            let mut info = BITMAPINFO {
                bmiHeader: BITMAPINFOHEADER {
                    biSize: std::mem::size_of::<BITMAPINFOHEADER>() as u32,
                    biWidth: w,
                    biHeight: -h, // top-down rows
                    biPlanes: 1,
                    biBitCount: 32,
                    biCompression: BI_RGB.0,
                    ..Default::default()
                },
                ..Default::default()
            };
            let mut pixels = vec![0u8; (w * h * 4) as usize];
            let lines = if copied.is_ok() {
                GetDIBits(
                    mem,
                    bitmap,
                    0,
                    h as u32,
                    Some(pixels.as_mut_ptr().cast()),
                    &mut info,
                    DIB_RGB_COLORS,
                )
            } else {
                0
            };
            SelectObject(mem, old);
            let _ = DeleteObject(bitmap.into());
            let _ = DeleteDC(mem);
            ReleaseDC(None, screen);
            if lines == 0 {
                // The lock screen and UAC prompts cannot be read.
                return Err("The PC is locked or showing a secure screen".into());
            }
            Ok((w as u32, h as u32, pixels))
        }
    }
}

#[cfg(not(windows))]
mod capture {
    pub fn primary() -> Result<(u32, u32, Vec<u8>), String> {
        Err("Screen capture is Windows only".into())
    }
}

// ---------------------------------------------------------------- Sensors

#[derive(Debug, Clone, Default, Serialize)]
pub(crate) struct Sensors {
    /// The CPU temperature in °C: the fan helper's reading, or a laptop's thermal zone; none on a
    /// desktop without the helper.
    pub(crate) cpu_celsius: Option<f32>,
    pub(crate) gpu_celsius: Option<f32>,
    /// 0-100, when the PC has a battery.
    pub(crate) battery_percent: Option<u8>,
    pub(crate) plugged_in: Option<bool>,
    pub(crate) charging: Option<bool>,
}

/// When the temperatures were read, then CPU and GPU in °C.
type TempReading = (Instant, Option<f32>, Option<f32>);
static TEMPS: Mutex<Option<TempReading>> = Mutex::new(None);

async fn sensors() -> ApiResult<Sensors> {
    let s = tokio::task::spawn_blocking(read_sensors)
        .await
        .map_err(internal)?;
    Ok(Json(s))
}

pub(crate) fn read_sensors() -> Sensors {
    let (cpu, gpu) = cached_temps();
    let mut s = Sensors {
        cpu_celsius: cpu,
        gpu_celsius: gpu,
        ..Default::default()
    };
    battery(&mut s);
    s
}

fn cached_temps() -> (Option<f32>, Option<f32>) {
    let mut guard = TEMPS.lock().unwrap_or_else(|e| e.into_inner());
    if let Some((at, cpu, gpu)) = *guard
        && at.elapsed() < SENSOR_CACHE
    {
        return (cpu, gpu);
    }
    let laptop = crate::laptop::is_laptop();
    // The ACPI thermal zone only means something on a laptop; on a desktop it is a fixed fake
    // value (17 C on a Ryzen at idle), so it is not even read there.
    let acpi = if laptop {
        run_hidden(
            &kynthos_setup::elevate::powershell_exe(),
            &[
                "-NoProfile",
                "-Command",
                "(Get-CimInstance Win32_PerfFormattedData_Counters_ThermalZoneInformation | Measure-Object HighPrecisionTemperature -Maximum).Maximum",
            ],
        )
        .as_deref()
        .and_then(tenths_kelvin_to_celsius)
    } else {
        None
    };
    let helper = crate::hw_case_fans::status().and_then(|h| h.cpu_celsius);
    let cpu = choose_cpu_temp(helper, acpi);
    if cpu.is_none() {
        log_once(
            "cpu-temp",
            "CPU temperature unavailable: no fan helper reading and no trustworthy thermal zone",
        );
    }
    // AMD through its own driver library, else NVIDIA through nvidia-smi.
    let gpu = crate::hw_amd::read()
        .and_then(|a| a.celsius)
        .or_else(nvidia_celsius);
    if gpu.is_none() {
        log_once(
            "gpu-temp",
            "GPU temperature unavailable: neither the AMD driver nor nvidia-smi answered",
        );
    }
    *guard = Some((Instant::now(), cpu, gpu));
    (cpu, gpu)
}

fn nvidia_celsius() -> Option<f32> {
    let nvidia_smi = kynthos_setup::elevate::system32_dir().join("nvidia-smi.exe");
    run_hidden(
        &nvidia_smi.to_string_lossy(),
        &[
            "--query-gpu=temperature.gpu",
            "--format=csv,noheader,nounits",
        ],
    )
    .and_then(|t| t.lines().next()?.trim().parse::<f32>().ok())
}

/// The CPU temperature to show: the fan helper's reading (LibreHardwareMonitor, the real CPU
/// sensor) first, else the laptop's thermal zone, else nothing. A missing value beats a wrong one.
fn choose_cpu_temp(helper: Option<f64>, acpi: Option<f32>) -> Option<f32> {
    helper
        .filter(|c| (0.0..=125.0).contains(c))
        .map(|c| c.round() as f32)
        .or(acpi)
}

/// Logs a "why is this sensor empty" reason the first time only.
fn log_once(key: &'static str, reason: &str) {
    static SEEN: Mutex<Vec<&'static str>> = Mutex::new(Vec::new());
    let mut seen = SEEN.lock().unwrap_or_else(|e| e.into_inner());
    if !seen.contains(&key) {
        seen.push(key);
        tracing::info!("{reason}");
    }
}

/// Windows reports thermal zones in tenths of a kelvin ("3552" = 82 °C, whole degrees).
fn tenths_kelvin_to_celsius(text: &str) -> Option<f32> {
    let tenths: f32 = text.trim().parse().ok()?;
    let c = tenths / 10.0 - 273.15;
    (-20.0..=150.0).contains(&c).then(|| c.round())
}

/// Reads the dedicated graphics memory counter (the busiest adapter) and the largest adapter's
/// size from the display class registry keys, as "usedBytes,totalBytes". Works for AMD and Intel.
/// (`Win32_VideoController.AdapterRAM` is a 32-bit field and stops at 4 GB, so it is not used.)
const WINDOWS_GPU_MEMORY_SCRIPT: &str = "$u=(Get-Counter '\\GPU Adapter Memory(*)\\Dedicated Usage' -ErrorAction Stop).CounterSamples | Measure-Object CookedValue -Maximum; \
$t=Get-ItemProperty 'HKLM:\\SYSTEM\\CurrentControlSet\\Control\\Class\\{4d36e968-e325-11ce-bfc1-08002be10318}\\0*' -ErrorAction SilentlyContinue | ForEach-Object { $_.'HardwareInformation.qwMemorySize' } | Measure-Object -Maximum; \
'{0},{1}' -f [int64]$u.Maximum, [int64]$t.Maximum";

type MemReading = (Instant, Option<(u32, u32)>);
static MEMORY: Mutex<Option<MemReading>> = Mutex::new(None);

/// The graphics card's memory in use and in total, in MB: `nvidia-smi` for NVIDIA, Windows
/// performance counters for AMD and Intel. Cached briefly because the fallback starts PowerShell.
pub(crate) fn gpu_memory_mb() -> Option<(u32, u32)> {
    let mut guard = MEMORY.lock().unwrap_or_else(|e| e.into_inner());
    if let Some((at, value)) = *guard
        && at.elapsed() < SENSOR_CACHE
    {
        return value;
    }
    let value = read_gpu_memory();
    if value.is_none() {
        log_once(
            "gpu-memory",
            "GPU memory unavailable: neither nvidia-smi nor the Windows GPU counters answered",
        );
    }
    *guard = Some((Instant::now(), value));
    value
}

fn read_gpu_memory() -> Option<(u32, u32)> {
    let nvidia_smi = kynthos_setup::elevate::system32_dir().join("nvidia-smi.exe");
    let nvidia = run_hidden(
        &nvidia_smi.to_string_lossy(),
        &[
            "--query-gpu=memory.used,memory.total",
            "--format=csv,noheader,nounits",
        ],
    )
    .and_then(|t| parse_gpu_memory(&t));
    nvidia.or_else(|| {
        run_hidden(
            &kynthos_setup::elevate::powershell_exe(),
            &["-NoProfile", "-Command", WINDOWS_GPU_MEMORY_SCRIPT],
        )
        .and_then(|t| parse_gpu_memory_bytes(&t))
    })
}

const BYTES_PER_MB: u64 = 1024 * 1024;

/// "8589934592,17163091968" (bytes used, bytes total) as MB; None if the total is zero or unreadable.
fn parse_gpu_memory_bytes(text: &str) -> Option<(u32, u32)> {
    let (used, total) = text.lines().next()?.split_once(',')?;
    let used: u64 = used.trim().parse().ok()?;
    let total: u64 = total.trim().parse().ok()?;
    if total == 0 {
        return None;
    }
    let mb = |b: u64| u32::try_from(b / BYTES_PER_MB).unwrap_or(u32::MAX);
    Some((mb(used).min(mb(total)), mb(total)))
}

/// "2100, 4096" (MB used, MB total) from the first line of nvidia-smi's output.
fn parse_gpu_memory(text: &str) -> Option<(u32, u32)> {
    let (used, total) = text.lines().next()?.split_once(',')?;
    Some((used.trim().parse().ok()?, total.trim().parse().ok()?))
}

pub(crate) fn run_hidden(program: &str, args: &[&str]) -> Option<String> {
    let mut cmd = std::process::Command::new(program);
    cmd.args(args);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }
    let out = cmd.output().ok()?;
    out.status
        .success()
        .then(|| String::from_utf8_lossy(&out.stdout).to_string())
}

#[cfg(windows)]
fn battery(s: &mut Sensors) {
    use windows::Win32::System::Power::{GetSystemPowerStatus, SYSTEM_POWER_STATUS};
    let mut st = SYSTEM_POWER_STATUS::default();
    // SAFETY: `st` is a valid SYSTEM_POWER_STATUS to fill.
    if unsafe { GetSystemPowerStatus(&mut st) }.is_err() {
        return;
    }
    const NO_BATTERY: u8 = 128;
    const UNKNOWN: u8 = 255;
    s.plugged_in = match st.ACLineStatus {
        0 => Some(false),
        1 => Some(true),
        _ => None,
    };
    if st.BatteryFlag != UNKNOWN && st.BatteryFlag & NO_BATTERY == 0 {
        s.charging = Some(st.BatteryFlag & 8 != 0);
        if st.BatteryLifePercent <= 100 {
            s.battery_percent = Some(st.BatteryLifePercent);
        }
    }
}

#[cfg(not(windows))]
fn battery(_: &mut Sensors) {}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cpu_temperature_prefers_the_helper_and_never_invents_one() {
        assert_eq!(choose_cpu_temp(Some(41.4), Some(17.0)), Some(41.0));
        assert_eq!(choose_cpu_temp(None, Some(55.0)), Some(55.0));
        assert_eq!(choose_cpu_temp(None, None), None);
        // A helper value that cannot be right is ignored.
        assert_eq!(choose_cpu_temp(Some(-300.0), None), None);
    }

    #[test]
    fn gpu_memory_is_read_from_the_first_line() {
        assert_eq!(parse_gpu_memory("2100, 4096\r\n"), Some((2100, 4096)));
        assert_eq!(parse_gpu_memory("x, 4096"), None);
        assert_eq!(parse_gpu_memory(""), None);
    }

    #[test]
    fn windows_counter_bytes_become_megabytes() {
        assert_eq!(
            parse_gpu_memory_bytes("8589934592,17163091968\r\n"),
            Some((8192, 16368))
        );
        assert_eq!(parse_gpu_memory_bytes("0,0"), None);
        assert_eq!(parse_gpu_memory_bytes("junk"), None);
        // A counter above the card's size is capped at the size.
        assert_eq!(parse_gpu_memory_bytes("2097152,1048576"), Some((1, 1)));
    }

    #[test]
    fn thermal_zone_tenths_of_kelvin_become_celsius() {
        assert_eq!(tenths_kelvin_to_celsius("3552\r\n"), Some(82.0));
        assert_eq!(tenths_kelvin_to_celsius("2732"), Some(0.0));
        assert_eq!(tenths_kelvin_to_celsius("0"), None);
        assert_eq!(tenths_kelvin_to_celsius(""), None);
    }
}
