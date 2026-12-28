// Pure rules for the SteamGridDB key steps (round 95). Kept free of Solid and Tauri so
// `node --test src/helpers/artKey.test.mjs` can run them.

/** Where the key lives: Preferences, API, on SteamGridDB. */
export const KEY_PAGE_URL = "https://www.steamgriddb.com/profile/preferences/api";
/** After "Open SteamGridDB", the clipboard is looked at for this long and no longer. */
export const CLIPBOARD_WATCH_MS = 5 * 60 * 1000;

/** True for exactly 32 letters and digits (the PC checks the same thing again before saving). */
export function isKeyShaped(text: string): boolean {
  return /^[A-Za-z0-9]{32}$/.test(text);
}

/** True while the clipboard may still be looked at: opened, not yet dismissed, inside the time window. */
export function isWatching(openedAt: number | null, now: number, stopped: boolean): boolean {
  return openedAt !== null && !stopped && now - openedAt >= 0 && now - openedAt <= CLIPBOARD_WATCH_MS;
}

/** The first letter shown on a tile that has no picture. */
export function tileInitial(title: string): string {
  const first = Array.from(title.trim())[0];
  return first ? first.toUpperCase() : "?";
}

/** How many found games still have no picture, once every one has been looked up. `null` while any is pending. */
export function missingCount(state: Record<string, "has" | "none">, total: number): number | null {
  const values = Object.values(state);
  if (values.length < total) return null;
  return values.filter((v) => v === "none").length;
}
