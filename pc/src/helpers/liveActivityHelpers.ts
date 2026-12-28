// Pure helpers for Live now and Activity formatting using local time only.
// No Solid and no Tauri imports here, so it is unit tested with `node --test`.

import type { LiveRoute } from "../api/live/types";

export const MESSAGE_MAX_CHARS = 120;

export const QUICK_MESSAGES = [
  "Dinner is ready",
  "5 more minutes",
  "Need the PC soon",
  "Pause when you can",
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

/** Formats a LiveRoute into plain English, or "-" when unknown. */
export function formatLiveRoute(route: LiveRoute | string | null | undefined): string {
  if (route === "home") return "Home Wi-Fi";
  if (route === "away") return "Away";
  return "-";
}

/** Formats kbps as Mbps with 1 decimal place ("42.6 Mbps"), or "-" when unknown. */
export function formatBitrateMbps(kbps: number | null | undefined): string {
  if (kbps == null || !Number.isFinite(kbps) || kbps <= 0) return "-";
  return `${(kbps / 1000).toFixed(1)} Mbps`;
}

/** Formats fps as "<N> fps", or "-" when unknown. */
export function formatFps(fps: number | null | undefined): string {
  if (fps == null || !Number.isFinite(fps) || fps <= 0) return "-";
  return `${Math.round(fps)} fps`;
}

/** Formats a running stream duration cleanly ("45s", "12m", "1h 05m"). */
export function formatLiveDuration(seconds: number): string {
  if (!Number.isFinite(seconds) || seconds < 0) return "0s";
  const whole = Math.floor(seconds);
  if (whole < 60) return `${whole}s`;
  const totalMins = Math.floor(whole / 60);
  if (totalMins < 60) return `${totalMins}m`;
  const hours = Math.floor(totalMins / 60);
  const mins = totalMins % 60;
  return `${hours}h ${String(mins).padStart(2, "0")}m`;
}

/** Computes elapsed stream seconds from RFC3339 `startedAt` or a fallback seconds count. */
export function elapsedLiveSeconds(
  startedAt: string | null | undefined,
  fallbackSeconds: number,
  nowMs: number = Date.now(),
): number {
  if (startedAt) {
    const parsed = Date.parse(startedAt);
    if (!Number.isNaN(parsed)) {
      return Math.max(0, Math.floor((nowMs - parsed) / 1000));
    }
  }
  return Number.isFinite(fallbackSeconds) ? Math.max(0, Math.floor(fallbackSeconds)) : 0;
}

/** Parses a local RFC3339 timestamp string into a Date, or null if invalid. */
export function parseLocalTimestamp(raw: string): Date | null {
  if (!raw || !raw.trim()) return null;
  const dt = new Date(raw.trim());
  return Number.isNaN(dt.getTime()) ? null : dt;
}

/** Formats local HH:MM ("18:24") for today, "Yesterday", or short local date. */
export function formatActivityTime(rawAt: string, now: Date = new Date()): string {
  const dt = parseLocalTimestamp(rawAt);
  if (!dt) return rawAt;

  const entryDay = new Date(dt.getFullYear(), dt.getMonth(), dt.getDate());
  const today = new Date(now.getFullYear(), now.getMonth(), now.getDate());
  const diffDays = Math.round((today.getTime() - entryDay.getTime()) / MS_PER_DAY);

  if (diffDays <= 0) {
    const hh = String(dt.getHours()).padStart(2, "0");
    const mm = String(dt.getMinutes()).padStart(2, "0");
    return `${hh}:${mm}`;
  }
  if (diffDays === 1) return "Yesterday";
  if (dt.getFullYear() === now.getFullYear()) {
    return `${MONTHS_SHORT[dt.getMonth()]} ${dt.getDate()}`;
  }
  return `${MONTHS_SHORT[dt.getMonth()]} ${dt.getDate()}, ${dt.getFullYear()}`;
}

/** Formats full local date and time for tooltips. */
export function formatActivityTooltip(rawAt: string): string {
  const dt = parseLocalTimestamp(rawAt);
  if (!dt) return rawAt;
  const hh = String(dt.getHours()).padStart(2, "0");
  const mm = String(dt.getMinutes()).padStart(2, "0");
  return `${MONTHS_SHORT[dt.getMonth()]} ${dt.getDate()}, ${dt.getFullYear()} at ${hh}:${mm}`;
}
