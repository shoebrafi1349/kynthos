/** Shared TypeScript contract for Live now and PC messages. */

export type LiveRoute = "home" | "away" | "unknown";

export type LiveView = {
  device: string;
  game_key?: string | null;
  game_title: string;
  cover?: string | null;
  started_at: string;
  seconds: number;
  route: LiveRoute;
  fps?: number | null;
  bitrate_kbps?: number | null;
  width?: number | null;
  height?: number | null;
};

export type PcMessage = {
  text: string;
  to_device: string;
  at: string;
};

export type LiveApiError = {
  message: string;
};

export type LiveResult<T> =
  | { data: T; status: "ok" }
  | { error: LiveApiError; status: "error" };
