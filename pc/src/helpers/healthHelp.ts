import type { HealthItem } from "../api/health/types";

/** A button on a health banner for a problem Kynthos cannot repair itself. */
export type HelpAction = { label: string; uri: string };

const SETTINGS_URI = /^ms-settings:[a-z0-9-]{1,64}$/;

/** True only for a Windows Settings page address such as `ms-settings:network-wifi`. */
export function isSettingsUri(uri: string | null | undefined): boolean {
  return typeof uri === "string" && SETTINGS_URI.test(uri);
}

/** The item's help button, or null when it has none or its address is not a Settings page. */
export function helpActionOf(item: Pick<HealthItem, "helpAction"> | null | undefined): HelpAction | null {
  const action = item?.helpAction;
  if (!action || !isSettingsUri(action.uri)) return null;
  const label = action.label?.trim();
  return label ? { label, uri: action.uri } : null;
}

/**
 * The clock time of an ISO timestamp as written in it ("2026-10-24T18:40:00+05:30" gives "6:40 PM"),
 * so the PC's own time zone is never converted. Null when the text has no time.
 */
export function formatSinceTime(iso: string | null | undefined): string | null {
  const m = /T(\d{2}):(\d{2})/.exec(iso ?? "");
  if (!m) return null;
  const hour = Number(m[1]);
  if (hour > 23 || Number(m[2]) > 59) return null;
  const twelve = hour % 12 === 0 ? 12 : hour % 12;
  return `${twelve}:${m[2]} ${hour < 12 ? "AM" : "PM"}`;
}

/** The plain sentences the PC's Travel mode sends back; anything else is shown as the fallback. */
const KNOWN_TRAVEL_ERRORS = [
  "Could not change the Windows power plan.",
  "Could not reach the streaming host.",
  "The streaming host did not answer in time.",
  "The streaming host did not accept the change.",
  "Could not save the travel settings.",
  "Could not find the settings folder.",
];

/** A Travel mode error as words for people: a known plain sentence is kept, anything else becomes `fallback`. */
export function plainTravelError(raw: string | null | undefined, fallback: string): string {
  const text = (raw ?? "").trim();
  return KNOWN_TRAVEL_ERRORS.some((known) => text.startsWith(known)) ? text : fallback;
}
