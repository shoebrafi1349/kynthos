/**
 * The eight colour pairs of Kynthos, the same as in the phone app (KynthosPalettes.java): two opposite colours,
 * "day" for what you press and "night" for what is chosen, each pale, mid, strong and dark, on a ground of their own.
 * Plain JSON in quotes, because tools/gen-themes.py reads it to write the style sheet.
 */
export const kynthosThemes = /* pairs */ [
  { "day": ["#FFF4D6", "#FFC46B", "#F0803C", "#5A2418"], "ground": ["#04050D", "#141A3C"], "key": "ice", "name": "Gold and ice", "night": ["#F1F9FF", "#A9DCFF", "#5F8CF0", "#182860"] },
  { "day": ["#FFFBE0", "#FFE06A", "#F2AE1E", "#5A3A06"], "ground": ["#08040F", "#23124A"], "key": "violet", "name": "Sunflower and violet", "night": ["#F5EFFF", "#CDB5FF", "#8A5CF0", "#321765"] },
  { "day": ["#EFFFF7", "#A4F0CB", "#2FB98A", "#0B4A3A"], "ground": ["#0C0306", "#380D20"], "key": "mint", "name": "Mint and berry", "night": ["#FFF0F3", "#FFAFC0", "#D8436B", "#541029"] },
  { "day": ["#EFFAFF", "#A5DCFF", "#3F94EA", "#123A68"], "ground": ["#0C0503", "#37170D"], "key": "ember", "name": "Sky and ember", "night": ["#FFF3E6", "#FFC48C", "#E5702C", "#56200F"] },
  { "day": ["#FFF0F5", "#FFB3CB", "#EE5F93", "#5C1533"], "ground": ["#030B07", "#0B2B20"], "key": "rose", "name": "Rose and fern", "night": ["#EFFFF2", "#A9E8B5", "#34A566", "#0D4330"] },
  { "day": ["#F9FFE2", "#D6EF7C", "#94BF2C", "#33450C"], "ground": ["#0B030A", "#320F30"], "key": "gold", "name": "Lime and plum", "night": ["#FFF0FB", "#F0B2DE", "#C04A9F", "#4A1245"] },
  { "day": ["#FFF0EF", "#FF9F9F", "#E2384F", "#560F1E"], "ground": ["#020A0F", "#0A2838"], "key": "crimson", "name": "Crimson and frost", "night": ["#ECFDFF", "#9FE9F7", "#27A5C9", "#0B3D55"] },
  { "day": ["#FFF0EA", "#FFAB92", "#F2604A", "#5C1A16"], "ground": ["#020A0C", "#0A2A30"], "key": "mono", "name": "Coral and lagoon", "night": ["#E8FFFB", "#93E8DC", "#1FA79C", "#0A3F45"] },
] as const;

export type KynthosThemeKey = (typeof kynthosThemes)[number]["key"];

export type ColourPair = { day: readonly string[]; ground: readonly string[]; night: readonly string[] };

/** What a new installation starts with (also in tools/gen-themes.py). */
export const DEFAULT_THEME: KynthosThemeKey = "ice";

/** Two colours of your own. */
export const CUSTOM_THEME = "custom";

export const isThemeKey = (key: string): key is KynthosThemeKey => kynthosThemes.some((t) => t.key === key);

const rgb = (hex: string) => [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16));

/** a moved toward b by t (0 to 1). */
export function blend(a: string, b: string, t: number): string {
  const [x, y] = [rgb(a), rgb(b)];
  return `#${x.map((v, i) => Math.floor(v + (y[i] - v) * t + 0.5).toString(16).padStart(2, "0")).join("")}`.toUpperCase();
}

/** A pair made from any two colours. */
export function ownPair(day: string, night: string): ColourPair {
  return {
    day: [blend(day, "#FFFFFF", 0.82), blend(day, "#FFFFFF", 0.3), day, blend(day, "#000000", 0.65)],
    ground: [blend(night, "#000000", 0.95), blend(night, "#000000", 0.8)],
    night: [blend(night, "#FFFFFF", 0.88), blend(night, "#FFFFFF", 0.45), night, blend(night, "#000000", 0.6)],
  };
}

/** The variables a pair sets: the same sums as variables() in tools/gen-themes.py. */
export function pairVars(p: ColourPair): Record<string, string> {
  const card = blend(p.ground[0], p.ground[1], 0.55);
  const vars: Record<string, string> = {
    "--d-border": blend(card, "#FFFFFF", 0.1),
    "--d-page": blend(p.ground[0], p.ground[1], 0.25),
    "--d-popup": blend(p.ground[1], "#FFFFFF", 0.045),
    "--d-side": blend(p.ground[0], "#000000", 0.35),
    "--d-surface": card,
    "--d-surface-2": blend(card, "#FFFFFF", 0.08),
    "--d-surface-3": blend(card, "#FFFFFF", 0.15),
    "--day-ink": blend(p.day[3], "#000000", 0.45),
  };
  p.day.forEach((c, i) => (vars[`--day-${i + 1}`] = c));
  p.night.forEach((c, i) => (vars[`--night-${i + 1}`] = c));
  return vars;
}
