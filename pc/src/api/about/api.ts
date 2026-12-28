import { invoke } from "@tauri-apps/api/core";

// Mirrors of the About and host commands in src-tauri. Every field is optional on purpose: the
// page keeps working while a field is missing or a command is not there yet.

export type AboutHost = {
  label?: string;
  version?: string;
  online?: boolean;
  serviceRunning?: boolean;
  webUrl?: string;
  pairedDevices?: number;
};

export type AboutDevice = {
  name: string;
  kind?: string;
  appVersion?: string | null;
  lastSeen?: string | null;
};

export type AboutInfo = {
  version?: string;
  buildId?: string;
  builtAt?: string;
  commit?: string;
  tauriVersion?: string;
  host?: AboutHost;
  tailscaleIp?: string | null;
  remoteApiPort?: number;
  lanIp?: string | null;
  devices?: AboutDevice[];
  publishedBuild?: string | null;
  installApproval?: { enabled?: boolean; stale?: boolean };
  lastBackup?: string | null;
  freeBytesGames?: number | null;
  dataDir?: string;
  logsDir?: string;
  cacheBytes?: number | null;
  /** Not in the agreed contract yet: the folders behind the Helpful places buttons. */
  backupsDir?: string | null;
  cacheDir?: string | null;
};

export type HostAppMatch = { id: string; name: string; sameProgram: boolean; reason: string };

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

export const About = {
  autoGrantStatus: () => call<{ auto_grant_permissions?: boolean }>("apollo_auto_grant_status"),
  createScopedToken: () => call<{ created?: boolean; note?: string }>("apollo_create_scoped_token"),
  gameSize: (gameKey: string) => call<number | null>("game_size_on_disk", { gameKey }),
  hostMatches: (gameKey: string) => call<HostAppMatch[]>("apollo_host_app_matches", { gameKey }),
  info: () => call<AboutInfo>("about_info"),
  linkExisting: (gameKey: string, appId: string) => call<null>("apollo_link_existing_app", { appId, gameKey }),
  setAutoGrant: (enabled: boolean) => call<null>("apollo_set_auto_grant", { enabled }),
};

const UNITS = ["B", "KB", "MB", "GB", "TB"];

/** 41.2 GB style size; one decimal from GB up. */
export function formatSize(bytes: number | null | undefined): string {
  if (bytes == null || bytes < 0) return "unknown";
  let n = bytes;
  let i = 0;
  while (n >= 1024 && i < UNITS.length - 1) {
    n /= 1024;
    i += 1;
  }
  return `${i >= 3 ? n.toFixed(1) : Math.round(n)} ${UNITS[i]}`;
}

/** "2 min ago", "now", or a short date, for a last-seen timestamp. */
export function ago(iso: string | null | undefined): string {
  if (!iso) return "not seen yet";
  const t = Date.parse(iso);
  if (Number.isNaN(t)) return "not seen yet";
  const s = Math.max(0, Math.round((Date.now() - t) / 1000));
  if (s < 60) return "seen now";
  if (s < 3600) return `seen ${Math.round(s / 60)} min ago`;
  if (s < 86400) return `seen ${Math.round(s / 3600)} h ago`;
  const d = new Date(t);
  return `seen ${d.getDate()}/${d.getMonth() + 1}/${d.getFullYear()}`;
}

const STALE_DAYS = 30;
const DAY_MS = 86_400_000;

/** Devices seen within the last month; older entries are leftover test pairings. */
export function recentDevices<T extends { lastSeen?: string | null }>(devices: T[]): T[] {
  const cutoff = Date.now() - STALE_DAYS * DAY_MS;
  return devices.filter((d) => {
    const t = d.lastSeen ? Date.parse(d.lastSeen) : NaN;
    return !Number.isNaN(t) && t >= cutoff;
  });
}
