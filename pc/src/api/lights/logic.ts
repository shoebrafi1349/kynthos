// Pure helpers for PC Lights: no Solid, no Tauri, no runtime imports.
import type {
  ActiveSignal,
  Daylight,
  EffectInfo,
  Look,
  Part,
  PartLook,
  Profile,
  Schedule,
} from "./types";

export const DEFAULT_LIGHT_COLOR = "#3B82F6";

export const SWATCH_PRESETS = [
  "#3B82F6",
  "#38BDF8",
  "#818CF8",
  "#B026FF",
  "#EC4899",
  "#FB7185",
  "#EF4444",
  "#FF6B35",
  "#F2B84B",
  "#EAB308",
  "#4CD6A0",
  "#22C55E",
  "#FFFFFF",
];

const SHORT_DAYS = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];
const DAY_LETTERS = ["M", "T", "W", "T", "F", "S", "S"];

export function dayLetters(): readonly string[] {
  return DAY_LETTERS;
}

export function clampPercent(value: number): number {
  if (!Number.isFinite(value)) return 0;
  return Math.max(0, Math.min(100, Math.round(value)));
}

export function normalizeHexColor(value: string): string | null {
  const trimmed = value.trim();
  const bare = trimmed.startsWith("#") ? trimmed.slice(1) : trimmed;
  if (!/^[0-9a-fA-F]{6}$/.test(bare)) return null;
  return `#${bare.toUpperCase()}`;
}

export function isValidHexColor(value: string): boolean {
  return normalizeHexColor(value) !== null;
}

/** Allowed colour slot bounds for an effect. */
export function effectSlots(effect: EffectInfo | undefined): {
  max: number;
  min: number;
} {
  if (!effect) return { max: 1, min: 1 };
  const min = Math.max(0, effect.slots_min);
  const max = Math.max(min, effect.slots_max);
  return { max, min };
}

/** Clamps and pads a colour array to fit an effect's slot limits. */
export function normalizeColorsForEffect(
  colors: readonly string[],
  effect: EffectInfo | undefined,
  fallbackColor = DEFAULT_LIGHT_COLOR,
): string[] {
  const { max, min } = effectSlots(effect);
  if (max === 0) return [];
  const safeFallback = normalizeHexColor(fallbackColor) ?? DEFAULT_LIGHT_COLOR;
  const cleaned = colors
    .map((c) => normalizeHexColor(c))
    .filter((c): c is string => c !== null);

  const out = cleaned.slice(0, max);
  while (out.length < min) {
    out.push(out[out.length - 1] ?? safeFallback);
  }
  return out;
}

/** Resolves a part's look settings, falling back to the first listed part per contract. */
export function resolvePartLook(
  look: Look | null | undefined,
  partId: string,
): PartLook {
  if (!look) return { colors: [], on: false };
  const direct = look.parts[partId];
  if (direct) return direct;
  const first = Object.values(look.parts)[0];
  if (first) return first;
  return { colors: [], on: false };
}

/** Normalises a Look when switching effects so wave style and colour slots match. */
export function normalizeLookForEffect(
  look: Look,
  effect: EffectInfo,
  parts: readonly Part[],
): Look {
  const waveStyle =
    effect.styles.length > 0
      ? look.wave_style && effect.styles.includes(look.wave_style)
        ? look.wave_style
        : effect.styles[0]
      : null;

  const nextParts: Record<string, PartLook> = {};
  const entries = Object.entries(look.parts);

  if (entries.length > 0) {
    for (const [id, partLook] of entries) {
      nextParts[id] = {
        colors: normalizeColorsForEffect(partLook.colors, effect),
        on: partLook.on,
      };
    }
  } else {
    for (const part of parts) {
      nextParts[part.id] = {
        colors: normalizeColorsForEffect([], effect),
        on: true,
      };
    }
  }

  return {
    brightness: clampPercent(look.brightness),
    effect: effect.id,
    parts: nextParts,
    speed: clampPercent(look.speed),
    wave_style: waveStyle,
  };
}

/** Builds a fallback editable Look when none is currently active. */
export function defaultLook(
  effects: readonly EffectInfo[],
  parts: readonly Part[],
): Look {
  const fx = effects[0] ?? {
    has_speed: false,
    id: "still",
    name: "Still",
    slots_max: 1,
    slots_min: 1,
    styles: [],
  };
  const partMap: Record<string, PartLook> = {};
  for (const part of parts) {
    partMap[part.id] = {
      colors: normalizeColorsForEffect([DEFAULT_LIGHT_COLOR], fx),
      on: true,
    };
  }
  return {
    brightness: 80,
    effect: fx.id,
    parts: partMap,
    speed: 50,
    wave_style: fx.styles[0] ?? null,
  };
}

/** Parses "HH:MM" into minutes since midnight (0..1439). */
export function parseHHMM(value: string | null | undefined): number | null {
  if (!value) return null;
  const match = /^(\d{1,2}):(\d{2})$/.exec(value.trim());
  if (!match) return null;
  const hours = Number(match[1]);
  const mins = Number(match[2]);
  if (hours < 0 || hours > 23 || mins < 0 || mins > 59) return null;
  return hours * 60 + mins;
}

export function formatMinutes(totalMinutes: number): string {
  const wrapped = ((Math.round(totalMinutes) % 1440) + 1440) % 1440;
  const hh = String(Math.floor(wrapped / 60)).padStart(2, "0");
  const mm = String(wrapped % 60).padStart(2, "0");
  return `${hh}:${mm}`;
}

export function stepTimeHHMM(value: string, deltaMinutes: number): string {
  const mins = parseHHMM(value) ?? 18 * 60;
  return formatMinutes(mins + deltaMinutes);
}

export function resolveScheduleMinutes(
  value: string,
  daylight: Daylight,
): number | null {
  if (value === "sunset") return parseHHMM(daylight.sunset);
  if (value === "sunrise") return parseHHMM(daylight.sunrise);
  return parseHHMM(value);
}

export function scheduleTimeText(value: string, daylight: Daylight): string {
  if (value === "sunset") {
    return daylight.sunset ? `At sunset (${daylight.sunset})` : "At sunset";
  }
  if (value === "sunrise") {
    return daylight.sunrise ? `At sunrise (${daylight.sunrise})` : "At sunrise";
  }
  return value;
}

/** Plain-word label for selected days (0 = Monday .. 6 = Sunday). */
export function dayChipsText(days: readonly number[]): string {
  const unique = [...new Set(days.filter((d) => d >= 0 && d <= 6))].sort(
    (a, b) => a - b,
  );
  if (unique.length === 0) return "No days";
  if (unique.length === 7) return "Every day";
  if (unique.join(",") === "0,1,2,3,4") return "Weekdays";
  if (unique.join(",") === "5,6") return "Weekends";
  return unique.map((d) => SHORT_DAYS[d]).join(", ");
}

export function profileNameFor(
  profileId: string | null,
  profiles: readonly Profile[],
): string {
  if (profileId === null) return "Lights off";
  return (
    profiles.find((p) => p.id === profileId)?.name ?? "Unknown profile"
  );
}

export function scheduleSummaryText(
  schedule: Schedule,
  profiles: readonly Profile[],
  daylight: Daylight,
): string {
  const start = scheduleTimeText(schedule.start, daylight);
  const end = scheduleTimeText(schedule.end, daylight);
  const target = profileNameFor(schedule.profile_id, profiles);
  return `${start} to ${end}, ${target}`;
}

/** Collects display swatches for a profile from its parts. */
export function profileSwatches(profile: Profile | undefined): string[] {
  if (!profile) return [];
  const entries = Object.values(profile.look.parts);
  const active = entries.filter((p) => p.on);
  const source = active.length > 0 ? active : entries;
  const seen = new Set<string>();
  const out: string[] = [];
  for (const part of source) {
    for (const c of part.colors) {
      const hex = normalizeHexColor(c);
      if (hex && !seen.has(hex)) {
        seen.add(hex);
        out.push(hex);
        if (out.length >= 6) return out;
      }
    }
  }
  return out;
}

export type TimelineSegment = {
  color: string;
  endMin: number;
  label: string;
  leftPct: number;
  profileId: string | null;
  scheduleId: string;
  startMin: number;
  widthPct: number;
};

/**
 * Builds 24-hour timeline segments for `day` (0 = Monday .. 6 = Sunday).
 * Ranges that end before they start run past midnight, so `day`'s overnight
 * start renders at the end of today and `(day + 6) % 7`'s overnight wrap
 * renders from 00:00 on today.
 */
export function buildTimelineSegments(
  schedules: readonly Schedule[],
  day: number,
  profiles: readonly Profile[],
  daylight: Daylight,
): TimelineSegment[] {
  const prevDay = (day + 6) % 7;
  const segments: TimelineSegment[] = [];

  for (const sched of schedules) {
    const start = resolveScheduleMinutes(sched.start, daylight);
    const end = resolveScheduleMinutes(sched.end, daylight);
    if (start === null || end === null || start === end) continue;

    const prof =
      sched.profile_id !== null
        ? profiles.find((p) => p.id === sched.profile_id)
        : undefined;
    const swatches = profileSwatches(prof);
    const color =
      sched.profile_id === null
        ? "var(--d-surface-3)"
        : (swatches[0] ?? "var(--d-neon)");
    const label = sched.name || profileNameFor(sched.profile_id, profiles);

    const pushSeg = (a: number, b: number) => {
      const leftPct = (a / 1440) * 100;
      const widthPct = Math.max(1.5, ((b - a) / 1440) * 100);
      segments.push({
        color,
        endMin: b,
        label,
        leftPct,
        profileId: sched.profile_id,
        scheduleId: sched.id,
        startMin: a,
        widthPct,
      });
    };

    if (start < end) {
      if (sched.days.includes(day)) pushSeg(start, end);
    } else {
      if (sched.days.includes(prevDay)) pushSeg(0, end);
      if (sched.days.includes(day)) pushSeg(start, 1440);
    }
  }

  return segments;
}

/** Whether a schedule is active at `(day, minutes)` where 0 = Monday .. 6 = Sunday. */
export function isScheduleActiveAt(
  schedule: Schedule,
  day: number,
  minutes: number,
  daylight: Daylight,
): boolean {
  const start = resolveScheduleMinutes(schedule.start, daylight);
  const end = resolveScheduleMinutes(schedule.end, daylight);
  if (start === null || end === null || start === end) return false;
  if (start < end) {
    return schedule.days.includes(day) && minutes >= start && minutes < end;
  }
  const prevDay = (day + 6) % 7;
  return (
    (schedule.days.includes(day) && minutes >= start) ||
    (schedule.days.includes(prevDay) && minutes < end)
  );
}

/** Later matching row wins when schedules overlap. */
export function activeScheduleAt(
  schedules: readonly Schedule[],
  paused: boolean,
  day: number,
  minutes: number,
  daylight: Daylight,
): Schedule | null {
  if (paused) return null;
  let winner: Schedule | null = null;
  for (const sched of schedules) {
    if (isScheduleActiveAt(sched, day, minutes, daylight)) {
      winner = sched;
    }
  }
  return winner;
}

/** Converts JS Date.getDay() (0 = Sunday .. 6 = Saturday) to contract day (0 = Monday .. 6 = Sunday). */
export function contractWeekday(date: Date): number {
  return (date.getDay() + 6) % 7;
}

export function isBuiltInOffProfile(profile: Profile): boolean {
  return (
    profile.built_in &&
    (profile.id.toLowerCase() === "off" ||
      profile.name.trim().toLowerCase() === "off")
  );
}

/** Formats a held signal for the Now tab banner, normalizing its hex colour. */
export function formatSignalBanner(
  signal: ActiveSignal | null | undefined,
): { color: string; name: string; since: string } | null {
  if (!signal) return null;
  const name = signal.name.trim() || "Light alert";
  const color = normalizeHexColor(signal.color) ?? DEFAULT_LIGHT_COLOR;
  const at = new Date(signal.since_ms);
  const pad = (n: number) => String(n).padStart(2, "0");
  const since = `${pad(at.getHours())}:${pad(at.getMinutes())}`;
  return { color, name, since };
}
