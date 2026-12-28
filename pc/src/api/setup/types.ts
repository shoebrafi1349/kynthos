// Hand-written mirrors of the family-edition commands, kept in step with the Rust structs in
// local-crates/kynthos-setup/src/commands.rs and kynthos-remote/src/lan_commands.rs.
// All JSON is camelCase (`#[serde(rename_all = "camelCase")]`). `bindings.ts` is not regenerated
// for these, so this file is the source of truth for the frontend. Health and away types live in
// `../health/types.ts`.
export type { DeviceRole } from "../remote/api";

/** Error every setup command rejects with (`SetupError`; health uses the same shape). */
export type ApiError = { code: string; message: string; details: string | null };
export type ApiResult<T> = { status: "ok"; data: T } | { status: "error"; error: ApiError };

// ---------------------------------------------------------------- setup

/** The four install steps, in order. */
export type SetupStepId = "download" | "install" | "login" | "configure";
export type StepStatus = "todo" | "active" | "done" | "failed" | "skipped";

export type SetupStep = {
  id: SetupStepId | (string & {});
  label: string;
  status: StepStatus | (string & {});
  percent: number | null;
};

export type SetupHelpAction = "openDownloadPage" | "checkAntivirus" | "tryAgain";

export type SetupFailure = {
  code: string;
  message: string;
  canRetry: boolean;
  helpAction: SetupHelpAction | (string & {}) | null;
};

export type SetupStatus = {
  state: string;
  step: number;
  steps: SetupStep[];
  failure: SetupFailure | null;
  existingInstall: boolean;
  /** "real" or "fake" (practice mode). */
  mode: "real" | "fake" | (string & {});
};

export type CheckStatus = "ok" | "warn" | "bad" | "todo" | "later";

export type CheckItem = {
  /** "windows" | "gpu" | "disk" | "internet" | "engine" | "otherHost" | "away" | "firewall" */
  id: string;
  status: CheckStatus | (string & {});
  title: string;
  detail: string;
  result: string;
};

export type WindowsInfo = { version: string; build: number; is64bit: boolean; edition: string };
export type GpuInfo = {
  name: string;
  vendor: "nvidia" | "amd" | "intel" | "unknown" | (string & {});
  vramMb: number;
  driverVersion: string;
  encoder: "good" | "limited" | "none" | (string & {});
  /** "NVENC", "AMD AMF", "Intel Quick Sync" or "" when unknown. */
  encoderName?: string;
};
/** `systemShort`: the Windows drive cannot hold the engine, and choosing another drive does not help. */
export type DiskInfo = { drive: string; freeBytes: number; requiredBytes: number; systemShort?: boolean };

export type CheckReport = {
  items: CheckItem[];
  windows: WindowsInfo;
  gpu: GpuInfo;
  disk: DiskInfo;
  canContinue: boolean;
};

export type SteamGameInfo = { name: string; steamId: string };
export type SteamScan = { count: number; games: SteamGameInfo[] };
/** `setup_found_games`: a game on this PC the streaming host does not run yet. */
export type FoundGame = { title: string; exe: string; folder: string };
/** `disk_floor_get`: `isSet` is false while no value is saved ("(automatic)"). */
export type DiskFloorInfo = { floorGb: number; defaultGb: number; isSet: boolean };
/** `letter` is like "C:"; `label` may be empty. */
export type DriveInfo = { letter: string; freeBytes: number; label: string };

/** `setup::progress` */
export type SetupProgressEvent = {
  stepId: SetupStepId | (string & {});
  label: string;
  status: string;
  percent?: number | null;
  bytesDone?: number | null;
  bytesTotal?: number | null;
  etaSeconds?: number | null;
};
/** `setup::state` */
export type SetupStateEvent = { state: string; step: number };
/** `setup::failed` */
export type SetupFailedEvent = { step: string; code: string; message: string; canRetry: boolean };

// ---------------------------------------------------------------- LAN and pairing (kynthos-remote)

export type LanStatus = {
  enabled: boolean;
  addresses: string[];
  port: number;
  advertising: boolean;
  firewallOk: boolean | null;
  /** Fingerprint of the home Wi-Fi certificate while it is on (not shown to people). */
  fingerprint?: string | null;
};

/** One physical network adapter and whether it can wake the PC. */
export type WakeAdapter = {
  name: string;
  description: string;
  connected: boolean;
  mac: string;
  /** "Enabled" | "Disabled" | "Unsupported" | "Unknown" */
  wakeOnMagicPacket: string;
  wakeOnPattern: string;
};

export type WakeStatus = {
  /** "on" | "off" | "unsupported" */
  state: "on" | "off" | "unsupported";
  adapters: WakeAdapter[];
};

/** `remote::deviceConnected` */
export type DeviceConnectedEvent = { deviceId: string; name: string; role: string };
/** `remote::pairRequest` */
export type PairRequestEvent = {
  requestId: string;
  deviceName: string;
  deviceKind: string;
  fromIp: string;
  expiresAt: string;
  /**
   * The number the device shows too; the person compares it before allowing (`readMatchNumber` reads it).
   * Six digits when `source` is "request" (shown as "293 680"), four when it is "code".
   */
  number?: string | number | null;
  /** "request" (the device picked this PC) or "code" (it typed or scanned the PC's code). */
  source?: string;
  /** What the PC would let the device do ("tv" or "phone"); the device's own claim never counts. */
  role?: string;
  /** When the guest pass would end (UTC); only for a friend asking for a guest pass. */
  guestUntil?: string | null;
};
/** `remote::guestEnded`: a guest pass ran out. */
export type GuestEndedEvent = { deviceId: string; name: string; endedAt: string | null };
/** `remote::pairAbandoned`: a device started pairing and did not finish (`at` is India time, RFC 3339). */
export type PairAbandonedEvent = { address: string; at: string };
/** `remote::lanChanged` */
export type LanChangedEvent = { addresses: string[] };

/**
 * `remote_start_pairing` returns both snake_case and camelCase copies of some fields
 * (expires_at / expiresAt, qr_svg / qrSvg). This is the one shape the screens use.
 */
export type PairingView = {
  code: string;
  expiresAtMs: number;
  link: string;
  qrSvg: string;
  hostName: string | null;
  /** When the guest pass ends; null for an ordinary code. */
  guestUntil: string | null;
};
