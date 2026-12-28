import { invoke } from "@tauri-apps/api/core";

// Mirrors of the Rust types in local-crates/kynthos-apollo/src/travel.rs.

export type TravelEffect = { label: string; from: string; to: string };

export type TravelModeState = {
  enabled: boolean;
  /** IST time with its offset, such as "2026-10-24T09:00:00+05:30". */
  sinceIso: string | null;
  effects: TravelEffect[];
  /** Plain words about the last switch, such as a part that could not be put back; absent when none. */
  note?: string | null;
};

export type Result<T> = { status: "ok"; data: T } | { status: "error"; error: string };

async function call<T>(cmd: string, args: Record<string, unknown> = {}): Promise<Result<T>> {
  try {
    return { data: await invoke<T>(cmd, args), status: "ok" };
  } catch (e) {
    const message =
      e && typeof e === "object" && "message" in e ? String((e as { message: unknown }).message) : String(e);
    return { error: message, status: "error" };
  }
}

export const TravelMode = {
  get: () => call<TravelModeState>("travel_mode_get"),
  set: (enabled: boolean) => call<TravelModeState>("travel_mode_set", { enabled }),
};
