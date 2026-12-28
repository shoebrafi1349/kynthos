import { invoke } from "@tauri-apps/api/core";
import type { Store } from "../discovery/types";

// Mirrors of the Rust types in local-crates/kynthos-apollo.

export type Orientation = "landscape" | "portrait";
export type Profile = "full" | "basic";

export type ApolloStatus = {
  apollo_login_saved: boolean;
  steamgriddb_key_saved: boolean;
  reachable: boolean;
  host_name: string;
  error: string | null;
  host_kind: "apollo" | "vibepollo";
  host_label: string;
  host_config_dir: string;
  host_service_name: string;
  token_saved: boolean;
};

export type SyncedFields = { name: string; cmd: string; working_dir: string; image_path: string };

export type AppLink = {
  apollo_uuid: string;
  game_key: string;
  title: string;
  /** The name to show in Kynthos instead of `title`, when one is set. */
  display_name?: string | null;
  orientation: Orientation;
  landscape: { virtual_display: boolean; scale_factor: number };
  last_synced: SyncedFields;
  focus?: [number, number] | null;
  logo_style?: string | null;
};

export type LinkedGame = {
  link: AppLink;
  cover_file: string | null;
  exe_exists: boolean;
  kept?: boolean;
  can_reinstall?: boolean;
  store?: Store | null;
};

export type PendingExe = { game_key: string; title: string; candidates: string[] };

export type CoverCandidate = { url: string; thumb: string; width: number; height: number };

export type AutoAddOutcome =
  | { kind: "added"; value: AppLink }
  | { kind: "already_linked"; value: AppLink }
  | { kind: "needs_exe"; value: PendingExe }
  | { kind: "no_executable" }
  | { kind: "not_configured"; value: string };

export type SyncReport = { adopted: string[]; unlinked: string[] };

export type AddGameRequest = {
  game_key: string;
  title: string;
  exe: string;
  working_dir?: string | null;
  cover_url?: string | null;
  profile?: Profile | null;
  orientation?: Orientation | null;
};

export type GamePatch = { name?: string | null; exe?: string | null; working_dir?: string | null };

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

export const Apollo = {
  addGame: (request: AddGameRequest) => call<AppLink>("apollo_add_game", { request }),
  artFile: (gameKey: string) => call<string>("apollo_art_file", { gameKey }),
  autoAdd: (gameKey: string, title: string, installPath: string) =>
    call<AutoAddOutcome>("apollo_auto_add", { gameKey, installPath, title }),
  /** One real SteamGridDB call with the saved key. */
  checkSteamGridDbKey: () => call<null>("apollo_check_steamgriddb_key"),
  clearFocus: (gameKey: string) => call<AppLink>("apollo_clear_focus", { gameKey }),
  clients: () => call<unknown>("apollo_clients"),
  /** Creates or refreshes the game's shortcut and icon in the games shortcut folder. */
  createShortcut: (gameKey: string) => call<string>("apollo_create_shortcut", { gameKey }),
  createToken: () => call<null>("apollo_create_token"),
  dismissPending: (gameKey: string) => call<null>("apollo_dismiss_pending", { gameKey }),
  importUnlinked: () => call<AppLink[]>("apollo_import_unlinked"),
  linkedGames: () => call<LinkedGame[]>("apollo_linked_games"),
  pending: () => call<PendingExe[]>("apollo_pending"),
  removeGame: (gameKey: string) => call<null>("apollo_remove_game", { gameKey }),
  /** Deletes the key; pictures already saved stay. */
  removeSteamGridDbKey: () => call<null>("apollo_remove_steamgriddb_key"),
  /** Forgets the saved host certificate so the next connection trusts the host's current one. */
  resetHostCertPin: () => call<string>("apollo_reset_host_cert_pin"),
  saveArtFile: (gameKey: string, path: string) => call<null>("apollo_save_art_file", { gameKey, path }),
  searchCovers: (title: string) => call<CoverCandidate[]>("apollo_search_covers", { title }),
  setCover: (gameKey: string, imageUrl: string) => call<AppLink>("apollo_set_cover", { gameKey, imageUrl }),
  setFocus: (gameKey: string, x: number, y: number) => call<AppLink>("apollo_set_focus", { gameKey, x, y }),
  setLogin: (username: string, password: string) => call<null>("apollo_set_login", { password, username }),
  setLogoStyle: (gameKey: string, style: string | null) => call<AppLink>("apollo_set_logo_style", { gameKey, style }),
  setOrientation: (gameKey: string, orientation: Orientation) =>
    call<AppLink>("apollo_set_orientation", { gameKey, orientation }),
  /** Empty source and dest remove the backup step. */
  setSaveBackup: (gameKey: string, source: string, dest: string) =>
    call<AppLink>("apollo_set_save_backup", { dest, gameKey, source }),
  /** Checks the key with one real call, saves it only if it works, then fetches missing art in the background. */
  setSteamGridDbKey: (key: string) => call<null>("apollo_set_steamgriddb_key", { key }),
  status: () => call<ApolloStatus>("apollo_status"),
  /** Quick: no network. */
  steamGridDbKeySaved: () => invoke<boolean>("apollo_steamgriddb_key_saved").catch(() => false),
  sync: () => call<SyncReport>("apollo_sync"),
  /** Hides an app from Fit; Apollo is not changed. */
  unlink: (gameKey: string) => call<null>("apollo_unlink", { gameKey }),
  unpair: (clientUuid: string) => call<null>("apollo_unpair", { clientUuid }),
  updateGame: (gameKey: string, patch: GamePatch) => call<AppLink>("apollo_update_game", { gameKey, patch }),
};
