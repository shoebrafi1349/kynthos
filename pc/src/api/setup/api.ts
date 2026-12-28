import { invoke } from "@tauri-apps/api/core";
import type { DeviceAccess, DeviceRole } from "../remote/api";
import { normalizeError, normalizePairing } from "../../stores/setupLogic";
import type {
  ApiResult,
  CheckReport,
  DiskFloorInfo,
  DriveInfo,
  FoundGame,
  LanStatus,
  PairRequestEvent,
  PairingView,
  SetupStatus,
  SteamScan,
  WakeStatus,
} from "./types";

// Thin wrappers over the setup, LAN and pairing commands of the family edition. Every call returns
// a result object (never throws), so a command that is still a stub shows a calm message instead
// of an error screen. Command names are the snake_case forms of the Rust command names.

export async function call<T>(cmd: string, args: Record<string, unknown> = {}): Promise<ApiResult<T>> {
  try {
    return { data: await invoke<T>(cmd, args), status: "ok" };
  } catch (e) {
    return { error: normalizeError(e), status: "error" };
  }
}

export type PairedPeer = { id: string; name: string; role: string; lastSeen?: string | null };

export const Setup = {
  cancel: () => call<null>("setup_cancel"),
  chooseDrive: (drive: string) => call<CheckReport>("setup_choose_drive", { drive }),
  /** Connect a device to Ready (`setup_continue`). */
  continue: () => call<SetupStatus>("setup_continue"),
  /** Ready to done: "Open Kynthos" on the last screen. */
  finish: () => call<null>("setup_finish"),
  /** Games on this PC that the streaming host does not run yet (at most 24). */
  foundGames: () => call<FoundGame[]>("setup_found_games"),
  listDrives: () => call<DriveInfo[]>("setup_list_drives"),
  markInstalledManually: () => call<SetupStatus>("setup_mark_installed_manually"),
  openDownloadPage: () => call<null>("setup_open_download_page"),
  /** "Restart now": Windows restarts in about 10 seconds. */
  restartPc: () => call<null>("setup_restart_pc"),
  retry: () => call<null>("setup_retry"),
  runCheck: () => call<CheckReport>("setup_run_check"),
  scanSteam: () => call<SteamScan>("setup_scan_steam"),
  skipForExisting: () => call<null>("setup_skip_for_existing"),
  start: () => call<null>("setup_start"),
  status: () => call<SetupStatus>("setup_status"),
  supportDetails: () => call<string>("setup_support_details"),
  useOwnEngine: () => call<null>("setup_use_own_engine"),
};

/** Settings > Downloads > "Keep free space on the drive". */
export const DiskFloor = {
  get: () => call<DiskFloorInfo>("disk_floor_get"),
  /** 10 to 500 GB; the PC refuses anything else. */
  set: (floorGb: number) => call<null>("disk_floor_set", { floorGb }),
};

export const Wake = {
  /** Turns on Wake on Magic Packet with one Windows permission question; returns the new state. */
  enable: () => call<WakeStatus>("setup_wake_enable"),
  /** Reads the adapters' wake settings (read only). */
  status: () => call<WakeStatus>("setup_wake_status"),
};

export const Connect = {
  /**
   * Allow. `number` is what the PC's screen showed; the PC refuses the answer when it is not the request's
   * number. `role` and `access` are the person's choice; without `access` a phone may only play.
   */
  acceptPairRequest: (requestId: string, number: string | null, role: DeviceRole, access: DeviceAccess) =>
    call<null>("remote_accept_pair_request", { access, approve: true, number, requestId, role }),
  cancelPairing: () => call<null>("remote_cancel_pairing"),
  denyPairRequest: (requestId: string) => call<null>("remote_deny_pair_request", { requestId }),
  devices: async (): Promise<ApiResult<PairedPeer[]>> => {
    const r = await call<{ id: string; name: string; role?: string; last_seen?: string | null }[]>("remote_devices");
    if (r.status === "error") return r;
    return {
      data: r.data.map((d) => ({ id: d.id, lastSeen: d.last_seen ?? null, name: d.name, role: d.role ?? "phone" })),
      status: "ok",
    };
  },
  lanStatus: () => call<LanStatus>("remote_lan_status"),
  /** Devices waiting for an answer right now, for a screen opened after the prompt arrived. */
  pairRequests: () => call<PairRequestEvent[]>("remote_pair_requests"),
  /**
   * Renames a paired device (1 to 40 characters) and its streaming host client. An unknown id
   * rejects with "404". `hostNote` (plain words) is set when the host name was not changed.
   */
  renameDevice: (deviceId: string, name: string) =>
    call<{ hostNameChanged: boolean; hostNote: string | null }>("remote_rename_device", { deviceId, name }),
  /** Removes a paired device (and its streaming host client). */
  revokeDevice: (deviceId: string) => call<boolean>("remote_revoke_device", { deviceId }),
  setLanMode: (enabled: boolean) => call<LanStatus>("remote_set_lan_mode", { enabled }),
  /** A code for one friend's phone: play only, on the home Wi-Fi, until midnight. */
  startGuestPass: async (): Promise<ApiResult<PairingView>> => {
    const r = await call<unknown>("remote_start_guest_pass");
    if (r.status === "error") return r;
    const view = normalizePairing(r.data, Date.now());
    if (!view?.guestUntil) return { error: { code: "unknown", details: null, message: "No code was returned." }, status: "error" };
    return { data: view, status: "ok" };
  },
  startPairing: async (role: DeviceRole = "phone"): Promise<ApiResult<PairingView>> => {
    const r = await call<unknown>("remote_start_pairing", { role });
    if (r.status === "error") return r;
    const view = normalizePairing(r.data, Date.now());
    if (!view) return { error: { code: "unknown", details: null, message: "No code was returned." }, status: "error" };
    return { data: view, status: "ok" };
  },
  /**
   * `code` is the six digit NUMBER the device shows on its own screen (a TV with no camera), not a code
   * the device made up (pairing v2.1). The command keeps its old name and argument.
   */
  submitDeviceCode: (code: string, role: DeviceRole) =>
    call<{ id: string; name: string; role?: string }>("remote_submit_device_code", { code, role }),
};
