import { DEFAULT_LIGHT_COLOR, normalizeHexColor } from "../../api/lights/logic";

/**
 * Returns the colour-wheel opposite (hue + 180 degrees, same HSL saturation and lightness)
 * of `hex`. Falls back to DEFAULT_LIGHT_COLOR (#3B82F6) when `hex` is invalid or near
 * grey, white, or black (HSL saturation < 0.15, or lightness < 0.1 or > 0.9).
 */
export function oppositeColour(hex: string): string {
  const normalized = normalizeHexColor(hex);
  if (!normalized) return DEFAULT_LIGHT_COLOR;

  const r = parseInt(normalized.slice(1, 3), 16) / 255;
  const g = parseInt(normalized.slice(3, 5), 16) / 255;
  const b = parseInt(normalized.slice(5, 7), 16) / 255;

  const max = Math.max(r, g, b);
  const min = Math.min(r, g, b);
  const d = max - min;
  const l = (max + min) / 2;

  if (d === 0) return DEFAULT_LIGHT_COLOR;

  const s = d / (1 - Math.abs(2 * l - 1));
  if (s < 0.15 || l < 0.1 || l > 0.9) {
    return DEFAULT_LIGHT_COLOR;
  }

  let h = 0;
  if (max === r) {
    h = ((g - b) / d + (g < b ? 6 : 0)) * 60;
  } else if (max === g) {
    h = ((b - r) / d + 2) * 60;
  } else {
    h = ((r - g) / d + 4) * 60;
  }

  const oppH = (h + 180) % 360;
  const c = (1 - Math.abs(2 * l - 1)) * s;
  const x = c * (1 - Math.abs(((oppH / 60) % 2) - 1));
  const m = l - c / 2;

  let r1 = 0;
  let g1 = 0;
  let b1 = 0;
  if (oppH < 60) {
    r1 = c;
    g1 = x;
  } else if (oppH < 120) {
    r1 = x;
    g1 = c;
  } else if (oppH < 180) {
    g1 = c;
    b1 = x;
  } else if (oppH < 240) {
    g1 = x;
    b1 = c;
  } else if (oppH < 300) {
    r1 = x;
    b1 = c;
  } else {
    r1 = c;
    b1 = x;
  }

  const toHex = (v: number) =>
    Math.max(0, Math.min(255, Math.round((v + m) * 255)))
      .toString(16)
      .padStart(2, "0")
      .toUpperCase();

  return `#${toHex(r1)}${toHex(g1)}${toHex(b1)}`;
}
