/** Shared TypeScript contract for PC Activity timeline. */

export type ActivityKind =
  | "stream"
  | "game"
  | "art"
  | "device"
  | "problem"
  | "message";

export type ActivityEntry = {
  id: string;
  at: string;
  kind: ActivityKind;
  title: string;
  detail: string;
  game_key?: string | null;
  fix_id?: string | null;
  fixed: boolean;
};

export type ActivityFixReply = {
  state: "done" | "waitingOnPc" | "failed" | string;
  message: string;
  entry: ActivityEntry;
};

export type ActivityApiError = {
  message: string;
};

export type ActivityResult<T> =
  | { data: T; status: "ok" }
  | { error: ActivityApiError; status: "error" };
