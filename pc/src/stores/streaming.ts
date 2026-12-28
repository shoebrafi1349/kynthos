import { createRoot, createSignal } from "solid-js";
import { listen } from "@tauri-apps/api/event";
import { convertFileSrc } from "@tauri-apps/api/core";
import { Apollo, type LinkedGame, type PendingExe } from "../api/apollo/api";

/** How often the list is read again while Kynthos is open (from the catalog; nothing is pulled from the host). */
const REFRESH_INTERVAL_MS = 60_000;

/**
 * Which library games are on the host, keyed by game key (the download page address, or
 * `apollo:<uuid>` for apps imported from the host). Read from Kynthos's catalog on
 * start, every minute, and whenever the backend adds a game or holds one for an
 * exe choice. The host is written one way by the backend's sync; host-side edits
 * are not pulled back (docs/architecture/game-catalog.md).
 */
const createStreamingStore = () => {
  const [linked, setLinked] = createSignal<Map<string, LinkedGame>>(new Map());
  const [pending, setPending] = createSignal<PendingExe[]>([]);
  const [configured, setConfigured] = createSignal(false);
  const [checked, setChecked] = createSignal(false);

  async function refresh() {
    const status = await Apollo.status();
    const ok = status.status === "ok" && status.data.reachable;
    setConfigured(ok);
    setChecked(true);
    if (!ok) return;
    const [games, held] = await Promise.all([Apollo.linkedGames(), Apollo.pending()]);
    if (games.status === "ok") {
      setLinked(new Map(games.data.map((g) => [g.link.game_key, g])));
    }
    if (held.status === "ok") setPending(held.data);
  }

  const get = (gameKey: string) => linked().get(gameKey);

  /** The host cover wins over the repack image when the game is linked. */
  const coverFor = (gameKey: string, fallback: string) => {
    const file = get(gameKey)?.cover_file;
    return file ? convertFileSrc(file) : fallback;
  };

  const imported = () =>
    [...linked().values()]
      .filter((g) => g.link.game_key.startsWith("apollo:"))
      .sort((a, b) => a.link.title.localeCompare(b.link.title));

  void refresh();
  setInterval(() => void refresh(), REFRESH_INTERVAL_MS);
  void listen("apollo::added", () => refresh());
  void listen("apollo::needs_exe", () => refresh());
  void listen("library::changed", () => refresh());

  return { checked, configured, coverFor, get, imported, linked, pending, refresh };
};

export const StreamingStore = createRoot(createStreamingStore);
