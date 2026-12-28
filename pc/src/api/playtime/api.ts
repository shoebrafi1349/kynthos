import { invoke } from "@tauri-apps/api/core";
import type {
  PlaytimeGameInfo,
  PlaytimeResult,
  PlaytimeSummary,
  SummaryRange,
} from "./types";

function toErrorMessage(raw: unknown): string {
  if (raw && typeof raw === "object" && "message" in raw) {
    const msg = (raw as { message?: unknown }).message;
    if (typeof msg === "string" && msg.trim()) return msg;
  }
  const text = String(raw).trim();
  return text || "Could not load playtime right now.";
}

async function call<T>(
  cmd: string,
  args: Record<string, unknown>,
): Promise<PlaytimeResult<T>> {
  try {
    return { data: await invoke<T>(cmd, args), status: "ok" };
  } catch (e) {
    return { error: { message: toErrorMessage(e) }, status: "error" };
  }
}

export function playtimeSummary(
  range: SummaryRange,
): Promise<PlaytimeResult<PlaytimeSummary>> {
  return call<PlaytimeSummary>("playtime_summary", { range });
}

export function playtimeGame(
  key: string,
): Promise<PlaytimeResult<PlaytimeGameInfo>> {
  return call<PlaytimeGameInfo>("playtime_game", { key });
}
