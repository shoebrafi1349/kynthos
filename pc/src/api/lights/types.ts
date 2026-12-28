/** Shared TypeScript contract for PC Lights (snake_case matching the Rust backend). */

export type LightsOwner = "kynthos" | "vendor" | "none";

export type LightsSource =
  | "off"
  | "signal"
  | "screen_match"
  | "game"
  | "manual"
  | "schedule"
  | "default";

export type EffectInfo = {
  id: string;
  name: string;
  slots_min: number;
  slots_max: number;
  has_speed: boolean;
  styles: string[];
};

export type PartKind = "gpu" | "header" | "onboard" | "device";

export type Part = {
  id: string;
  name: string;
  default_name: string;
  kind: PartKind;
  hidden: boolean;
};

export type PartLook = {
  on: boolean;
  colors: string[];
};

export type Look = {
  effect: string;
  brightness: number;
  speed: number;
  wave_style: string | null;
  parts: Record<string, PartLook>;
};

export type Profile = {
  id: string;
  name: string;
  look: Look;
  built_in: boolean;
};

export type Schedule = {
  id: string;
  name: string;
  days: number[];
  start: string;
  end: string;
  profile_id: string | null;
};

export type ScheduleInput = Omit<Schedule, "id">;

export type Daylight = {
  city_id: string | null;
  city_name: string | null;
  sunrise: string | null;
  sunset: string | null;
};

export type SignalId =
  | "download_done"
  | "pc_hot"
  | "stream_joined";

export type Signal = {
  id: SignalId | (string & {});
  name: string;
  color: string;
  enabled: boolean;
};

export type ActiveSignal = {
  id: SignalId | (string & {});
  name: string;
  color: string;
  since_ms: number;
};

export type City = {
  id: string;
  name: string;
  country: string;
  lat: number;
  lon: number;
  tz: string;
};

export type GameLightMode = "auto" | "custom" | "profile" | "off";

export type GameLightPref = {
  mode: GameLightMode;
  color: string | null;
  profile_id: string | null;
};

export type LightsState = {
  available: boolean;
  owner: LightsOwner;
  openrgb_installed: boolean;
  on: boolean;
  source: LightsSource;
  source_label: string;
  now: Look | null;
  effects: EffectInfo[];
  parts: Part[];
  profiles: Profile[];
  default_profile_id: string;
  manual: Look | null;
  schedules: Schedule[];
  schedules_paused: boolean;
  daylight: Daylight;
  games_auto: boolean;
  signals: Signal[];
  screen_match: boolean;
  active_signal: ActiveSignal | null;
};

export type LightsTab = "now" | "profiles" | "schedules" | "games" | "signals";

export type LightsApiError = {
  error: string;
  message: string;
};

export type LightsResult<T> =
  | { status: "ok"; data: T }
  | { status: "error"; error: LightsApiError };
