import type { SaveCopy, SavesView } from "../api/saves";

const DAY_MS = 86_400_000;
const MB = 1024 * 1024;

/** "Today, 21:14", "Yesterday, 22:10", "3 days ago, 20:05". Days are counted by the calendar, not by 24 hours. */
export function savedWhen(at: string, now: Date): string {
  const then = new Date(at);
  if (Number.isNaN(then.getTime())) return at;
  const midnight = (d: Date) => new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();
  const days = Math.max(0, Math.round((midnight(now) - midnight(then)) / DAY_MS));
  const day = days === 0 ? "Today" : days === 1 ? "Yesterday" : `${days} days ago`;
  const two = (n: number) => String(n).padStart(2, "0");
  return `${day}, ${two(then.getHours())}:${two(then.getMinutes())}`;
}

export function savedSize(bytes: number): string {
  if (bytes < 1024) return "under 1 KB";
  if (bytes < MB) return `${Math.round(bytes / 1024)} KB`;
  return `${(bytes / MB).toFixed(1)} MB`;
}

export function savedReason(copy: SaveCopy): string {
  return {
    after_play: "After closing",
    before_bring_back: "Before bringing back",
    before_play: "Before starting",
  }[copy.reason];
}

export function savedPlace(copy: SaveCopy): string {
  if (copy.on_pc && copy.on_server) return "This PC and home server";
  return copy.on_server ? "Home server" : "This PC";
}

/** Why a copy cannot be brought back now, or null when it can. */
export function whyNotBringBack(view: SavesView, copy: SaveCopy): string | null {
  if (view.running) return "Quit the game first";
  if (!view.folder) return "Choose the save folder first";
  if (!copy.on_pc && view.server !== "ok") return "The home server is not reachable";
  return null;
}
