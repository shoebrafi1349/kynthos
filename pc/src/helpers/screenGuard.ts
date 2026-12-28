/**
 * Stream guard (round-18-stream-guard.html, 1a and 1b): when a game is paused on the PC with nobody
 * connected and its virtual TV screen gone. Pure decisions and wording; no Tauri calls here.
 */

export const POLL_MS = 15_000;
export const MAX_TITLE = 32;
const FALLBACK_NAME = "The game";
const ELLIPSIS = "…";

/** The part of the session answer this feature reads. The Rust side sends snake_case; camelCase is tolerated. */
export type GuardSession = {
  session?: {
    app_name?: string;
    paused?: boolean;
    screen_lost?: boolean;
    screenLost?: boolean;
  } | null;
} | null;

/** True only when the host said so explicitly. Errors, null and missing fields never show the banner. */
export function isScreenLost(now: GuardSession | undefined): boolean {
  const s = now?.session;
  if (!s) return false;
  return s.screen_lost === true || s.screenLost === true;
}

export function gameTitleOf(now: GuardSession | undefined): string {
  return now?.session?.app_name ?? "";
}

/** A title that fits a banner and a dialog heading. An empty one becomes "The game". */
export function shortTitle(title: string | null | undefined, max = MAX_TITLE): string {
  const t = (title ?? "").trim();
  if (!t) return FALLBACK_NAME;
  if (t.length <= max) return t;
  return t.slice(0, max - 1).trimEnd() + ELLIPSIS;
}

const nameOrThe = (title: string | null | undefined) => {
  const name = shortTitle(title);
  return name === FALLBACK_NAME ? "the game" : name;
};

export const bannerTitle = (title: string | null | undefined): string => `${shortTitle(title)} lost its TV screen`;
export const closeTitle = (title: string | null | undefined): string => `Close ${nameOrThe(title)}?`;
export const closedMessage = (title: string | null | undefined): string => `Closed ${nameOrThe(title)}.`;

/** The window is hidden or minimized: skip the poll. An unknown state polls. */
export function shouldPoll(visibility: string | undefined): boolean {
  return visibility !== "hidden";
}
