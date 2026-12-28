import type { ArtCrop, ArtShape, Fit } from "../../../bindings";

/** Width over height of each slot; the same numbers as crop.rs, which does the real cropping. */
export const SLOT_ASPECT: Record<ArtShape, number | null> = {
  galaxy: 22 / 31,
  hero: 1920 / 620,
  landscape: 920 / 430,
  logo: null,
  portrait: 2 / 3,
  square: 1,
};

export const MAX_ZOOM = 4;

/** A rectangle in 0..1 of the source picture. */
export type Frame = { x: number; y: number; w: number; h: number };

const clamp = (v: number, lo: number, hi: number) => Math.min(hi, Math.max(lo, v));

/** The frame of shape `aspect` on a picture, at `zoom`, centred on (cx, cy) and kept inside it. */
export function frameFor(width: number, height: number, aspect: number, zoom: number, cx: number, cy: number): Frame {
  const sw = Math.max(1, width);
  const sh = Math.max(1, height);
  const baseW = sw / sh > aspect ? sh * aspect : sw;
  const baseH = sw / sh > aspect ? sh : sw / aspect;
  const z = clamp(zoom, 1, MAX_ZOOM);
  const w = baseW / z / sw;
  const h = baseH / z / sh;
  return {
    h,
    w,
    x: clamp(cx - w / 2, 0, 1 - w),
    y: clamp(cy - h / 2, 0, 1 - h),
  };
}

/** The zoom and centre that reproduce a saved crop. */
export function viewOf(crop: ArtCrop, width: number, height: number, aspect: number) {
  const base = frameFor(width, height, aspect, 1, 0.5, 0.5);
  const w = crop.w ?? 1;
  return {
    cx: (crop.x ?? 0) + w / 2,
    cy: (crop.y ?? 0) + (crop.h ?? 1) / 2,
    zoom: clamp(base.w / w, 1, MAX_ZOOM),
  };
}

export function fitLabel(fit: Fit): string {
  if (fit.tag === "exact") return "Exact fit";
  if (fit.tag === "major") return "Big crop";
  return fit.sides ? "Trims the sides" : "Trims top and bottom";
}

export type SizeFilter = "all" | "tall" | "square" | "wide";

export function sizeKind(width: number, height: number): Exclude<SizeFilter, "all"> {
  const r = width / Math.max(1, height);
  if (r < 0.9) return "tall";
  return r <= 1.1 ? "square" : "wide";
}

export type FocusPoint = { x: number; y: number };
export type LogoStyle = "original" | "shadow" | "glow";

export const DEFAULT_FOCUS: FocusPoint = { x: 0.5, y: 0.5 };

export const FOCUS_PRESETS: { label: string; x: number; y: number }[] = [
  { label: "Top", x: 0.5, y: 0.2 },
  { label: "Center", x: 0.5, y: 0.5 },
  { label: "Left", x: 0.3, y: 0.32 },
];

export const LOGO_STYLES: { id: LogoStyle; value: "shadow" | "glow" | null; label: string }[] = [
  { id: "original", label: "Original", value: null },
  { id: "shadow", label: "Deep shadow", value: "shadow" },
  { id: "glow", label: "Ice glow", value: "glow" },
];

export function clampFocus(x: number, y: number): FocusPoint {
  return {
    x: Number.isFinite(x) ? clamp(x, 0, 1) : 0.5,
    y: Number.isFinite(y) ? clamp(y, 0, 1) : 0.5,
  };
}

export function focusFromLink(focus: [number, number] | null | undefined): FocusPoint {
  if (!focus || focus.length < 2) return DEFAULT_FOCUS;
  return clampFocus(focus[0], focus[1]);
}

export function focusObjectPosition(focus: [number, number] | FocusPoint | null | undefined): string {
  if (!focus) return "50% 50%";
  const pt = Array.isArray(focus) ? clampFocus(focus[0], focus[1]) : clampFocus(focus.x, focus.y);
  return `${Math.round(pt.x * 100)}% ${Math.round(pt.y * 100)}%`;
}

export function normalizeLogoStyle(style: string | null | undefined): LogoStyle {
  if (style === "shadow") return "shadow";
  if (style === "glow") return "glow";
  return "original";
}

export function logoFilterCss(style: string | null | undefined): string {
  const norm = normalizeLogoStyle(style);
  if (norm === "shadow") return "drop-shadow(0 4px 12px rgba(0, 0, 0, 0.95))";
  if (norm === "glow") return "drop-shadow(0 0 12px rgba(125, 211, 252, 0.65))";
  return "drop-shadow(0 2px 8px rgba(0, 0, 0, 0.85))";
}
