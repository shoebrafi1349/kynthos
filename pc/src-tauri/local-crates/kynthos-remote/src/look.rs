//! A game's look on the TV (`docs/pc-services-spec.md`, section 3): the accent colour picked from
//! its hero art, and how much extra dark scrim keeps white text readable over it. Computed once
//! here so the TV does no colour work. The method is the one measured on the round 26 page
//! (`pc/doc/mockups/round-26-tv-two-homes.html`, function `analyze`), ported unchanged.

use image::{DynamicImage, imageops::FilterType};
use serde::Serialize;

/// The hero is looked at as a 96 x 54 picture, stretched, as the prototype did.
const WIDTH: u32 = 96;
const HEIGHT: u32 = 54;
/// Hue buckets of 15 degrees.
const BUCKETS: usize = 24;
/// The accent keeps at least this saturation and a lightness inside the band.
const MIN_SATURATION: f32 = 0.75;
const MIN_LIGHTNESS: f32 = 0.45;
const MAX_LIGHTNESS: f32 = 0.58;
/// White text must reach this contrast against the brightest 5 percent behind it.
const TARGET_CONTRAST: f32 = 4.5;
const MAX_SCRIM: f32 = 0.6;
const SCRIM_STEP: f32 = 0.02;
/// The hero fills the top 57 percent of a 16:9 screen (32.3 of 56.25 width units).
const HERO_HEIGHT: f32 = 32.3 / 56.25;
/// Where the title text sits, as screen fractions (start, width), and how finely it is sampled.
const TEXT_X: (f32, f32) = (0.05, 0.45);
const TEXT_Y: (f32, f32) = (0.2, 0.4);
const GRID_X: u32 = 40;
const GRID_Y: u32 = 36;
/// The two stepped dark gradients drawn over every hero: from the bottom and from the left.
const BOTTOM_SCRIM: [(f32, f32); 6] = [
    (0.0, 0.94),
    (0.14, 0.86),
    (0.30, 0.62),
    (0.48, 0.25),
    (0.62, 0.0),
    (1.0, 0.0),
];
const LEFT_SCRIM: [(f32, f32); 4] = [(0.0, 0.72), (0.28, 0.45), (0.56, 0.0), (1.0, 0.0)];
/// The flat veil over the whole slab.
const FLAT_VEIL: f32 = 0.22;

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct Look {
    /// `#rrggbb`, or none when the art has no colour worth picking (grey or very dark or light).
    pub accent: Option<String>,
    /// Extra scrim to add, from 0.0 to 0.6, in steps of 0.02.
    pub scrim: f32,
}

fn to_linear(v: f32) -> f32 {
    let v = v / 255.0;
    if v <= 0.03928 {
        v / 12.92
    } else {
        ((v + 0.055) / 1.055).powf(2.4)
    }
}

fn luminance(r: f32, g: f32, b: f32) -> f32 {
    0.2126 * to_linear(r) + 0.7152 * to_linear(g) + 0.0722 * to_linear(b)
}

fn interpolate(stops: &[(f32, f32)], t: f32) -> f32 {
    for pair in stops.windows(2) {
        let ((t0, a0), (t1, a1)) = (pair[0], pair[1]);
        if t <= t1 {
            return a0 + (a1 - a0) * (t - t0) / (t1 - t0);
        }
    }
    stops.last().map_or(0.0, |s| s.1)
}

fn rgb_to_hsl(r: f32, g: f32, b: f32) -> (f32, f32, f32) {
    let (r, g, b) = (r / 255.0, g / 255.0, b / 255.0);
    let max = r.max(g).max(b);
    let min = r.min(g).min(b);
    let l = (max + min) / 2.0;
    let d = max - min;
    if d == 0.0 {
        return (0.0, 0.0, l);
    }
    let s = d / (1.0 - (2.0 * l - 1.0).abs());
    let mut h = if max == r {
        ((g - b) / d) % 6.0
    } else if max == g {
        (b - r) / d + 2.0
    } else {
        (r - g) / d + 4.0
    } * 60.0;
    if h < 0.0 {
        h += 360.0;
    }
    (h, s, l)
}

fn hsl_to_rgb(h: f32, s: f32, l: f32) -> (f32, f32, f32) {
    let c = (1.0 - (2.0 * l - 1.0).abs()) * s;
    let x = c * (1.0 - ((h / 60.0) % 2.0 - 1.0).abs());
    let m = l - c / 2.0;
    let (r, g, b) = match h {
        h if h < 60.0 => (c, x, 0.0),
        h if h < 120.0 => (x, c, 0.0),
        h if h < 180.0 => (0.0, c, x),
        h if h < 240.0 => (0.0, x, c),
        h if h < 300.0 => (x, 0.0, c),
        _ => (c, 0.0, x),
    };
    ((r + m) * 255.0, (g + m) * 255.0, (b + m) * 255.0)
}

/// The most vivid hue of the picture, clamped to a saturated, mid-light colour.
fn pick_accent(pixels: &[[u8; 3]]) -> Option<String> {
    let mut buckets = [[0.0_f32; 4]; BUCKETS];
    for p in pixels {
        let (r, g, b) = (f32::from(p[0]), f32::from(p[1]), f32::from(p[2]));
        let (h, s, l) = rgb_to_hsl(r, g, b);
        let usable = l > 0.12 && l < 0.9;
        let weight = if usable {
            s * (1.0 - (2.0 * l - 1.0).abs())
        } else {
            0.0
        };
        let bucket = &mut buckets[(h / 15.0).floor() as usize % BUCKETS];
        bucket[0] += weight;
        bucket[1] += r * weight;
        bucket[2] += g * weight;
        bucket[3] += b * weight;
    }
    let best = buckets
        .iter()
        .fold(None::<&[f32; 4]>, |best, b| match best {
            Some(a) if a[0] >= b[0] => Some(a),
            _ => Some(b),
        })?;
    if best[0] <= 0.0 {
        return None;
    }
    let (h, s, l) = rgb_to_hsl(best[1] / best[0], best[2] / best[0], best[3] / best[0]);
    let (r, g, b) = hsl_to_rgb(
        h,
        s.max(MIN_SATURATION),
        l.clamp(MIN_LIGHTNESS, MAX_LIGHTNESS),
    );
    Some(format!(
        "#{:02x}{:02x}{:02x}",
        r.round() as u8,
        g.round() as u8,
        b.round() as u8
    ))
}

/// The slab's own darkening at a screen position (fractions), before any extra scrim.
fn base_alpha(x: f32, y: f32) -> f32 {
    1.0 - (1.0 - interpolate(&BOTTOM_SCRIM, 1.0 - y))
        * (1.0 - interpolate(&LEFT_SCRIM, x))
        * (1.0 - FLAT_VEIL)
}

/// Sampled points behind the title text: the hero pixel there (faded as the art fades) and the
/// darkening already over it.
fn text_area(pixels: &[[u8; 3]]) -> Vec<([f32; 3], f32)> {
    let mut samples = Vec::with_capacity((GRID_X * GRID_Y) as usize);
    for gy in 0..GRID_Y {
        for gx in 0..GRID_X {
            let sx = TEXT_X.0 + (gx as f32 + 0.5) / GRID_X as f32 * TEXT_X.1;
            let sy = TEXT_Y.0 + (gy as f32 + 0.5) / GRID_Y as f32 * TEXT_Y.1;
            let mut rgb = [0.0_f32; 3];
            if sy < HERO_HEIGHT {
                let t = sy / HERO_HEIGHT;
                let fade = if t <= 0.52 {
                    1.0
                } else {
                    (1.0 - (t - 0.52) / 0.48).max(0.0)
                };
                let px = ((sx * WIDTH as f32).floor() as u32).min(WIDTH - 1);
                let py = ((t * HEIGHT as f32).floor() as u32).min(HEIGHT - 1);
                let p = pixels[(py * WIDTH + px) as usize];
                rgb = [
                    f32::from(p[0]) * fade,
                    f32::from(p[1]) * fade,
                    f32::from(p[2]) * fade,
                ];
            }
            samples.push((rgb, base_alpha(sx, sy)));
        }
    }
    samples
}

/// Luminance of the brightest 5 percent of the text area once `extra` scrim is added.
fn bright_edge(samples: &[([f32; 3], f32)], extra: f32) -> f32 {
    let mut lums: Vec<f32> = samples
        .iter()
        .map(|(rgb, alpha)| {
            let a = 1.0 - (1.0 - alpha) * (1.0 - extra);
            luminance(rgb[0] * (1.0 - a), rgb[1] * (1.0 - a), rgb[2] * (1.0 - a))
        })
        .collect();
    lums.sort_by(f32::total_cmp);
    lums[lums.len() * 95 / 100]
}

/// Raises the extra scrim in steps until white text reaches the target contrast, or the cap.
fn pick_scrim(samples: &[([f32; 3], f32)]) -> f32 {
    let contrast = |extra: f32| 1.05 / (bright_edge(samples, extra) + 0.05);
    // Whole steps, so rounding error cannot carry the scrim past the cap.
    let steps = (MAX_SCRIM / SCRIM_STEP).round() as u32;
    let enough = (0..=steps).find(|n| contrast(*n as f32 * SCRIM_STEP) >= TARGET_CONTRAST);
    let extra = enough.unwrap_or(steps) as f32 * SCRIM_STEP;
    (extra * 100.0).round() / 100.0
}

/// The look of a hero picture of any size.
pub fn compute(hero: &DynamicImage) -> Look {
    // The accent wants the average colour; the scrim wants the real bright spots, because text is
    // read against actual pixels. Averaging would smooth them away, so that one is point-sampled
    // (as the prototype's browser downscale effectively did).
    let averaged = pixels_of(hero, FilterType::Triangle);
    let sampled = pixels_of(hero, FilterType::Nearest);
    Look {
        accent: pick_accent(&averaged),
        scrim: pick_scrim(&text_area(&sampled)),
    }
}

fn pixels_of(hero: &DynamicImage, filter: FilterType) -> Vec<[u8; 3]> {
    hero.resize_exact(WIDTH, HEIGHT, filter)
        .to_rgb8()
        .pixels()
        .map(|p| p.0)
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::{Rgb, RgbImage};

    fn flat(r: u8, g: u8, b: u8) -> DynamicImage {
        DynamicImage::ImageRgb8(RgbImage::from_pixel(192, 62, Rgb([r, g, b])))
    }

    fn parse(hex: &str) -> (f32, f32, f32) {
        let v = |i: usize| f32::from(u8::from_str_radix(&hex[i..i + 2], 16).unwrap());
        (v(1), v(3), v(5))
    }

    #[test]
    fn picks_a_saturated_mid_light_colour_of_the_dominant_hue() {
        let look = compute(&flat(200, 30, 40));
        let hex = look.accent.expect("a red hero has an accent");
        assert_eq!(hex.len(), 7);
        let (r, g, b) = parse(&hex);
        let (h, s, l) = rgb_to_hsl(r, g, b);
        assert!(r > g && r > b, "red stays red: {hex}");
        assert!(!(15.0..345.0).contains(&h), "hue stays near red: {h}");
        assert!(s >= MIN_SATURATION - 0.02, "saturation clamped up: {s}");
        assert!(
            (MIN_LIGHTNESS - 0.02..=MAX_LIGHTNESS + 0.02).contains(&l),
            "lightness {l}"
        );
    }

    #[test]
    fn a_grey_hero_has_no_accent() {
        assert_eq!(compute(&flat(120, 120, 120)).accent, None);
        assert_eq!(compute(&flat(0, 0, 0)).accent, None);
    }

    #[test]
    fn a_dark_hero_needs_no_extra_scrim() {
        assert_eq!(compute(&flat(8, 8, 12)).scrim, 0.0);
    }

    #[test]
    fn a_bright_hero_gets_extra_scrim_within_the_cap() {
        let scrim = compute(&flat(255, 255, 255)).scrim;
        assert!(scrim > 0.0, "white art needs help: {scrim}");
        assert!(scrim <= MAX_SCRIM + 1e-6, "capped at {MAX_SCRIM}: {scrim}");
    }

    #[test]
    fn a_brighter_hero_never_gets_less_scrim_than_a_dimmer_one() {
        let dim = compute(&flat(90, 90, 90)).scrim;
        let bright = compute(&flat(200, 200, 200)).scrim;
        assert!(bright >= dim, "{bright} should be at least {dim}");
    }

    #[test]
    fn scrim_comes_in_steps_of_two_hundredths() {
        let scrim = compute(&flat(230, 220, 200)).scrim;
        let steps = scrim / SCRIM_STEP;
        assert!((steps - steps.round()).abs() < 1e-3, "{scrim}");
    }

    /// Live check against the real heroes of the round 26 page. Run with
    /// `KYNTHOS_HERO_DIR=<pc/doc/mockups/img/games> cargo test look::tests::real_heroes -- --ignored --nocapture`.
    #[test]
    #[ignore = "needs the mock-up hero images on disk"]
    fn real_heroes() {
        let dir = std::env::var("KYNTHOS_HERO_DIR").expect("set KYNTHOS_HERO_DIR");
        let mut found = 0;
        for entry in std::fs::read_dir(dir).unwrap().flatten() {
            let name = entry.file_name().to_string_lossy().into_owned();
            if !name.contains("-hero.") {
                continue;
            }
            // Like the route: from the 480 pixel wide copy.
            let full = image::open(entry.path()).unwrap();
            let height = full.height() * 480 / full.width();
            let look = compute(&full.resize_exact(480, height, FilterType::Triangle));
            println!("{name}: accent {:?}, scrim {}", look.accent, look.scrim);
            found += 1;
            if name.starts_with("it-takes-two") {
                assert!((0.14..=0.30).contains(&look.scrim), "prototype said 0.20");
            }
            if name.starts_with("black-myth") {
                assert!((0.02..=0.14).contains(&look.scrim), "prototype said 0.06");
            }
        }
        assert!(found > 0);
    }

    #[test]
    fn the_enough_scrim_really_reaches_the_contrast_target_or_the_cap() {
        let hero = flat(200, 190, 170);
        let samples = text_area(&pixels_of(&hero, FilterType::Nearest));
        let scrim = pick_scrim(&samples);
        let contrast = 1.05 / (bright_edge(&samples, scrim) + 0.05);
        assert!(
            contrast >= TARGET_CONTRAST || scrim >= MAX_SCRIM - 1e-6,
            "{contrast}"
        );
    }
}
