import { createRoot, createSignal, type Accessor } from "solid-js";
import { listen } from "@tauri-apps/api/event";
import { convertFileSrc } from "@tauri-apps/api/core";
import {
  commands,
  type AppPatch,
  type AppStats,
  type ArtShape,
  type CollectionView,
  type DownloadedGame,
  type PcStatus,
  type SessionNow,
} from "../bindings";
import { AppsStore } from "./apps";
import { StreamingStore } from "./streaming";
import { LibraryApi } from "../api/library/api";
import type { Store } from "../api/discovery/types";

/** How often the running app is checked (session::changed also refreshes it). */
const SESSION_POLL_MS = 5_000;
const STATS_POLL_MS = 60_000;

/** An AppPatch with only `fields` set. */
export function patch(fields: Partial<AppPatch>): AppPatch {
  return {
    backup: null,
    cmd: null,
    cover_url: null,
    display_name: null,
    elevated: null,
    name: null,
    quit_on_disconnect: null,
    resolution_boost: null,
    sgdb_game_id: null,
    shape: null,
    working_dir: null,
    ...fields,
  };
}

/** One library entry: a host-linked game, a repack download, or both. */
export type LibGame = {
  /** game_key: the repack link, or apollo:<uuid>. */
  key: string;
  title: string;
  uuid: string | null;
  /** the host cover, else the repack picture. */
  fallback: string;
  exeExists: boolean;
  kept: boolean;
  can_reinstall: boolean;
  store: Store | null;
  installed: DownloadedGame | null;
  folder: string;
};

const library = new LibraryApi();

const createKynthosStore = () => {
  const [session, setSession] = createSignal<SessionNow | null>(null);
  const [stats, setStats] = createSignal<AppStats[]>([]);
  const [downloaded, setDownloaded] = createSignal<DownloadedGame[]>([]);
  const [collections, setCollections] = createSignal<CollectionView[]>([]);
  const [pc, setPc] = createSignal<PcStatus | null>(null);

  async function refreshSession() {
    try {
      const r = await commands.apolloSessionNow();
      setSession(r.status === "ok" ? r.data : null);
    } catch {
      setSession(null);
    }
  }

  async function refreshStats() {
    try {
      const r = await commands.apolloStats();
      if (r.status === "ok") setStats(r.data);
    } catch (e) {
      console.warn("Stats:", e);
    }
  }

  async function refreshDownloaded() {
    try {
      setDownloaded(await library.getDownloadedGames());
    } catch (e) {
      console.warn("Downloaded games:", e);
    }
  }

  async function refreshCollections() {
    try {
      const r = await commands.collectionsList();
      if (r.status === "ok") setCollections(r.data);
    } catch (e) {
      console.warn("Collections:", e);
    }
  }

  async function refreshPc() {
    const r = await commands.kynthosPcStatus();
    if (r.status === "ok") setPc(r.data);
  }

  void refreshSession();
  void refreshStats();
  void refreshDownloaded();
  void refreshCollections();
  setInterval(() => void refreshSession(), SESSION_POLL_MS);
  setInterval(() => void refreshStats(), STATS_POLL_MS);
  void listen("session::changed", () => {
    void refreshSession();
    void refreshStats();
  });
  void listen("library::uninstalled", () => {
    void refreshDownloaded();
    void refreshCollections();
  });
  void listen("library::changed", () => {
    void refreshDownloaded();
    void refreshCollections();
  });

  // ---------------------------------------------------------------- art

  const art = new Map<string, Accessor<string | null>>();
  /**
   * A game's picture of one shape (SteamGridDB, chosen or automatic), loaded once. It is a file the
   * app saved on this PC (a cropped image, or a copy that survives a stalled CDN), else the picture's URL.
   */
  function artFor(key: string, shape: ArtShape): Accessor<string | null> {
    const id = `${key}|${shape}`;
    const known = art.get(id);
    if (known) return known;
    // Not on the host (yet): no SteamGridDB art; ask again next time.
    // The built-in Desktop is not a library game, but its pictures are picked the same way.
    if (!StreamingStore.get(key) && !AppsStore.rows().some((r) => r.desktop?.game_key === key)) return () => null;
    const [url, setUrl] = createSignal<string | null>(null);
    art.set(id, url);
    commands
      .apolloArtSrc(key, shape)
      .then((r) => r.status === "ok" && showArt(r.data, setUrl))
      .catch(() => undefined);
    return url;
  }
  /** A saved file is shown at once; a remote URL (no local copy) only if it loads, so the fallback shows otherwise. */
  function showArt(src: string | null, set: (url: string | null) => void) {
    if (!src || !src.startsWith("http")) return set(src ? convertFileSrc(src) : null);
    const probe = new Image();
    probe.onload = () => set(src);
    probe.onerror = () => set(null);
    probe.src = src;
  }
  /** Forget a picture after it was changed, so the next look loads it again. */
  function forgetArt(key: string, shape: ArtShape) {
    art.delete(`${key}|${shape}`);
  }

  // ---------------------------------------------------------------- library

  /** Library games: host-linked games and installed repacks, by title. */
  function games(): LibGame[] {
    const out = new Map<string, LibGame>();
    for (const g of StreamingStore.linked().values()) {
      const dir = g.link.last_synced.working_dir.replace(/^"|"$/g, "");
      out.set(g.link.game_key, {
        can_reinstall: g.can_reinstall ?? false,
        exeExists: g.exe_exists,
        fallback: g.cover_file ? convertFileSrc(g.cover_file) : "",
        folder: dir,
        installed: null,
        kept: g.kept ?? false,
        key: g.link.game_key,
        store: g.store ?? null,
        title: g.link.display_name ?? g.link.title,
        uuid: g.link.apollo_uuid,
      });
    }
    for (const d of downloaded()) {
      const linked = out.get(d.href);
      if (linked) {
        linked.installed = d;
        if (!linked.fallback) linked.fallback = d.img;
        continue;
      }
      out.set(d.href, {
        can_reinstall: false,
        exeExists: !!d.executable_info?.executable_path,
        fallback: d.img,
        folder: d.installation_info?.output_folder ?? "",
        installed: d,
        kept: false,
        key: d.href,
        store: null,
        title: d.title,
        uuid: null,
      });
    }
    return [...out.values()].sort((a, b) => a.title.localeCompare(b.title));
  }

  const statsFor = (uuid: string | null) => (uuid ? stats().find((s) => s.app_uuid === uuid) : undefined);
  const isLive = (uuid: string | null) => !!uuid && session()?.session.app_uuid === uuid;
  const collectionsFor = (key: string) => collections().filter((c) => c.game_keys.includes(key));

  async function createCollection(name: string, color: string) {
    const r = await commands.collectionCreate(name, color);
    if (r.status === "error") return r;
    await refreshCollections();
    return r;
  }

  async function updateCollection(
    id: string,
    fields: { name?: string; color?: string; show_on_phone?: boolean },
  ) {
    const r = await commands.collectionUpdate(
      id,
      fields.name ?? null,
      fields.color ?? null,
      fields.show_on_phone ?? null,
    );
    if (r.status === "error") return r;
    await refreshCollections();
    return r;
  }

  async function deleteCollection(id: string) {
    const r = await commands.collectionDelete(id);
    if (r.status === "error") return r;
    await refreshCollections();
    return r;
  }

  async function setCollectionGames(id: string, gameIds: string[]) {
    const r = await commands.collectionSetGames(id, gameIds);
    if (r.status === "error") return r;
    await refreshCollections();
    return r;
  }

  async function setGameCollections(gameId: string, collectionIds: string[]) {
    const r = await commands.gameSetCollections(gameId, collectionIds);
    if (r.status === "error") return r;
    await refreshCollections();
    return r;
  }

  async function toggleGameCollection(gameKey: string, collectionId: string) {
    const current = collectionsFor(gameKey).map((c) => c.id);
    const next = current.includes(collectionId)
      ? current.filter((id) => id !== collectionId)
      : [...current, collectionId];
    return setGameCollections(gameKey, next);
  }

  return {
    artFor,
    collections,
    collectionsFor,
    createCollection,
    deleteCollection,
    downloaded,
    forgetArt,
    games,
    isLive,
    pc,
    refreshCollections,
    refreshDownloaded,
    refreshPc,
    refreshSession,
    refreshStats,
    session,
    setCollectionGames,
    setGameCollections,
    stats,
    statsFor,
    toggleGameCollection,
    updateCollection,
  };
};

export const KynthosStore = createRoot(createKynthosStore);

// ---------------------------------------------------------------- formatting

export function playtime(seconds: number): string {
  const h = Math.floor(seconds / 3600);
  const m = Math.round((seconds % 3600) / 60);
  return h > 0 ? `${h}h played` : `${m} min played`;
}

/** "today", "yesterday", the weekday this week, else the local date (IST on this PC). */
export function lastPlayed(iso: string): string {
  const d = new Date(iso);
  const now = new Date();
  const day = (x: Date) => new Date(x.getFullYear(), x.getMonth(), x.getDate()).getTime();
  const days = Math.round((day(now) - day(d)) / 86_400_000);
  if (days <= 0) return "today";
  if (days === 1) return "yesterday";
  if (days < 7) return d.toLocaleDateString(undefined, { weekday: "long" });
  return `${d.getDate()} ${d.toLocaleDateString(undefined, { month: "short" })} ${d.getFullYear()}`;
}

export function minutesLabel(seconds: number): string {
  const m = Math.max(1, Math.round(seconds / 60));
  return m >= 60 ? `${Math.floor(m / 60)} h ${m % 60} min` : `${m} min`;
}

export function gb(bytes: number): string {
  return `${Math.round(bytes / 1024 ** 3)} GB`;
}
