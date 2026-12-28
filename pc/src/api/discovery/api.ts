import { call } from "../setup/api";
import type { ApiResult } from "../setup/types";
import type {
  FoundState,
  GamesSettings,
  MissingActionReply,
  StoreId,
} from "./types";

/** Wrappers for the game discovery, settings, and missing-game Tauri commands. */
export const Discovery = {
  add: (id: string) => call<FoundState>("discovery_add", { id }),
  addFolder: (path: string) => call<GamesSettings>("games_settings_add_folder", { path }),
  keepMissing: (gameKey: string) => call<MissingActionReply>("missing_keep", { gameKey }),
  neverAsk: (id: string) => call<FoundState>("discovery_never_ask", { id }),
  notNow: (id: string) => call<FoundState>("discovery_not_now", { id }),
  reinstallMissing: (gameKey: string) => call<string>("missing_reinstall", { gameKey }),
  removeMissing: (gameKey: string) => call<MissingActionReply>("missing_remove", { gameKey }),
  restoreHidden: (id: string) => call<GamesSettings>("discovery_restore_hidden", { id }),
  scan: () => call<FoundState>("discovery_scan"),
  setSettings: (
    stores: Partial<Record<StoreId, boolean>> | null = null,
    removeFolder: string | null = null,
  ) => call<GamesSettings>("games_settings_set", { removeFolder, stores }),
  settings: () => call<GamesSettings>("games_settings"),
  state: () => call<FoundState>("discovery_state"),
};

export type { ApiResult };
