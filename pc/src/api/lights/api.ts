import { invoke } from "@tauri-apps/api/core";
import type {
  City,
  GameLightMode,
  LightsApiError,
  LightsResult,
  LightsState,
  Look,
  ScheduleInput,
} from "./types";

function parseErrorObject(raw: unknown): LightsApiError {
  if (raw && typeof raw === "object") {
    const o = raw as { error?: unknown; code?: unknown; message?: unknown };
    const code =
      typeof o.error === "string"
        ? o.error
        : typeof o.code === "string"
          ? o.code
          : "unknown";
    const message =
      typeof o.message === "string" && o.message.trim()
        ? o.message
        : "Something went wrong updating your lights.";
    return { error: code, message };
  }
  const text = String(raw);
  try {
    const parsed = JSON.parse(text) as unknown;
    if (parsed && typeof parsed === "object") {
      return parseErrorObject(parsed);
    }
  } catch {
    // Plain text error; fall through.
  }
  return {
    error: "unknown",
    message: text.trim() || "Something went wrong updating your lights.",
  };
}

function cleanArgs(raw: Record<string, unknown>): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  for (const key of Object.keys(raw).sort()) {
    if (raw[key] !== undefined) {
      out[key] = raw[key];
    }
  }
  return out;
}

async function call<T>(
  cmd: string,
  args: Record<string, unknown> = {},
): Promise<LightsResult<T>> {
  try {
    return { data: await invoke<T>(cmd, args), status: "ok" };
  } catch (e) {
    return { error: parseErrorObject(e), status: "error" };
  }
}

export function lights_state(): Promise<LightsResult<LightsState>> {
  return call<LightsState>("lights_state");
}

export function lights_set(
  look?: Look,
  on?: boolean,
): Promise<LightsResult<LightsState>> {
  return call<LightsState>("lights_set", cleanArgs({ look, on }));
}

export function lights_resume(): Promise<LightsResult<LightsState>> {
  return call<LightsState>("lights_resume");
}

export function lights_profile_create(
  name: string,
  look: Look,
): Promise<LightsResult<LightsState>> {
  return call<LightsState>("lights_profile_create", { look, name });
}

export function lights_profile_update(
  id: string,
  patch: { name?: string; look?: Look },
): Promise<LightsResult<LightsState>> {
  return call<LightsState>(
    "lights_profile_update",
    cleanArgs({ id, look: patch.look, name: patch.name }),
  );
}

export function lights_profile_delete(
  id: string,
): Promise<LightsResult<LightsState>> {
  return call<LightsState>("lights_profile_delete", { id });
}

export function lights_profile_duplicate(
  id: string,
): Promise<LightsResult<LightsState>> {
  return call<LightsState>("lights_profile_duplicate", { id });
}

export function lights_profile_apply(
  id: string,
): Promise<LightsResult<LightsState>> {
  return call<LightsState>("lights_profile_apply", { id });
}

export function lights_default_set(
  profile_id: string,
): Promise<LightsResult<LightsState>> {
  return call<LightsState>("lights_default_set", { profileId: profile_id });
}

export function lights_schedule_create(
  schedule: ScheduleInput,
): Promise<LightsResult<LightsState>> {
  return call<LightsState>("lights_schedule_create", { schedule });
}

export function lights_schedule_update(
  id: string,
  schedule: ScheduleInput,
): Promise<LightsResult<LightsState>> {
  return call<LightsState>("lights_schedule_update", { id, schedule });
}

export function lights_schedule_delete(
  id: string,
): Promise<LightsResult<LightsState>> {
  return call<LightsState>("lights_schedule_delete", { id });
}

export function lights_schedule_order(
  ids: string[],
): Promise<LightsResult<LightsState>> {
  return call<LightsState>("lights_schedule_order", { ids });
}

export function lights_schedules_pause(
  paused: boolean,
): Promise<LightsResult<LightsState>> {
  return call<LightsState>("lights_schedules_pause", { paused });
}

export function lights_cities(q: string): Promise<LightsResult<City[]>> {
  return call<City[]>("lights_cities", { q });
}

export function lights_daylight_set(
  city_id: string,
): Promise<LightsResult<LightsState>> {
  return call<LightsState>("lights_daylight_set", { cityId: city_id });
}

export function lights_games_auto(
  enabled: boolean,
): Promise<LightsResult<LightsState>> {
  return call<LightsState>("lights_games_auto", { enabled });
}

export function lights_game_set(
  game_key: string,
  params: {
    mode?: GameLightMode;
    color?: string | null;
    profile_id?: string | null;
    enabled?: boolean;
  },
): Promise<LightsResult<LightsState>> {
  return call<LightsState>(
    "lights_game_set",
    cleanArgs({
      color: params.color,
      enabled: params.enabled,
      gameKey: game_key,
      mode: params.mode,
      profileId: params.profile_id,
    }),
  );
}

export function lights_signal_set(
  id: string,
  enabled: boolean,
): Promise<LightsResult<LightsState>> {
  return call<LightsState>("lights_signal_set", { enabled, id });
}

export function lights_signal_preview(
  id: string,
): Promise<LightsResult<LightsState>> {
  return call<LightsState>("lights_signal_preview", { id });
}

export function lights_dismiss_signal(): Promise<LightsResult<LightsState>> {
  return call<LightsState>("lights_dismiss_signal");
}

export const lightsDismissSignal = lights_dismiss_signal;

export function lights_screen_match(
  on: boolean,
): Promise<LightsResult<LightsState>> {
  return call<LightsState>("lights_screen_match", { on });
}

export function lights_part_set(
  id: string,
  patch: { name?: string; hidden?: boolean },
): Promise<LightsResult<LightsState>> {
  return call<LightsState>(
    "lights_part_set",
    cleanArgs({ hidden: patch.hidden, id, name: patch.name }),
  );
}

export function lights_part_find(
  id: string,
): Promise<LightsResult<LightsState>> {
  return call<LightsState>("lights_part_find", { id });
}
