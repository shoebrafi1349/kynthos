//! Screen match: samples the primary display at 200 ms intervals (64x36 via Windows GDI),
//! extracts the dominant colour, applies a 400 ms soft fade, and feeds `LightsEngine`.

use crate::hw_lights::{LightsEngine, dominant_color};
use image::RgbaImage;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::sync::Notify;

const CAPTURE_INTERVAL: Duration = Duration::from_millis(200);
const ERROR_RETRY_INTERVAL: Duration = Duration::from_secs(2);
const FADE_TAU: Duration = Duration::from_millis(400);
const SAMPLE_W: i32 = 64;
const SAMPLE_H: i32 = 36;

/// Average RGB across all opaque pixels, used when a picture is too grey/dark for `dominant_color`.
pub fn average_color(img: &RgbaImage) -> [u8; 3] {
    let mut sum = [0u64; 3];
    let mut count = 0u64;
    for p in img.pixels() {
        let [r, g, b, a] = p.0;
        if a < 128 {
            continue;
        }
        sum[0] += u64::from(r);
        sum[1] += u64::from(g);
        sum[2] += u64::from(b);
        count += 1;
    }
    if count == 0 {
        return [0, 0, 0];
    }
    [
        (sum[0] / count) as u8,
        (sum[1] / count) as u8,
        (sum[2] / count) as u8,
    ]
}

/// Picks the dominant vivid colour of a frame, falling back to the average colour on grey or dark
/// frames so the lights still follow dark scenes cleanly.
pub fn sample_screen_color(img: &RgbaImage) -> [u8; 3] {
    dominant_color(img).unwrap_or_else(|| average_color(img))
}

/// Exponentially fades floating-point RGB `current` toward `target` with time constant `tau`.
pub fn fade_rgb(current: [f64; 3], target: [u8; 3], dt: Duration, tau: Duration) -> [f64; 3] {
    let tau_s = tau.as_secs_f64();
    if tau_s <= 0.0 {
        return target.map(f64::from);
    }
    let dt_s = dt.as_secs_f64().max(0.0);
    let alpha = (1.0 - (-dt_s / tau_s).exp()).clamp(0.0, 1.0);
    [0, 1, 2].map(|i| {
        let t = f64::from(target[i]);
        (current[i] + (t - current[i]) * alpha).clamp(0.0, 255.0)
    })
}

/// Pure single-step fade between optional `u8` colours.
pub fn fade_step(
    current: Option<[u8; 3]>,
    target: [u8; 3],
    dt: Duration,
    tau: Duration,
) -> [u8; 3] {
    let Some(cur) = current else {
        return target;
    };
    let next = fade_rgb(cur.map(f64::from), target, dt, tau);
    next.map(|c| c.round().clamp(0.0, 255.0) as u8)
}

#[cfg(windows)]
mod gdi {
    use super::{SAMPLE_H, SAMPLE_W};
    use image::RgbaImage;
    use windows::Win32::Graphics::Gdi::{
        BI_RGB, BITMAPINFO, BITMAPINFOHEADER, CreateCompatibleBitmap, CreateCompatibleDC,
        DIB_RGB_COLORS, DeleteDC, DeleteObject, GetDC, GetDIBits, HALFTONE, ReleaseDC, SRCCOPY,
        SelectObject, SetBrushOrgEx, SetStretchBltMode, StretchBlt,
    };
    use windows::Win32::UI::WindowsAndMessaging::{GetSystemMetrics, SM_CXSCREEN, SM_CYSCREEN};

    trait GdiOk {
        fn ok(self) -> bool;
    }

    impl GdiOk for windows::core::BOOL {
        fn ok(self) -> bool {
            self.as_bool()
        }
    }

    impl GdiOk for windows::core::Result<()> {
        fn ok(self) -> bool {
            self.is_ok()
        }
    }

    pub fn capture_64x36() -> Result<RgbaImage, String> {
        // SAFETY: plain GDI calls on the blocking thread; every DC and bitmap created here is
        // released before returning.
        unsafe {
            let w = GetSystemMetrics(SM_CXSCREEN);
            let h = GetSystemMetrics(SM_CYSCREEN);
            if w <= 0 || h <= 0 {
                return Err("No primary display to read".into());
            }
            let screen = GetDC(None);
            if screen.is_invalid() {
                return Err("The screen cannot be read right now".into());
            }
            let mem = CreateCompatibleDC(Some(screen));
            if mem.is_invalid() {
                ReleaseDC(None, screen);
                return Err("Could not prepare screen capture".into());
            }
            let bitmap = CreateCompatibleBitmap(screen, SAMPLE_W, SAMPLE_H);
            if bitmap.is_invalid() {
                let _ = DeleteDC(mem);
                ReleaseDC(None, screen);
                return Err("Could not allocate screen sample".into());
            }
            let old = SelectObject(mem, bitmap.into());
            let _ = SetStretchBltMode(mem, HALFTONE);
            let _ = SetBrushOrgEx(mem, 0, 0, None);
            let copied = GdiOk::ok(StretchBlt(
                mem,
                0,
                0,
                SAMPLE_W,
                SAMPLE_H,
                Some(screen),
                0,
                0,
                w,
                h,
                SRCCOPY,
            ));

            let mut info = BITMAPINFO {
                bmiHeader: BITMAPINFOHEADER {
                    biSize: std::mem::size_of::<BITMAPINFOHEADER>() as u32,
                    biWidth: SAMPLE_W,
                    biHeight: -SAMPLE_H,
                    biPlanes: 1,
                    biBitCount: 32,
                    biCompression: BI_RGB.0,
                    ..Default::default()
                },
                ..Default::default()
            };
            let mut bgra = vec![0u8; (SAMPLE_W * SAMPLE_H * 4) as usize];
            let lines = if copied {
                GetDIBits(
                    mem,
                    bitmap,
                    0,
                    SAMPLE_H as u32,
                    Some(bgra.as_mut_ptr().cast()),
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
                return Err("The PC is locked or showing protected content".into());
            }

            let mut rgba = Vec::with_capacity(bgra.len());
            for px in bgra.as_chunks::<4>().0 {
                rgba.extend_from_slice(&[px[2], px[1], px[0], 255]);
            }
            RgbaImage::from_raw(SAMPLE_W as u32, SAMPLE_H as u32, rgba)
                .ok_or_else(|| "Screen sample had an unexpected size".to_string())
        }
    }
}

/// Captures the primary display downscaled to 64x36 RGBA.
#[cfg(windows)]
pub fn capture_primary_64x36() -> Result<RgbaImage, String> {
    gdi::capture_64x36()
}

/// Non-Windows compile stub returning an error; `capture_primary_color` returns `None`.
#[cfg(not(windows))]
pub fn capture_primary_64x36() -> Result<RgbaImage, String> {
    Err("Screen match is only available on Windows".into())
}

/// Captures the primary screen and returns its dominant/average colour (`None` on non-Windows or
/// capture failure).
pub fn capture_primary_color() -> Option<[u8; 3]> {
    #[cfg(windows)]
    {
        capture_primary_64x36()
            .ok()
            .map(|img| sample_screen_color(&img))
    }
    #[cfg(not(windows))]
    {
        None
    }
}

struct ControllerState {
    running: bool,
    generation: u64,
}

/// Owns the screen-match capture loop lifecycle: runs only while screen match and lights are on.
#[derive(Clone)]
pub struct ScreenMatchController {
    state: Arc<Mutex<ControllerState>>,
    active_gen: Arc<AtomicU64>,
    enabled: Arc<AtomicBool>,
    stop: Arc<Notify>,
}

impl Default for ScreenMatchController {
    fn default() -> Self {
        Self::new()
    }
}

impl ScreenMatchController {
    pub fn new() -> Self {
        Self {
            state: Arc::new(Mutex::new(ControllerState {
                running: false,
                generation: 0,
            })),
            active_gen: Arc::new(AtomicU64::new(0)),
            enabled: Arc::new(AtomicBool::new(false)),
            stop: Arc::new(Notify::new()),
        }
    }

    /// Starts the capture loop when `active` becomes `true`, or stops it and clears the screen
    /// colour when `active` becomes `false`.
    pub fn sync(&self, active: bool, engine: &LightsEngine) {
        let mut g = self.state.lock().unwrap_or_else(|e| e.into_inner());
        if active {
            if g.running {
                return;
            }
            g.running = true;
            g.generation = g.generation.wrapping_add(1);
            let generation = g.generation;
            self.active_gen.store(generation, Ordering::SeqCst);
            self.enabled.store(true, Ordering::SeqCst);
            drop(g);

            let me = self.clone();
            let engine = engine.clone();
            tauri::async_runtime::spawn(async move {
                me.run_loop(generation, engine).await;
            });
        } else {
            if !g.running && !self.enabled.load(Ordering::SeqCst) {
                return;
            }
            g.running = false;
            g.generation = g.generation.wrapping_add(1);
            self.active_gen.store(g.generation, Ordering::SeqCst);
            self.enabled.store(false, Ordering::SeqCst);
            drop(g);
            self.stop.notify_waiters();
            engine.set_screen_color(None);
        }
    }

    async fn run_loop(&self, generation: u64, engine: LightsEngine) {
        let mut faded: Option<[f64; 3]> = None;
        let mut last_step = Instant::now();
        let mut logged_err = false;

        while self.enabled.load(Ordering::SeqCst)
            && self.active_gen.load(Ordering::SeqCst) == generation
        {
            let res = tokio::task::spawn_blocking(capture_primary_64x36).await;
            if !self.enabled.load(Ordering::SeqCst)
                || self.active_gen.load(Ordering::SeqCst) != generation
            {
                break;
            }

            let delay = match res {
                Ok(Ok(img)) => {
                    logged_err = false;
                    let now = Instant::now();
                    let dt = now.saturating_duration_since(last_step);
                    last_step = now;

                    let target = sample_screen_color(&img);
                    let next = match faded {
                        None => target.map(f64::from),
                        Some(cur) => fade_rgb(cur, target, dt, FADE_TAU),
                    };
                    faded = Some(next);
                    let rounded = next.map(|c| c.round().clamp(0.0, 255.0) as u8);
                    engine.set_screen_color(Some(rounded));
                    CAPTURE_INTERVAL
                }
                Ok(Err(msg)) => {
                    if !logged_err {
                        logged_err = true;
                        tracing::warn!("lights: screen match waiting ({msg})");
                    }
                    last_step = Instant::now();
                    ERROR_RETRY_INTERVAL
                }
                Err(e) => {
                    if !logged_err {
                        logged_err = true;
                        tracing::warn!("lights: screen match task error ({e})");
                    }
                    last_step = Instant::now();
                    ERROR_RETRY_INTERVAL
                }
            };

            tokio::select! {
                _ = tokio::time::sleep(delay) => {}
                _ = self.stop.notified() => {}
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sample_screen_color_prefers_vivid_dominant_and_falls_back_to_average_on_grey() {
        let mut vivid = RgbaImage::from_pixel(64, 36, image::Rgba([20, 20, 20, 255]));
        for x in 0..48 {
            for y in 0..36 {
                vivid.put_pixel(x, y, image::Rgba([230, 40, 20, 255]));
            }
        }
        let c = sample_screen_color(&vivid);
        assert!(c[0] > 200 && c[1] < 60 && c[2] < 40, "got {c:?}");

        let grey = RgbaImage::from_pixel(16, 16, image::Rgba([90, 90, 90, 255]));
        assert_eq!(sample_screen_color(&grey), [90, 90, 90]);
    }

    #[test]
    fn fade_moves_smoothly_toward_target_over_time_constant() {
        assert_eq!(
            fade_step(None, [200, 100, 50], Duration::from_millis(200), FADE_TAU),
            [200, 100, 50]
        );

        let mid = fade_step(
            Some([0, 0, 0]),
            [255, 0, 0],
            Duration::from_millis(400),
            FADE_TAU,
        );
        // After 1 * tau, 1 - e^-1 ~= 0.632 of 255 ~= 161.
        assert!((155..=168).contains(&mid[0]), "got {mid:?}");
        assert_eq!(mid[1], 0);

        let mut f = [0.0, 0.0, 0.0];
        for _ in 0..20 {
            f = fade_rgb(f, [200, 120, 40], Duration::from_millis(200), FADE_TAU);
        }
        let settled = f.map(|c| c.round() as u8);
        assert_eq!(settled, [200, 120, 40]);
    }
}
