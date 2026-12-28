//! Pure per-LED renderer for all 10 PC light effects in Direct mode.
//!
//! Speed mappings (`s = speed.min(100) / 100.0`):
//! - `breathe`: period = `4.0 - 3.0 * s` seconds (4.0 s at 0, ~2.0 s at 67, 1.0 s at 100)
//! - `flash`: period = `2.0 - 1.6 * s` seconds (2.0 s at 0, 0.4 s at 100)
//! - `double_flash`: period = `2.5 - 1.7 * s` seconds (2.5 s at 0, 0.8 s at 100)
//! - `colour_cycle`: full hue cycle = `12.0 - 10.0 * s` seconds (12.0 s at 0, 2.0 s at 100)
//! - `wave`: cycle = `6.0 - 5.0 * s` seconds (6.0 s at 0, 1.0 s at 100)
//! - `random`: fixed `0.5` s step per frame (per-LED deterministic hash)
//! - `gradient`: smooth back-and-forth scroll = `20.0 - 15.0 * s` seconds (exact endpoints at t = 0)
//! - `colour_shift`: transition per colour = `3.0 - 2.4 * s` seconds (3.0 s at 0, 0.6 s at 100)
//! - `dazzle`: sparkle step = `0.35 - 0.27 * s` seconds (0.35 s at 0, 0.08 s at 100)

use super::model::parse_wave_style;
use crate::hw_effects::{hsv_to_rgb, scale};
use std::time::Duration;

const BLACK: [u8; 3] = [0, 0, 0];

/// Returns whether `effect` changes over time (requires frame ticks in Direct mode).
pub fn is_animated(effect: &str) -> bool {
    matches!(
        effect,
        "breathe"
            | "flash"
            | "double_flash"
            | "colour_cycle"
            | "rainbow"
            | "wave"
            | "random"
            | "gradient"
            | "colour_shift"
            | "dazzle"
    )
}

/// Target Direct-mode frame interval: 100 ms (10 fps) for GPU, 33 ms (30 fps) for other devices.
pub fn frame_interval(is_gpu: bool) -> Duration {
    if is_gpu {
        Duration::from_millis(100)
    } else {
        Duration::from_millis(33)
    }
}

/// Pure per-LED effect renderer. `t` is seconds since the effect started; `seed` makes
/// `random` and `dazzle` deterministic for a given seed and time.
#[allow(clippy::too_many_arguments)]
pub fn render(
    effect: &str,
    colors: &[[u8; 3]],
    speed: u8,
    brightness: u8,
    wave_style: Option<&str>,
    led_count: usize,
    t: f64,
    seed: u64,
) -> Vec<[u8; 3]> {
    if led_count == 0 {
        return Vec::new();
    }
    let bright = u32::from(brightness.min(100));
    if bright == 0 {
        return vec![BLACK; led_count];
    }

    let t = if t.is_finite() && t > 0.0 { t } else { 0.0 };
    let s = f64::from(speed.min(100)) / 100.0;
    let c0 = colors.first().copied().unwrap_or(BLACK);

    let raw = match effect {
        // Several colours alternate LED by LED.
        "still" => alternating(colors, led_count),
        // Several colours sit in even bands; the whole strip pulses together.
        "breathe" => {
            let period = 4.0 - 3.0 * s;
            // Full at t = 0, darkest at half a period (the same rhythm as before).
            let level = 0.5 * (1.0 + (std::f64::consts::TAU * t / period).cos());
            banded(colors, led_count)
                .into_iter()
                .map(|c| lerp_rgb(BLACK, c, level))
                .collect()
        }
        "flash" => {
            let period = 2.0 - 1.6 * s;
            let phase = (t / period).fract();
            if phase < 0.5 {
                banded(colors, led_count)
            } else {
                vec![BLACK; led_count]
            }
        }
        "double_flash" => {
            let period = 2.5 - 1.7 * s;
            let phase = (t / period).fract();
            let on = (0.0..0.12).contains(&phase) || (0.24..0.36).contains(&phase);
            if on {
                banded(colors, led_count)
            } else {
                vec![BLACK; led_count]
            }
        }
        "colour_cycle" | "rainbow" => {
            let period = 12.0 - 10.0 * s;
            let hue = ((t / period) * 360.0).rem_euclid(360.0) as f32;
            vec![hsv_to_rgb(hue, 1.0, 1.0); led_count]
        }
        "wave" => render_wave(wave_style, led_count, t, s),
        "random" => render_random(led_count, t, seed),
        "gradient" => render_gradient(colors, led_count, t, s),
        "colour_shift" => render_colour_shift(colors, led_count, t, s),
        "dazzle" => render_dazzle(colors, led_count, t, s, seed),
        _ => vec![c0; led_count],
    };

    raw.into_iter().map(|rgb| scale(rgb, bright)).collect()
}

/// The colours one LED after another, repeating (red, white, blue, red, ...). Black without colours.
pub(crate) fn alternating(colors: &[[u8; 3]], led_count: usize) -> Vec<[u8; 3]> {
    if colors.is_empty() {
        return vec![BLACK; led_count];
    }
    (0..led_count).map(|i| colors[i % colors.len()]).collect()
}

/// The colours as equal blocks along the strip, in order. Black without colours.
pub(crate) fn banded(colors: &[[u8; 3]], led_count: usize) -> Vec<[u8; 3]> {
    if colors.is_empty() {
        return vec![BLACK; led_count];
    }
    (0..led_count)
        .map(|i| colors[(i * colors.len() / led_count).min(colors.len() - 1)])
        .collect()
}

fn lerp_rgb(a: [u8; 3], b: [u8; 3], t: f64) -> [u8; 3] {
    let t = t.clamp(0.0, 1.0);
    [0, 1, 2].map(|i| {
        let av = f64::from(a[i]);
        let bv = f64::from(b[i]);
        (av + (bv - av) * t).round().clamp(0.0, 255.0) as u8
    })
}

fn splitmix64(mut x: u64) -> u64 {
    x = x.wrapping_add(0x9E37_79B9_7F4A_7C15);
    x = (x ^ (x >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
    x = (x ^ (x >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
    x ^ (x >> 31)
}

fn render_wave(wave_style: Option<&str>, led_count: usize, t: f64, s: f64) -> Vec<[u8; 3]> {
    let style = wave_style.and_then(parse_wave_style).unwrap_or(1);
    let period = 6.0 - 5.0 * s;
    let shift = t / period;
    (0..led_count)
        .map(|i| {
            let u = if led_count <= 1 {
                0.0
            } else {
                i as f64 / led_count as f64
            };
            let hue = match style {
                2 => (u + shift) * 360.0,
                3 => (u * 2.0 - shift) * 360.0,
                4 => {
                    let dist = (u - 0.5).abs() * 2.0;
                    (dist - shift) * 360.0
                }
                _ => (u - shift) * 360.0,
            };
            hsv_to_rgb(hue.rem_euclid(360.0) as f32, 1.0, 1.0)
        })
        .collect()
}

fn render_random(led_count: usize, t: f64, seed: u64) -> Vec<[u8; 3]> {
    let step = (t / 0.5).floor() as u64;
    (0..led_count)
        .map(|i| {
            let h = splitmix64(
                seed ^ step.wrapping_mul(0x517C_C1B7_2722_0A95)
                    ^ (i as u64).wrapping_mul(0x94D0_49BB_1331_11EB),
            );
            let hue = (h % 360) as f32;
            hsv_to_rgb(hue, 1.0, 1.0)
        })
        .collect()
}

fn render_gradient(colors: &[[u8; 3]], led_count: usize, t: f64, s: f64) -> Vec<[u8; 3]> {
    if colors.is_empty() {
        return vec![BLACK; led_count];
    }
    if colors.len() == 1 || led_count == 1 {
        return vec![colors[0]; led_count];
    }
    let period = 20.0 - 15.0 * s;
    let offset = (t / period).rem_euclid(2.0);
    let last_color = colors.len() - 1;
    let denom = (led_count - 1) as f64;
    (0..led_count)
        .map(|i| {
            let u = i as f64 / denom;
            let folded = 1.0 - ((u + offset).rem_euclid(2.0) - 1.0).abs();
            let pos = folded * (last_color as f64);
            let idx = (pos.floor() as usize).min(last_color - 1);
            let frac = pos - idx as f64;
            lerp_rgb(colors[idx], colors[idx + 1], frac)
        })
        .collect()
}

fn render_colour_shift(colors: &[[u8; 3]], led_count: usize, t: f64, s: f64) -> Vec<[u8; 3]> {
    if colors.is_empty() {
        return vec![BLACK; led_count];
    }
    if colors.len() == 1 {
        return vec![colors[0]; led_count];
    }
    let step_dur = 3.0 - 2.4 * s;
    let pos = t / step_dur;
    let idx = (pos.floor() as usize) % colors.len();
    let next = (idx + 1) % colors.len();
    let frac = pos.fract();
    vec![lerp_rgb(colors[idx], colors[next], frac); led_count]
}

fn render_dazzle(colors: &[[u8; 3]], led_count: usize, t: f64, s: f64, seed: u64) -> Vec<[u8; 3]> {
    if colors.is_empty() {
        return vec![BLACK; led_count];
    }
    let tick_dur = 0.35 - 0.27 * s;
    let step = (t / tick_dur).floor() as u64;
    (0..led_count)
        .map(|i| {
            let h = splitmix64(
                seed ^ step.wrapping_mul(0x9E37_79B9_7F4A_7C15)
                    ^ (i as u64).wrapping_mul(0xBF58_476D_1CE4_E5B9),
            );
            if (h & 0xFF) < 85 {
                let idx = ((h >> 8) as usize) % colors.len();
                colors[idx]
            } else {
                BLACK
            }
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    const ALL_EFFECTS: [&str; 10] = [
        "still",
        "breathe",
        "flash",
        "double_flash",
        "colour_cycle",
        "wave",
        "random",
        "gradient",
        "colour_shift",
        "dazzle",
    ];

    #[test]
    fn animation_flags_and_frame_intervals_match_contract() {
        assert!(!is_animated("still"));
        for eff in ALL_EFFECTS.iter().skip(1) {
            assert!(is_animated(eff), "{eff} should be animated");
        }
        assert_eq!(frame_interval(false), Duration::from_millis(33));
        assert_eq!(frame_interval(true), Duration::from_millis(100));
    }

    #[test]
    fn led_count_brightness_zero_scaling_and_empty_colors_work_for_all_effects() {
        let palette = [[200, 100, 50], [50, 100, 200], [100, 200, 50]];
        for eff in ALL_EFFECTS {
            assert!(render(eff, &palette, 50, 100, None, 0, 0.3, 1).is_empty());
            let zero = render(eff, &palette, 50, 0, None, 12, 0.3, 1);
            assert_eq!(zero, vec![BLACK; 12], "{eff} brightness 0");
            let empty = render(eff, &[], 50, 100, None, 8, 0.3, 1);
            assert_eq!(empty.len(), 8, "{eff} empty colors");
            let normal = render(eff, &palette, 50, 100, None, 10, 0.3, 1);
            assert_eq!(normal.len(), 10, "{eff} led count");
        }

        let scaled = render("still", &[[200, 100, 50]], 50, 50, None, 3, 0.0, 0);
        assert_eq!(scaled, vec![[100, 50, 25]; 3]);
    }

    #[test]
    fn still_is_constant_over_time() {
        let a = render("still", &[[12, 34, 56]], 50, 100, None, 6, 0.0, 0);
        let b = render("still", &[[12, 34, 56]], 50, 100, None, 6, 42.5, 99);
        assert_eq!(a, b);
    }

    #[test]
    fn breathe_period_at_speed_67_is_about_two_seconds() {
        let c = [[240, 120, 60]];
        let at_0 = render("breathe", &c, 67, 100, None, 4, 0.0, 0);
        let at_1 = render("breathe", &c, 67, 100, None, 4, 1.0, 0);
        let at_2 = render("breathe", &c, 67, 100, None, 4, 2.0, 0);
        assert_eq!(at_0, vec![[240, 120, 60]; 4]);
        assert!(
            at_1[0][0] < 10,
            "midpoint should dip near black: {:?}",
            at_1[0]
        );
        for ch in 0..3 {
            assert!(
                at_0[0][ch].abs_diff(at_2[0][ch]) <= 2,
                "t=0 {:?} vs t=2 {:?}",
                at_0[0],
                at_2[0]
            );
        }
    }

    #[test]
    fn several_colours_alternate_in_still_and_sit_in_bands_when_animated() {
        let c = [[200, 0, 0], [0, 200, 0], [0, 0, 200]];
        // Still: one colour per LED, repeating.
        assert_eq!(
            render("still", &c, 50, 100, None, 7, 0.0, 0),
            vec![c[0], c[1], c[2], c[0], c[1], c[2], c[0]]
        );
        // Flash on-phase: three even bands of two LEDs; off-phase: black.
        assert_eq!(
            render("flash", &c, 50, 100, None, 6, 0.1, 0),
            vec![c[0], c[0], c[1], c[1], c[2], c[2]]
        );
        assert_eq!(
            render("flash", &c, 50, 100, None, 6, 0.7, 0),
            vec![BLACK; 6]
        );
        // Double flash first pulse uses the same bands.
        assert_eq!(
            render("double_flash", &c, 0, 100, None, 3, 0.1, 0),
            vec![c[0], c[1], c[2]]
        );
        // Breathe at full level (t = 0): the bands at full brightness.
        assert_eq!(
            render("breathe", &c[..2], 100, 100, None, 4, 0.0, 0),
            vec![c[0], c[0], c[1], c[1]]
        );
        // Breathe at its dimmest (speed 100, period 1 s, t = 0.5): every band is dark.
        assert_eq!(
            render("breathe", &c[..2], 100, 100, None, 4, 0.5, 0),
            vec![BLACK; 4]
        );
        // No colours at all stays dark rather than panicking.
        assert_eq!(
            render("still", &[], 50, 100, None, 3, 0.0, 0),
            vec![BLACK; 3]
        );
        assert_eq!(
            render("flash", &[], 50, 100, None, 3, 0.1, 0),
            vec![BLACK; 3]
        );
    }

    #[test]
    fn four_led_strip_spreads_two_three_and_four_colours_with_alternating_and_banded() {
        let r = [255, 0, 0];
        let g = [0, 255, 0];
        let b = [0, 0, 255];
        let y = [255, 255, 0];

        assert_eq!(alternating(&[r, g], 4), vec![r, g, r, g]);
        assert_eq!(alternating(&[r, g, b], 4), vec![r, g, b, r]);
        assert_eq!(alternating(&[r, g, b, y], 4), vec![r, g, b, y]);

        assert_eq!(banded(&[r, g], 4), vec![r, r, g, g]);
        assert_eq!(banded(&[r, g, b], 4), vec![r, r, g, b]);
        assert_eq!(banded(&[r, g, b, y], 4), vec![r, g, b, y]);
    }

    #[test]
    fn flash_and_double_flash_alternate() {
        let c = [[255, 0, 128]];
        let on = render("flash", &c, 50, 100, None, 3, 0.1, 0);
        let off = render("flash", &c, 50, 100, None, 3, 0.7, 0);
        assert_eq!(on, vec![c[0]; 3]);
        assert_eq!(off, vec![BLACK; 3]);

        // Speed 0 -> period 2.5 s: pulses at [0..0.3], [0.6..0.9], pause after 0.9.
        assert_eq!(
            render("double_flash", &c, 0, 100, None, 2, 0.1, 0),
            vec![c[0]; 2]
        );
        assert_eq!(
            render("double_flash", &c, 0, 100, None, 2, 0.4, 0),
            vec![BLACK; 2]
        );
        assert_eq!(
            render("double_flash", &c, 0, 100, None, 2, 0.7, 0),
            vec![c[0]; 2]
        );
        assert_eq!(
            render("double_flash", &c, 0, 100, None, 2, 1.5, 0),
            vec![BLACK; 2]
        );
    }

    #[test]
    fn colour_cycle_changes_with_time_and_wave_moves_along_strip() {
        let c0 = render("colour_cycle", &[], 50, 100, None, 4, 0.0, 0);
        let c1 = render("colour_cycle", &[], 50, 100, None, 4, 2.0, 0);
        assert_ne!(c0[0], c1[0]);
        assert!(c0.windows(2).all(|w| w[0] == w[1]));

        let w0 = render("wave", &[], 50, 100, Some("Wave 1"), 12, 0.0, 0);
        let w1 = render("wave", &[], 50, 100, Some("Wave 1"), 12, 0.5, 0);
        assert_ne!(w0[0], w0[4]);
        assert_ne!(w0, w1);

        let w2 = render("wave", &[], 50, 100, Some("Wave 2"), 12, 0.5, 0);
        let w3 = render("wave", &[], 50, 100, Some("Wave 3"), 12, 0.0, 0);
        let w4 = render("wave", &[], 50, 100, Some("Wave 4"), 12, 0.0, 0);
        assert_ne!(w1, w2);
        assert_ne!(w0, w3);
        assert_ne!(w0, w4);
    }

    #[test]
    fn random_is_deterministic_per_seed_and_changes_over_time() {
        let a = render("random", &[], 50, 100, None, 10, 0.0, 1234);
        let b = render("random", &[], 50, 100, None, 10, 0.0, 1234);
        let diff_seed = render("random", &[], 50, 100, None, 10, 0.0, 5678);
        let later = render("random", &[], 50, 100, None, 10, 0.6, 1234);
        assert_eq!(a, b);
        assert_ne!(a, diff_seed);
        assert_ne!(a, later);
    }

    #[test]
    fn gradient_endpoints_match_and_colour_shift_hits_every_colour() {
        let grad_colors = [[255, 0, 0], [0, 255, 0], [0, 0, 255]];
        let g = render("gradient", &grad_colors, 40, 100, None, 10, 0.0, 0);
        assert_eq!(g[0], [255, 0, 0]);
        assert_eq!(g[9], [0, 0, 255]);

        // Speed 0 -> 3.0 s per colour step.
        let shift_colors = [[255, 0, 0], [0, 255, 0], [0, 0, 255]];
        assert_eq!(
            render("colour_shift", &shift_colors, 0, 100, None, 2, 0.0, 0)[0],
            [255, 0, 0]
        );
        assert_eq!(
            render("colour_shift", &shift_colors, 0, 100, None, 2, 3.0, 0)[0],
            [0, 255, 0]
        );
        assert_eq!(
            render("colour_shift", &shift_colors, 0, 100, None, 2, 6.0, 0)[0],
            [0, 0, 255]
        );
    }

    #[test]
    fn dazzle_uses_only_listed_colours_or_black() {
        let allowed = [[255, 40, 0], [0, 200, 255], [180, 0, 255]];
        for step in 0..10 {
            let frame = render(
                "dazzle",
                &allowed,
                80,
                100,
                None,
                36,
                step as f64 * 0.15,
                77,
            );
            for px in frame {
                assert!(
                    px == BLACK || allowed.contains(&px),
                    "unexpected sparkle colour {px:?}"
                );
            }
        }
    }
}
