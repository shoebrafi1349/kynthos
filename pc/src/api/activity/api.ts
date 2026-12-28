import { invoke } from "@tauri-apps/api/core";
import type { ActivityEntry, ActivityFixReply, ActivityResult } from "./types";

function toErrorMessage(raw: unknown): string {
  if (raw && typeof raw === "object" && "message" in raw) {
    const msg = (raw as { message?: unknown }).message;
    if (typeof msg === "string" && msg.trim()) return msg;
  }
  const text = String(raw).trim();
  return text || "Could not load activity right now.";
}

async function call<T>(
  cmd: string,
  args: Record<string, unknown> = {},
): Promise<ActivityResult<T>> {
  try {
    return { data: await invoke<T>(cmd, args), status: "ok" };
  } catch (e) {
    return { error: { message: toErrorMessage(e) }, status: "error" };
  }
}

export function activityList(
  limit: number | null = 200,
): Promise<ActivityResult<ActivityEntry[]>> {
  return call<ActivityEntry[]>("activity_list", { limit });
}

export function activityFix(id: string): Promise<ActivityResult<ActivityFixReply>> {
  return call<ActivityFixReply>("activity_fix", { id });
}
