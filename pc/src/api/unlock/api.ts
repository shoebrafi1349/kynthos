import { call } from "../setup/api";
import type { UnlockChange, UnlockState } from "./types";

/** Wrappers for the Wake and unlock Tauri commands. */
export const Unlock = {
  allowPhone: (deviceId: string, allowed: boolean, checkNumber: string | null) =>
    call<UnlockChange>("unlock_allow_phone", { allowed, checkNumber, deviceId }),
  lockNow: () => call<null>("unlock_lock_now"),
  powerOn: (deviceId: string, on: boolean) => call<UnlockChange>("unlock_power_on", { deviceId, on }),
  powerOnAway: (on: boolean) => call<UnlockChange>("unlock_power_on_away", { on }),
  powerOnTidy: () => call<UnlockChange>("unlock_power_on_tidy"),
  remove: () => call<UnlockChange>("unlock_remove"),
  setUp: () => call<UnlockChange>("unlock_set_up"),
  state: () => call<UnlockState>("unlock_state"),
};
