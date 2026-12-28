import { invoke } from "@tauri-apps/api/core";

// Mirrors of kynthos-launch keeper_page.rs.

export type SaveReason = "after_play" | "before_bring_back" | "before_play";

export type SaveCopy = {
  file: string;
  /** This PC's time, `yyyy-MM-ddTHH:mm:ss`. */
  at: string;
  bytes: number;
  reason: SaveReason;
  on_pc: boolean;
  on_server: boolean;
  waiting: boolean;
};

export type SavesView = {
  on: boolean;
  folder: string | null;
  folder_found: boolean;
  running: boolean;
  cloud: boolean;
  copies: SaveCopy[];
  undo: string | null;
  server: string | null;
};

export const SavesApi = {
  bringBack: (gameKey: string, file: string) => invoke<SavesView>("saves_bring_back", { file, gameKey }),
  copyNow: (gameKey: string) => invoke<SavesView>("saves_copy_now", { gameKey }),
  setOn: (gameKey: string, on: boolean) => invoke<SavesView>("saves_set_on", { gameKey, on }),
  view: (gameKey: string) => invoke<SavesView>("saves_view", { gameKey }),
};
