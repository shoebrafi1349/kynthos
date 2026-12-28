// Pure helpers for Playtime formatting, local dates, week labels, filtering, and sorting.
// No Solid and no Tauri imports here, so it is unit tested with `node --test`.

import type { DayPlaytime, GamePlaytime, SummaryRange } from "../api/playtime/types";

export type PlaytimeFilter = "all" | "week";
export type PlaytimeSort = "hours" | "title";

export type WeekBarDay = {
  date: string;
  label: string;
  minutes: number;
};

const WEEKDAYS = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"] as const;
const MONTHS_FULL = [
  "January",
  "February",
  "March",
  "April",
  "May",
  "June",
  "July",
  "August",
  "September",
  "October",
  "November",
  "December",
] as const;
const MONTHS_SHORT = [
  "Jan",
  "Feb",
  "Mar",
  "Apr",
  "May",
  "Jun",
  "Jul",
  "Aug",
  "Sep",
  "Oct",
  "Nov",
  "Dec",
] as const;

const MS_PER_DAY = 86_400_000;

/** Formats hours like the mock-up `fmtHours`: integer when whole, otherwise 1 decimal place. */
export function fmtHours(hours: number): string {
  if (!Number.isFinite(hours) || hours <= 0) return "0";
  const rounded = Math.round(hours * 10) / 10;
  return Number.isInteger(rounded) ? String(rounded) : rounded.toFixed(1);
}

/** Converts integer minutes to hours. */
export function minutesToHours(minutes: number): number {
  if (!Number.isFinite(minutes) || minutes <= 0) return 0;
  return minutes / 60;
}

/** Returns desk minutes (`minutes - stream_minutes`), clamped at 0. */
export function deskMinutesOf(game: Pick<GamePlaytime, "minutes" | "stream_minutes">): number {
  return Math.max(0, game.minutes - game.stream_minutes);
}

/** Formats a local Date as `YYYY-MM-DD` using local calendar fields (never `toISOString`). */
export function localDateKey(d: Date): string {
  const y = d.getFullYear();
  const m = String(d.getMonth() + 1).padStart(2, "0");
  const day = String(d.getDate()).padStart(2, "0");
  return `${y}-${m}-${day}`;
}

/** Parses a `YYYY-MM-DD` string into a local Date at local midnight, or null if invalid. */
export function parseLocalDate(ymd: string): Date | null {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(ymd.trim());
  if (!match) return null;
  const year = Number(match[1]);
  const month = Number(match[2]);
  const day = Number(match[3]);
  const dt = new Date(year, month - 1, day);
  if (
    dt.getFullYear() !== year ||
    dt.getMonth() !== month - 1 ||
    dt.getDate() !== day
  ) {
    return null;
  }
  return dt;
}

/** Short weekday label (`Mon`, `Tue`, ...) from a local `YYYY-MM-DD` string. */
export function weekdayLabel(ymd: string): string {
  const dt = parseLocalDate(ymd);
  if (!dt) return ymd;
  return WEEKDAYS[dt.getDay()];
}

/** Calendar month label (`"December 2026"`), offset by `monthDelta` (`0` = current, `-1` = previous). */
export function monthLabel(now: Date = new Date(), monthDelta: number = 0): string {
  const d = new Date(now.getFullYear(), now.getMonth() + monthDelta, 1);
  return `${MONTHS_FULL[d.getMonth()]} ${d.getFullYear()}`;
}

/** Builds the 7 local weekday bars from `per_day`, falling back to the last 7 local days if empty. */
export function buildWeekDays(
  perDay: readonly DayPlaytime[],
  now: Date = new Date(),
): WeekBarDay[] {
  if (perDay.length > 0) {
    return perDay.map((entry) => ({
      date: entry.date,
      label: weekdayLabel(entry.date),
      minutes: entry.minutes,
    }));
  }
  const out: WeekBarDay[] = [];
  for (let offset = 6; offset >= 0; offset -= 1) {
    const d = new Date(now.getFullYear(), now.getMonth(), now.getDate() - offset);
    const key = localDateKey(d);
    out.push({
      date: key,
      label: WEEKDAYS[d.getDay()],
      minutes: 0,
    });
  }
  return out;
}

/** Plain-word local label for a `YYYY-MM-DD` last-played date (`"Today"`, `"Yesterday"`, `"Dec 12"`). */
export function formatLastPlayedDate(
  ymd: string | null | undefined,
  now: Date = new Date(),
): string {
  if (!ymd) return "Not played yet";
  const dt = parseLocalDate(ymd);
  if (!dt) return "Not played yet";
  const todayLocal = new Date(now.getFullYear(), now.getMonth(), now.getDate());
  const diffDays = Math.round((todayLocal.getTime() - dt.getTime()) / MS_PER_DAY);
  if (diffDays <= 0) return "Today";
  if (diffDays === 1) return "Yesterday";
  if (diffDays < 7) {
    const fullDays = ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"];
    return fullDays[dt.getDay()];
  }
  if (dt.getFullYear() === now.getFullYear()) {
    return `${MONTHS_SHORT[dt.getMonth()]} ${dt.getDate()}`;
  }
  return `${MONTHS_SHORT[dt.getMonth()]} ${dt.getDate()}, ${dt.getFullYear()}`;
}

/** Filters games by `All` or `This week` (games with > 0 minutes in the week map). */
export function filterPlaytimeGames(
  games: readonly GamePlaytime[],
  filter: PlaytimeFilter,
  weekMinutesByKey: ReadonlyMap<string, number>,
): GamePlaytime[] {
  if (filter === "all") {
    return games.filter((g) => g.minutes > 0);
  }
  return games.filter((g) => (weekMinutesByKey.get(g.game_key) ?? 0) > 0);
}

/** Adds library games with no recorded time as 0 h rows (the mock-up lists them after played games). */
export function withZeroGames(
  games: readonly GamePlaytime[],
  library: readonly { key: string; title: string }[],
): GamePlaytime[] {
  const seen = new Set(games.map((g) => g.game_key));
  const zeros = library
    .filter((l) => !seen.has(l.key))
    .map((l) => ({ game_key: l.key, minutes: 0, name: l.title, stream_minutes: 0 }));
  return [...games, ...zeros];
}

/** Sorts games by `Most hours` (descending) or `A to Z` (alphabetical). */
export function sortPlaytimeGames(
  games: readonly GamePlaytime[],
  sort: PlaytimeSort,
): GamePlaytime[] {
  const copy = [...games];
  if (sort === "hours") {
    copy.sort((a, b) => b.minutes - a.minutes || a.name.localeCompare(b.name));
  } else {
    copy.sort((a, b) => a.name.localeCompare(b.name));
  }
  return copy;
}

/** Builds the PNG filename for saving the monthly recap card. */
export function posterFilename(range: SummaryRange, now: Date = new Date()): string {
  const delta = range === "last_month" ? -1 : 0;
  const d = new Date(now.getFullYear(), now.getMonth() + delta, 1);
  const ym = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}`;
  return `your-month-in-games-${ym}.png`;
}
