/** Shared TypeScript contract for PC Playtime (snake_case matching the Rust backend). */

export type SummaryRange = "week" | "month" | "last_month";

export type GamePlaytime = {
  game_key: string;
  minutes: number;
  name: string;
  stream_minutes: number;
};

export type DayPlaytime = {
  date: string;
  minutes: number;
  top_game?: string | null;
};

export type PlaytimeSummary = {
  per_day: DayPlaytime[];
  per_game: GamePlaytime[];
  range: SummaryRange;
  total_minutes: number;
  total_stream_minutes: number;
};

export type PlaytimeGameInfo = {
  game_key: string;
  last_played: string | null;
  minutes_month: number;
};

export type PlaytimeApiError = {
  message: string;
};

export type PlaytimeResult<T> =
  | { data: T; status: "ok" }
  | { error: PlaytimeApiError; status: "error" };
