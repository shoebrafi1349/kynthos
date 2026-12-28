import { invoke } from "@tauri-apps/api/core";
import type { LiveResult, LiveView, PcMessage } from "./types";

function toErrorMessage(raw: unknown): string {
  if (raw && typeof raw === "object" && "message" in raw) {
    const msg = (raw as { message?: unknown }).message;
    if (typeof msg === "string" && msg.trim()) return msg;
  }
  const text = String(raw).trim();
  return text || "Could not complete live stream request.";
}

async function call<T>(
  cmd: string,
  args: Record<string, unknown> = {},
): Promise<LiveResult<T>> {
  try {
    return { data: await invoke<T>(cmd, args), status: "ok" };
  } catch (e) {
    return { error: { message: toErrorMessage(e) }, status: "error" };
  }
}

export function liveNow(): Promise<LiveResult<LiveView | null>> {
  return call<LiveView | null>("live_now");
}

export function liveSendMessage(text: string): Promise<LiveResult<PcMessage>> {
  return call<PcMessage>("live_send_message", { text });
}
