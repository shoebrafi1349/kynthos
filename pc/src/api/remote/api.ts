import { invoke } from "@tauri-apps/api/core";

// Mirrors of local-crates/kynthos-remote/src/commands.rs.

export type PairingInfo = {
  code: string;
  expires_at: string;
  host: string | null;
  port: number;
  link: string;
  qr_svg: string;
};

export type DeviceRole = "phone" | "tv";

/** What a paired phone may do: everything, or browse and play. A TV can only play, whatever this says. */
export type DeviceAccess = "full" | "player";

export type PairedDevice = {
  id: string;
  name: string;
  role: DeviceRole;
  access: DeviceAccess;
  last_ip?: string | null;
  paired_at: string;
  last_seen: string | null;
  /** How it paired; "guest" for a guest pass. */
  created_via?: string | null;
  /** A friend's phone with a guest pass (`isGuest` in setupLogic also knows a damaged one). */
  guest?: boolean;
  /** When the guest pass ends (UTC). */
  expires_at?: string | null;
};

type Result<T> = { status: "ok"; data: T } | { status: "error"; error: string };

async function call<T>(cmd: string, args: Record<string, unknown> = {}): Promise<Result<T>> {
  try {
    return { data: await invoke<T>(cmd, args), status: "ok" };
  } catch (e) {
    return { error: String(e), status: "error" };
  }
}

export const Remote = {
  devices: () => call<PairedDevice[]>("remote_devices"),
  /** One more hour for a guest; answers the new end. */
  extendGuest: (deviceId: string) => call<string>("remote_extend_guest", { deviceId }),
  revoke: (deviceId: string) => call<boolean>("remote_revoke_device", { deviceId }),
  /** Removes every paired phone and TV, here and on the streaming host; answers how many went. */
  revokeAll: () => call<number>("remote_revoke_all_devices"),
  setAccess: (deviceId: string, access: DeviceAccess) => call<boolean>("remote_set_device_access", { access, deviceId }),
  startPairing: (role: DeviceRole = "phone") => call<PairingInfo>("remote_start_pairing", { role }),
};
