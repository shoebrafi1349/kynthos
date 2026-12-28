//! Crops for art slots: which part of a picture a slot shows, how well a picture
//! fits a slot, and the cropped image itself (round-10 mock-up, screens 2a/2b).
//!
//! A crop is stored in `links.json` as a rectangle in 0..1 of the source
//! picture plus a fill mode, so it survives the picture being served at any size.

use crate::covers::ArtShape;
use crate::error::ApolloError;
use image::{DynamicImage, ImageFormat, imageops, imageops::FilterType};
use serde::{Deserialize, Serialize};
use specta::Type;
use std::io::Cursor;

/// A picture that trims less than this share of itself counts as an exact fit.
const EXACT_TRIM: f64 = 0.03;
/// Above this share trimmed, the crop is a major one.
const MAJOR_TRIM: f64 = 0.35;
/// Largest zoom the crop frame allows (the frame shrinks to 1/zoom).
pub const MAX_ZOOM: f64 = 4.0;
/// Slack when checking that a stored rectangle lies inside the picture.
const EDGE_SLACK: f64 = 1e-6;
/// How far a stored rectangle's shape may be from the slot's, as a ratio.
const ASPECT_SLACK: f64 = 0.03;

/// How a picture fills a slot that is not its shape.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize, Type)]
#[serde(rename_all = "lowercase")]
pub enum FitMode {
    /// The frame's part of the picture fills the slot.
    #[default]
    Fill,
    /// The whole picture sits inside the slot over a blurred copy of itself.
    Blur,
    /// The whole picture is stretched to the slot's shape.
    Stretch,
}

/// A chosen picture's crop for one slot. `x`, `y`, `w`, `h` are fractions of
/// the source picture; they only matter for `Fill`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Type)]
pub struct ArtCrop {
    /// The source picture this crop was made from.
    pub url: String,
    #[serde(default)]
    pub x: f64,
    #[serde(default)]
    pub y: f64,
    #[serde(default = "one")]
    pub w: f64,
    #[serde(default = "one")]
    pub h: f64,
    #[serde(default)]
    pub mode: FitMode,
}

fn one() -> f64 {
    1.0
}

/// How much of a picture a slot would cut off.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Type)]
#[serde(rename_all = "lowercase")]
pub enum FitTag {
    Exact,
    Trims,
    Major,
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize, Type)]
pub struct Fit {
    pub tag: FitTag,
    /// Share of the picture a fill crop removes, 0..1.
    pub trim: f64,
    /// True when the sides are trimmed, false when the top and bottom are.
    pub sides: bool,
}

/// Width over height a slot is shown at; `None` for logos, which take any shape.
pub fn slot_aspect(shape: ArtShape) -> Option<f64> {
    match shape {
        ArtShape::Portrait => Some(2.0 / 3.0),
        ArtShape::Galaxy => Some(22.0 / 31.0),
        ArtShape::Square => Some(1.0),
        ArtShape::Landscape => Some(920.0 / 430.0),
        ArtShape::Hero => Some(1920.0 / 620.0),
        ArtShape::Logo => None,
    }
}

/// Pixels a slot's cropped picture is rendered at, at most.
fn slot_size(shape: ArtShape) -> Option<(u32, u32)> {
    match shape {
        ArtShape::Portrait => Some((600, 900)),
        ArtShape::Galaxy => Some((660, 930)),
        ArtShape::Square => Some((1024, 1024)),
        ArtShape::Landscape => Some((920, 430)),
        ArtShape::Hero => Some((1920, 620)),
        ArtShape::Logo => None,
    }
}

/// How well a `width` x `height` picture fits `shape`.
pub fn classify(width: u32, height: u32, shape: ArtShape) -> Fit {
    let Some(slot) = slot_aspect(shape) else {
        return Fit {
            tag: FitTag::Exact,
            trim: 0.0,
            sides: true,
        };
    };
    if width == 0 || height == 0 {
        return Fit {
            tag: FitTag::Major,
            trim: 1.0,
            sides: true,
        };
    }
    let ratio = f64::from(width) / f64::from(height) / slot;
    let sides = ratio >= 1.0;
    let trim = 1.0 - ratio.min(1.0 / ratio);
    let tag = if trim < EXACT_TRIM {
        FitTag::Exact
    } else if trim <= MAJOR_TRIM {
        FitTag::Trims
    } else {
        FitTag::Major
    };
    Fit { tag, trim, sides }
}

/// A rectangle in 0..1 of a picture.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Rect {
    pub x: f64,
    pub y: f64,
    pub w: f64,
    pub h: f64,
}

/// The frame of shape `aspect` on a `width` x `height` picture at `zoom`
/// (1 = the largest frame that fits), centred on (`cx`, `cy`) in 0..1 and
/// pushed back inside the picture where the centre is too near an edge.
pub fn frame(width: u32, height: u32, aspect: f64, zoom: f64, cx: f64, cy: f64) -> Rect {
    let (sw, sh) = (f64::from(width.max(1)), f64::from(height.max(1)));
    let (base_w, base_h) = if sw / sh > aspect {
        (sh * aspect, sh)
    } else {
        (sw, sw / aspect)
    };
    let zoom = zoom.clamp(1.0, MAX_ZOOM);
    let w = base_w / zoom / sw;
    let h = base_h / zoom / sh;
    Rect {
        x: (cx - w / 2.0).clamp(0.0, 1.0 - w),
        y: (cy - h / 2.0).clamp(0.0, 1.0 - h),
        w,
        h,
    }
}

/// Normalises an optional focus point to `(cx, cy)` in `0..=1`, defaulting to `(0.5, 0.5)`.
pub fn focus_center(focus: Option<[f32; 2]>) -> (f64, f64) {
    match focus {
        Some([x, y]) if x.is_finite() && y.is_finite() => {
            (f64::from(x).clamp(0.0, 1.0), f64::from(y).clamp(0.0, 1.0))
        }
        _ => (0.5, 0.5),
    }
}

/// Automatic crop frame for `shape` on a `width` x `height` picture, centred on `focus`
/// (`None` means centre `(0.5, 0.5)`). Returns `None` for logos, which are never cropped.
pub fn auto_frame(
    width: u32,
    height: u32,
    shape: ArtShape,
    focus: Option<[f32; 2]>,
) -> Option<Rect> {
    let aspect = slot_aspect(shape)?;
    let (cx, cy) = focus_center(focus);
    Some(frame(width, height, aspect, 1.0, cx, cy))
}

/// Automatic fill crop for `url` and `shape` on a `width` x `height` picture, centred on `focus`.
/// Returns `None` for logos or when the picture already fits the slot without trimming.
pub fn auto_crop(
    url: &str,
    width: u32,
    height: u32,
    shape: ArtShape,
    focus: Option<[f32; 2]>,
) -> Option<ArtCrop> {
    let f = auto_frame(width, height, shape, focus)?;
    if f.w >= 1.0 - EDGE_SLACK && f.h >= 1.0 - EDGE_SLACK {
        return None;
    }
    Some(ArtCrop {
        url: url.to_string(),
        x: f.x,
        y: f.y,
        w: f.w,
        h: f.h,
        mode: FitMode::Fill,
    })
}

/// Rejects a crop that cannot have come from the crop step: outside the
/// picture, empty, or not the slot's shape.
pub fn validate(crop: &ArtCrop, width: u32, height: u32, shape: ArtShape) -> Result<(), String> {
    let Some(aspect) = slot_aspect(shape) else {
        return Err("Logos are not cropped".into());
    };
    if crop.mode != FitMode::Fill {
        return Ok(());
    }
    let finite = [crop.x, crop.y, crop.w, crop.h]
        .iter()
        .all(|v| v.is_finite());
    if !finite || crop.w <= 0.0 || crop.h <= 0.0 || crop.x < 0.0 || crop.y < 0.0 {
        return Err("The crop is empty".into());
    }
    if crop.x + crop.w > 1.0 + EDGE_SLACK || crop.y + crop.h > 1.0 + EDGE_SLACK {
        return Err("The crop reaches outside the picture".into());
    }
    let shape_now = crop.w * f64::from(width) / (crop.h * f64::from(height));
    if (shape_now / aspect - 1.0).abs() > ASPECT_SLACK {
        return Err("The crop is not the slot's shape".into());
    }
    Ok(())
}

/// A stable name for a crop's image, so a changed crop is a new file.
pub fn crop_id(crop: &ArtCrop) -> String {
    let mut h: u64 = 0xcbf2_9ce4_8422_2325;
    let rect = |v: f64| (v * 10_000.0).round() as i64;
    let text = format!(
        "{}|{}|{}|{}|{}|{:?}",
        crop.url,
        rect(crop.x),
        rect(crop.y),
        rect(crop.w),
        rect(crop.h),
        crop.mode
    );
    for b in text.bytes() {
        h ^= u64::from(b);
        h = h.wrapping_mul(0x0100_0000_01b3);
    }
    format!("{h:016x}")
}

/// Size to render at: the slot's size, shrunk (never grown) so no more than
/// `source_w` x `source_h` source pixels are stretched over it.
fn out_size(target: (u32, u32), source_w: u32, source_h: u32) -> (u32, u32) {
    let scale = (f64::from(source_w) / f64::from(target.0))
        .min(f64::from(source_h) / f64::from(target.1))
        .min(1.0);
    let scaled = |v: u32| ((f64::from(v) * scale).round() as u32).max(1);
    (scaled(target.0), scaled(target.1))
}

/// The crop's picture as a PNG, `source` being the downloaded original.
pub fn render(source: &[u8], crop: &ArtCrop, shape: ArtShape) -> Result<Vec<u8>, ApolloError> {
    let target =
        slot_size(shape).ok_or_else(|| ApolloError::Other("Logos are not cropped".into()))?;
    let img = crate::safe_fetch::decode_limited(source).map_err(ApolloError::Image)?;
    validate(crop, img.width(), img.height(), shape).map_err(ApolloError::Other)?;
    let out = match crop.mode {
        FitMode::Fill => fill(&img, crop, target),
        FitMode::Blur => blur_sides(&img, target),
        FitMode::Stretch => {
            let (w, h) = out_size(target, img.width(), img.height());
            img.resize_exact(w, h, FilterType::Lanczos3)
        }
    };
    let mut bytes = Cursor::new(Vec::new());
    out.write_to(&mut bytes, ImageFormat::Png)
        .map_err(|e| ApolloError::Image(e.to_string()))?;
    Ok(bytes.into_inner())
}

fn fill(img: &DynamicImage, crop: &ArtCrop, target: (u32, u32)) -> DynamicImage {
    let (sw, sh) = (f64::from(img.width()), f64::from(img.height()));
    let x = ((crop.x * sw).round() as u32).min(img.width() - 1);
    let y = ((crop.y * sh).round() as u32).min(img.height() - 1);
    let w = ((crop.w * sw).round() as u32).clamp(1, img.width() - x);
    let h = ((crop.h * sh).round() as u32).clamp(1, img.height() - y);
    let (ow, oh) = out_size(target, w, h);
    img.crop_imm(x, y, w, h)
        .resize_exact(ow, oh, FilterType::Lanczos3)
}

fn blur_sides(img: &DynamicImage, target: (u32, u32)) -> DynamicImage {
    let (w, h) = out_size(target, img.width(), img.height());
    let sigma = w as f32 / 30.0;
    let back = img.resize_to_fill(w, h, FilterType::Triangle).to_rgba8();
    let mut canvas = imageops::blur(&back, sigma);
    let front = img.resize(w, h, FilterType::Lanczos3).to_rgba8();
    let left = i64::from((w - front.width()) / 2);
    let top = i64::from((h - front.height()) / 2);
    imageops::overlay(&mut canvas, &front, left, top);
    DynamicImage::ImageRgba8(canvas)
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::{Rgb, RgbImage};

    const GALAXY: f64 = 22.0 / 31.0;

    fn close(a: f64, b: f64) -> bool {
        (a - b).abs() < 1e-9
    }

    fn crop(x: f64, y: f64, w: f64, h: f64, mode: FitMode) -> ArtCrop {
        ArtCrop {
            url: "https://cdn2.steamgriddb.com/grid/a.png".into(),
            x,
            y,
            w,
            h,
            mode,
        }
    }

    fn png(img: RgbImage) -> Vec<u8> {
        let mut out = Cursor::new(Vec::new());
        DynamicImage::ImageRgb8(img)
            .write_to(&mut out, ImageFormat::Png)
            .unwrap();
        out.into_inner()
    }

    #[test]
    fn frame_on_a_square_picture_is_the_slot_shape() {
        let f = frame(1024, 1024, GALAXY, 1.0, 0.5, 0.5);
        assert!(close(f.h, 1.0));
        assert!(close(f.w, GALAXY));
        assert!(close(f.x, (1.0 - GALAXY) / 2.0));
        assert!(close(f.y, 0.0));
    }

    #[test]
    fn frame_on_a_wide_picture_keeps_full_height() {
        let f = frame(1920, 1080, 2.0 / 3.0, 1.0, 0.5, 0.5);
        assert!(close(f.h, 1.0));
        assert!(close(f.w * 1920.0 / 1080.0, 2.0 / 3.0));
    }

    #[test]
    fn frame_on_a_tall_picture_keeps_full_width() {
        let f = frame(600, 900, 1.0, 1.0, 0.5, 0.5);
        assert!(close(f.w, 1.0));
        assert!(close(f.h, 600.0 / 900.0));
    }

    #[test]
    fn zoom_shrinks_the_frame_and_keeps_its_shape() {
        let f = frame(1024, 1024, GALAXY, 2.0, 0.5, 0.5);
        assert!(close(f.h, 0.5));
        assert!(close(f.w, GALAXY / 2.0));
        assert!(close(f.w * 1024.0 / (f.h * 1024.0), GALAXY));
        let capped = frame(1024, 1024, GALAXY, 99.0, 0.5, 0.5);
        assert!(close(capped.h, 1.0 / MAX_ZOOM));
        let floor = frame(1024, 1024, GALAXY, 0.1, 0.5, 0.5);
        assert!(close(floor.h, 1.0));
    }

    #[test]
    fn frame_is_pushed_back_inside_the_picture() {
        let f = frame(1024, 1024, GALAXY, 2.0, 0.0, 1.0);
        assert!(close(f.x, 0.0));
        assert!(close(f.y + f.h, 1.0));
        let g = frame(1024, 1024, GALAXY, 2.0, 1.0, 0.0);
        assert!(close(g.x + g.w, 1.0));
        assert!(close(g.y, 0.0));
    }

    #[test]
    fn exact_fit_is_the_slots_own_shape() {
        for (w, h, shape) in [
            (600, 900, ArtShape::Portrait),
            (660, 930, ArtShape::Galaxy),
            (342, 482, ArtShape::Galaxy),
            (1024, 1024, ArtShape::Square),
            (920, 430, ArtShape::Landscape),
            (1920, 620, ArtShape::Hero),
        ] {
            assert_eq!(classify(w, h, shape).tag, FitTag::Exact, "{w}x{h}");
        }
    }

    #[test]
    fn near_shapes_trim_and_far_shapes_are_major() {
        // The mock-up's Galaxy tab: 2:3 and square trim, wide ones are major.
        let tall = classify(600, 900, ArtShape::Galaxy);
        assert_eq!(tall.tag, FitTag::Trims);
        assert!(!tall.sides);
        assert!((tall.trim - 0.0603).abs() < 0.001);
        let square = classify(1024, 1024, ArtShape::Galaxy);
        assert_eq!(square.tag, FitTag::Trims);
        assert!(square.sides);
        assert_eq!(classify(920, 430, ArtShape::Galaxy).tag, FitTag::Major);
        assert_eq!(classify(1920, 620, ArtShape::Galaxy).tag, FitTag::Major);
        assert_eq!(classify(600, 900, ArtShape::Hero).tag, FitTag::Major);
    }

    #[test]
    fn logos_take_any_shape_and_empty_pictures_are_major() {
        assert_eq!(classify(500, 100, ArtShape::Logo).tag, FitTag::Exact);
        assert_eq!(classify(0, 100, ArtShape::Portrait).tag, FitTag::Major);
    }

    #[test]
    fn a_frame_from_the_maths_validates() {
        let f = frame(1024, 1024, GALAXY, 1.5, 0.3, 0.6);
        let c = crop(f.x, f.y, f.w, f.h, FitMode::Fill);
        assert!(validate(&c, 1024, 1024, ArtShape::Galaxy).is_ok());
    }

    #[test]
    fn bad_crops_are_rejected() {
        let ok = |c: &ArtCrop| validate(c, 1024, 1024, ArtShape::Galaxy);
        assert!(ok(&crop(0.0, 0.0, 0.0, 1.0, FitMode::Fill)).is_err());
        assert!(ok(&crop(f64::NAN, 0.0, GALAXY, 1.0, FitMode::Fill)).is_err());
        assert!(ok(&crop(0.5, 0.0, GALAXY, 1.0, FitMode::Fill)).is_err());
        assert!(ok(&crop(0.0, 0.0, 1.0, 1.0, FitMode::Fill)).is_err());
        assert!(
            validate(
                &crop(0.0, 0.0, 1.0, 1.0, FitMode::Fill),
                1,
                1,
                ArtShape::Logo
            )
            .is_err()
        );
        // Whole-picture modes carry no frame.
        assert!(ok(&crop(0.0, 0.0, 1.0, 1.0, FitMode::Blur)).is_ok());
    }

    #[test]
    fn crop_ids_change_with_the_crop_only() {
        let a = crop(0.1, 0.0, 0.5, 1.0, FitMode::Fill);
        assert_eq!(crop_id(&a), crop_id(&a.clone()));
        assert_ne!(
            crop_id(&a),
            crop_id(&crop(0.2, 0.0, 0.5, 1.0, FitMode::Fill))
        );
        assert_ne!(
            crop_id(&a),
            crop_id(&crop(0.1, 0.0, 0.5, 1.0, FitMode::Blur))
        );
        assert_eq!(crop_id(&a).len(), 16);
    }

    #[test]
    fn render_picks_the_framed_part() {
        // Left half red, right half blue; a frame over the right half is all blue.
        let mut img = RgbImage::new(200, 100);
        for (x, _, px) in img.enumerate_pixels_mut() {
            *px = if x < 100 {
                Rgb([255, 0, 0])
            } else {
                Rgb([0, 0, 255])
            };
        }
        let f = frame(200, 100, 1.0, 1.0, 1.0, 0.5);
        let c = crop(f.x, f.y, f.w, f.h, FitMode::Fill);
        let out = image::load_from_memory(&render(&png(img), &c, ArtShape::Square).unwrap())
            .unwrap()
            .to_rgb8();
        assert_eq!(out.dimensions(), (100, 100));
        assert_eq!(out.get_pixel(50, 50), &Rgb([0, 0, 255]));
        assert_eq!(out.get_pixel(1, 1), &Rgb([0, 0, 255]));
    }

    #[test]
    fn render_is_the_slot_shape_and_never_upscales_far() {
        let big = png(RgbImage::new(2000, 2000));
        let c = crop(0.0, 0.0, GALAXY, 1.0, FitMode::Fill);
        let out = image::load_from_memory(&render(&big, &c, ArtShape::Galaxy).unwrap()).unwrap();
        assert_eq!((out.width(), out.height()), (660, 930));
        let small = png(RgbImage::new(100, 100));
        let out = image::load_from_memory(&render(&small, &c, ArtShape::Galaxy).unwrap()).unwrap();
        assert_eq!(out.height(), 100);
        assert!((f64::from(out.width()) / f64::from(out.height()) - GALAXY).abs() < 0.01);
    }

    #[test]
    fn blur_and_stretch_modes_fill_the_whole_slot() {
        let src = png(RgbImage::new(400, 200));
        for mode in [FitMode::Blur, FitMode::Stretch] {
            let c = crop(0.0, 0.0, 1.0, 1.0, mode);
            let out =
                image::load_from_memory(&render(&src, &c, ArtShape::Portrait).unwrap()).unwrap();
            let shape = f64::from(out.width()) / f64::from(out.height());
            assert!((shape - 2.0 / 3.0).abs() < 0.01, "{mode:?} {shape}");
        }
    }

    #[test]
    fn render_refuses_logos_bad_crops_and_bad_images() {
        let src = png(RgbImage::new(10, 10));
        let c = crop(0.0, 0.0, 1.0, 1.0, FitMode::Fill);
        assert!(render(&src, &c, ArtShape::Logo).is_err());
        assert!(render(&src, &c, ArtShape::Galaxy).is_err());
        assert!(render(b"nope", &c, ArtShape::Square).is_err());
    }

    #[test]
    fn auto_crop_centres_on_focus_point_and_clamps_inside_image() {
        let url = "https://cdn2.steamgriddb.com/hero/a.png";
        // Wide hero (1920x1080) fitted to Hero (1920x620): trims vertically around focus y.
        let centered = auto_crop(url, 1920, 1080, ArtShape::Hero, None).unwrap();
        assert!(close(centered.y + centered.h / 2.0, 0.5));

        let focused = auto_crop(url, 1920, 1080, ArtShape::Hero, Some([0.5, 0.35])).unwrap();
        assert!((focused.y + focused.h / 2.0 - 0.35).abs() < 1e-5);

        let top_edge = auto_crop(url, 1920, 1080, ArtShape::Hero, Some([0.5, 0.05])).unwrap();
        assert!(close(top_edge.y, 0.0));

        // Wide picture fitted to Square: trims horizontally around focus x.
        let left = auto_crop(url, 200, 100, ArtShape::Square, Some([0.2, 0.5])).unwrap();
        assert!(close(left.x, 0.0));
        assert!(close(left.w, 0.5));

        let right = auto_crop(url, 200, 100, ArtShape::Square, Some([0.8, 0.5])).unwrap();
        assert!((right.x + right.w - 1.0).abs() < 1e-5);
        assert!((right.x + right.w / 2.0 - 0.75).abs() < 1e-5);

        // Exact fit and Logo return None.
        assert!(auto_crop(url, 600, 900, ArtShape::Portrait, Some([0.2, 0.2])).is_none());
        assert!(auto_crop(url, 500, 200, ArtShape::Logo, Some([0.2, 0.2])).is_none());
    }

    #[test]
    fn auto_crop_render_picks_focused_region() {
        let mut img = RgbImage::new(200, 100);
        for (x, _, px) in img.enumerate_pixels_mut() {
            *px = if x < 100 {
                Rgb([255, 0, 0])
            } else {
                Rgb([0, 0, 255])
            };
        }
        let c = auto_crop(
            "https://cdn2.steamgriddb.com/grid/a.png",
            200,
            100,
            ArtShape::Square,
            Some([0.1, 0.5]),
        )
        .unwrap();
        let out = image::load_from_memory(&render(&png(img), &c, ArtShape::Square).unwrap())
            .unwrap()
            .to_rgb8();
        assert_eq!(out.get_pixel(50, 50), &Rgb([255, 0, 0]));
    }
}
