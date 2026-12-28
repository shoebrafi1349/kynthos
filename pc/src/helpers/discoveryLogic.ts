// Pure logic for game discovery, missing games, and Settings > Games.
// No Solid and no Tauri imports here, so it is unit tested with `node --test`.

import type {
  AddProgress,
  AddStep,
  Find,
  FoundState,
  GamesSettings,
  HiddenFind,
  Store,
  StoreId,
  StoreRow,
} from "../api/discovery/types";

export const STORE_ORDER: readonly StoreId[] = [
  "steam",
  "epic",
  "xbox",
  "ea",
  "gog",
  "hoyoplay",
];

const STORE_NAMES: Record<Store, string> = {
  ea: "EA app",
  epic: "Epic Games",
  folder: "Custom folder",
  gog: "GOG Galaxy",
  hoyoplay: "HoYoPlay",
  steam: "Steam",
  xbox: "Xbox app",
};

/** Plain-word label for a store key. */
export function storeLabel(store: Store | string | null | undefined): string {
  if (!store) return "Other";
  return STORE_NAMES[store as Store] ?? "Other";
}

/** Sorts store rows in the contract order: Steam, Epic, Xbox, EA, GOG, HoYoPlay. */
export function sortStores(stores: readonly StoreRow[]): StoreRow[] {
  const rank = new Map<StoreId, number>(STORE_ORDER.map((id, idx) => [id, idx]));
  return [...stores].sort((a, b) => (rank.get(a.id) ?? 99) - (rank.get(b.id) ?? 99));
}

/** Finds waiting for a decision, excluding any game already shown in `adding`. */
export function visibleFinds(state: FoundState | null | undefined): Find[] {
  if (!state) return [];
  const inProgress = new Set(state.adding.map((item) => item.id));
  return state.finds.filter((find) => !inProgress.has(find.id));
}

/** Splits finds into the primary visible card and any extra collapsed finds. */
export function splitVisibleFinds(
  finds: readonly Find[],
  expanded: boolean,
): { extra: Find[]; hiddenCount: number; primary: Find | null } {
  if (finds.length === 0) {
    return { extra: [], hiddenCount: 0, primary: null };
  }
  const primary = finds[0];
  if (expanded) {
    return { extra: finds.slice(1), hiddenCount: 0, primary };
  }
  return { extra: [], hiddenCount: Math.max(0, finds.length - 1), primary };
}

/** Applies a `discovery::progress` update into a `FoundState` without mutating the input. */
export function applyAddProgress(state: FoundState, progress: AddProgress): FoundState {
  const idx = state.adding.findIndex((item) => item.id === progress.id);
  const nextAdding =
    idx === -1
      ? [...state.adding, progress]
      : state.adding.map((item, i) => (i === idx ? progress : item));
  const nextFinds =
    progress.step === "failed"
      ? state.finds
      : state.finds.filter((find) => find.id !== progress.id);
  return {
    ...state,
    adding: nextAdding,
    finds: nextFinds,
  };
}

export type ProgressStepState = "done" | "active" | "pending" | "failed";

/** Maps an add progress step (`host` -> `art` -> `ready`) to one step pill state. */
export function progressStepState(
  current: AddStep,
  target: "host" | "art" | "ready",
): ProgressStepState {
  if (current === "failed") return "failed";
  if (current === "ready") return "done";
  if (current === "host") {
    return target === "host" ? "active" : "pending";
  }
  // current === "art"
  if (target === "host") return "done";
  if (target === "art") return "active";
  return "pending";
}

/** Plain-word headline for an in-flight or finished add item. */
export function addProgressHeadline(step: AddStep): string {
  switch (step) {
    case "host":
      return "Adding to streaming host...";
    case "art":
      return "Getting game pictures...";
    case "ready":
      return "Ready to play";
    case "failed":
      return "Could not add this game";
  }
}

/** Exact plain-word message when a user tries to launch a game missing from disk. */
export function missingGameMessage(title: string | null | undefined): string {
  const name = (title ?? "").trim() || "This game";
  return `${name} is not on this PC. Reinstall it or remove it from Kynthos.`;
}

/** True when a missing game should show the prompt card on its game page. */
export function isMissingPromptVisible(
  game: { exeExists: boolean; kept: boolean } | null | undefined,
): boolean {
  return !!game && !game.exeExists && !game.kept;
}

/** True when an error payload indicates the streaming host is not set up or unreachable. */
export function isNoHostError(
  err: { code?: string | null; message?: string | null } | null | undefined,
): boolean {
  if (!err) return false;
  const text = `${err.code ?? ""} ${err.message ?? ""}`;
  return /no_host|no streaming host|host is not/i.test(text);
}

/** Status line for the Settings > Games "Check for games" control. */
export function checkedTimeLabel(lastScan: string | null | undefined, scanning: boolean): string {
  if (scanning) return "Checking for games...";
  const time = (lastScan ?? "").trim();
  return time ? `Checked at ${time}` : "Not checked yet";
}

/** Summary text for Settings > Games stores row. */
export function storesSummary(stores: readonly StoreRow[]): string {
  const installed = stores.filter((s) => s.installed);
  if (installed.length === 0) return "None found";
  const enabled = installed.filter((s) => s.enabled);
  return `${enabled.length} of ${installed.length} on`;
}

/** Summary text for Settings > Games custom folders row. */
export function foldersSummary(folders: readonly string[]): string {
  if (folders.length === 0) return "None";
  return folders.length === 1 ? "1 folder" : `${folders.length} folders`;
}

/** Summary text for Settings > Games hidden finds row. */
export function hiddenSummary(hidden: readonly HiddenFind[]): string {
  if (hidden.length === 0) return "None";
  return `${hidden.length} hidden`;
}

/** Validates a picked folder path before sending it to the backend. */
export function isValidFolderPath(path: string | null | undefined): boolean {
  if (typeof path !== "string") return false;
  const trimmed = path.trim();
  if (!trimmed) return false;
  return !/[\u0000-\u001f\u007f]/.test(trimmed);
}

/** Defensive parser for `FoundState` JSON payloads. */
export function normalizeFoundState(raw: unknown): FoundState | null {
  if (!raw || typeof raw !== "object") return null;
  const o = raw as Record<string, unknown>;
  const findsRaw = Array.isArray(o.finds) ? o.finds : [];
  const addingRaw = Array.isArray(o.adding) ? o.adding : [];

  const finds: Find[] = findsRaw
    .filter((item): item is Record<string, unknown> => !!item && typeof item === "object")
    .map((item) => ({
      cover: typeof item.cover === "string" && item.cover.trim() ? item.cover : null,
      folder: typeof item.folder === "string" ? item.folder : "",
      id: typeof item.id === "string" ? item.id : "",
      store: normalizeStore(item.store),
      title: typeof item.title === "string" ? item.title : "Unknown game",
    }))
    .filter((f) => f.id.length > 0);

  const adding: AddProgress[] = addingRaw
    .filter((item): item is Record<string, unknown> => !!item && typeof item === "object")
    .map((item) => ({
      game_key: typeof item.game_key === "string" ? item.game_key : null,
      id: typeof item.id === "string" ? item.id : "",
      message: typeof item.message === "string" ? item.message : "",
      step: normalizeAddStep(item.step),
      title: typeof item.title === "string" ? item.title : "Game",
    }))
    .filter((a) => a.id.length > 0);

  return {
    adding,
    finds,
    host_ready: Boolean(o.host_ready),
    last_scan: typeof o.last_scan === "string" && o.last_scan.trim() ? o.last_scan.trim() : null,
    scanning: Boolean(o.scanning),
  };
}

/** Defensive parser for `GamesSettings` JSON payloads. */
export function normalizeGamesSettings(raw: unknown): GamesSettings | null {
  if (!raw || typeof raw !== "object") return null;
  const o = raw as Record<string, unknown>;
  const storesRaw = Array.isArray(o.stores) ? o.stores : [];
  const foldersRaw = Array.isArray(o.folders) ? o.folders : [];
  const hiddenRaw = Array.isArray(o.hidden) ? o.hidden : [];

  const stores: StoreRow[] = storesRaw
    .filter((s): s is Record<string, unknown> => !!s && typeof s === "object")
    .map((s) => {
      const id = normalizeStoreId(s.id);
      if (!id) return null;
      return {
        enabled: Boolean(s.enabled),
        id,
        installed: Boolean(s.installed),
        name: typeof s.name === "string" && s.name.trim() ? s.name : storeLabel(id),
        path: typeof s.path === "string" ? s.path : null,
      };
    })
    .filter((s): s is StoreRow => s !== null);

  const folders = foldersRaw.filter((f): f is string => typeof f === "string" && f.trim().length > 0);

  const hidden: HiddenFind[] = hiddenRaw
    .filter((h): h is Record<string, unknown> => !!h && typeof h === "object")
    .map((h) => ({
      id: typeof h.id === "string" ? h.id : "",
      store: normalizeStore(h.store),
      title: typeof h.title === "string" ? h.title : "Unknown game",
    }))
    .filter((h) => h.id.length > 0);

  return {
    folders,
    hidden,
    stores: sortStores(stores),
  };
}

function normalizeStore(value: unknown): Store {
  if (typeof value === "string" && value in STORE_NAMES) {
    return value as Store;
  }
  return "folder";
}

function normalizeStoreId(value: unknown): StoreId | null {
  if (typeof value === "string" && (STORE_ORDER as readonly string[]).includes(value)) {
    return value as StoreId;
  }
  return null;
}

function normalizeAddStep(value: unknown): AddStep {
  if (value === "host" || value === "art" || value === "ready" || value === "failed") {
    return value;
  }
  return "host";
}
