import { createRoot, createSignal } from "solid-js";
import { listen } from "@tauri-apps/api/event";
import { Discovery, type ApiResult } from "../api/discovery/api";
import type {
  AddProgress,
  FoundState,
  GamesSettings,
  StoreId,
} from "../api/discovery/types";
import {
  applyAddProgress,
  normalizeFoundState,
  normalizeGamesSettings,
} from "../helpers/discoveryLogic";
import { AppsStore } from "./apps";
import { StreamingStore } from "./streaming";

/**
 * Discovered games on this PC, in-flight add progress, and Settings > Games preferences.
 * Listens to `discovery::updated`, `discovery::progress`, and `discovery::settings`.
 */
const createDiscoveryStore = () => {
  const [state, setState] = createSignal<FoundState | null>(null);
  const [settings, setSettings] = createSignal<GamesSettings | null>(null);
  const [loadingState, setLoadingState] = createSignal(false);
  const [loadingSettings, setLoadingSettings] = createSignal(false);

  // The PC drops finished add rows 2 minutes after they end, but only when state is read.
  // Re-read a little after that so "Ready to play" rows leave the Play page on their own.
  const FINISHED_ROW_RECHECK_MS = 125_000;
  let finishedRowTimer: ReturnType<typeof setTimeout> | null = null;

  function scheduleFinishedRowRecheck(adding: AddProgress[]) {
    const hasFinished = adding.some((item) => item.step === "ready" || item.step === "failed");
    if (!hasFinished || finishedRowTimer) return;
    finishedRowTimer = setTimeout(() => {
      finishedRowTimer = null;
      void refreshState();
    }, FINISHED_ROW_RECHECK_MS);
  }

  function commitState(raw: unknown) {
    const parsed = normalizeFoundState(raw);
    if (!parsed) return;
    setState(parsed);
    scheduleFinishedRowRecheck(parsed.adding);
  }

  function commitSettings(raw: unknown) {
    const parsed = normalizeGamesSettings(raw);
    if (!parsed) return;
    setSettings(parsed);
  }

  async function refreshState(): Promise<ApiResult<FoundState>> {
    setLoadingState(true);
    const res = await Discovery.state();
    setLoadingState(false);
    if (res.status === "ok") {
      commitState(res.data);
    }
    return res;
  }

  async function refreshSettings(): Promise<ApiResult<GamesSettings>> {
    setLoadingSettings(true);
    const res = await Discovery.settings();
    setLoadingSettings(false);
    if (res.status === "ok") {
      commitSettings(res.data);
    }
    return res;
  }

  async function addGame(id: string): Promise<ApiResult<FoundState>> {
    const res = await Discovery.add(id);
    if (res.status === "ok") {
      commitState(res.data);
    }
    return res;
  }

  async function notNow(id: string): Promise<ApiResult<FoundState>> {
    const res = await Discovery.notNow(id);
    if (res.status === "ok") {
      commitState(res.data);
    }
    return res;
  }

  async function neverAsk(id: string): Promise<ApiResult<FoundState>> {
    const res = await Discovery.neverAsk(id);
    if (res.status === "ok") {
      commitState(res.data);
      void refreshSettings();
    }
    return res;
  }

  async function scan(): Promise<ApiResult<FoundState>> {
    setState((prev) => (prev ? { ...prev, scanning: true } : prev));
    const res = await Discovery.scan();
    if (res.status === "ok") {
      commitState(res.data);
    } else {
      setState((prev) => (prev ? { ...prev, scanning: false } : prev));
    }
    return res;
  }

  async function setStoreEnabled(storeId: StoreId, enabled: boolean): Promise<ApiResult<GamesSettings>> {
    const before = settings();
    if (before) {
      setSettings({
        ...before,
        stores: before.stores.map((s) => (s.id === storeId ? { ...s, enabled } : s)),
      });
    }
    const res = await Discovery.setSettings({ [storeId]: enabled }, null);
    if (res.status === "ok") {
      commitSettings(res.data);
    } else if (before) {
      setSettings(before);
    }
    return res;
  }

  async function addFolder(path: string): Promise<ApiResult<GamesSettings>> {
    const res = await Discovery.addFolder(path);
    if (res.status === "ok") {
      commitSettings(res.data);
    }
    return res;
  }

  async function removeFolder(folder: string): Promise<ApiResult<GamesSettings>> {
    const res = await Discovery.setSettings(null, folder);
    if (res.status === "ok") {
      commitSettings(res.data);
    }
    return res;
  }

  async function restoreHidden(id: string): Promise<ApiResult<GamesSettings>> {
    const res = await Discovery.restoreHidden(id);
    if (res.status === "ok") {
      commitSettings(res.data);
    }
    return res;
  }

  void listen<FoundState>("discovery::updated", (event) => {
    commitState(event.payload);
    if (event.payload?.adding?.some((item) => item.step === "ready")) {
      void StreamingStore.refresh();
      void AppsStore.refresh();
    }
  });

  void listen<AddProgress>("discovery::progress", (event) => {
    const progress = event.payload;
    if (!progress || !progress.id) return;
    setState((prev) => {
      const base: FoundState = prev ?? {
        adding: [],
        finds: [],
        host_ready: true,
        last_scan: null,
        scanning: false,
      };
      return applyAddProgress(base, progress);
    });
    if (progress.step === "ready" || progress.step === "failed") {
      scheduleFinishedRowRecheck([progress]);
    }
    if (progress.step === "ready") {
      void StreamingStore.refresh();
      void AppsStore.refresh();
    }
  });

  void listen<GamesSettings>("discovery::settings", (event) => {
    commitSettings(event.payload);
  });

  return {
    addFolder,
    addGame,
    loadingSettings,
    loadingState,
    neverAsk,
    notNow,
    refreshSettings,
    refreshState,
    removeFolder,
    restoreHidden,
    scan,
    setStoreEnabled,
    settings,
    state,
  };
};

export const DiscoveryStore = createRoot(createDiscoveryStore);
