import { createRoot, createSignal } from "solid-js";
import { listen } from "@tauri-apps/api/event";
import { commands, type AppRow, type PendingSummary } from "../bindings";

/** How often the host's app list is re-read (it changes in the host's web page too). */
const POLL_MS = 30_000;

/** Every host app (the Apps page), and the changes waiting for a stream to end. */
const createAppsStore = () => {
  const [rows, setRows] = createSignal<AppRow[]>([]);
  const [pending, setPending] = createSignal<PendingSummary>({ new_apps: [], uuids: [] });
  const [error, setError] = createSignal<string | null>(null);
  /** False until the first read has finished, so a fresh page does not claim "No apps yet". */
  const [loaded, setLoaded] = createSignal(false);

  async function refresh() {
    try {
      const [r, p] = await Promise.all([commands.apolloAppRows(), commands.apolloPendingSaves()]);
      if (r.status === "ok") {
        setRows(r.data);
        setError(null);
      } else {
        setError(r.error.message);
      }
      if (p.status === "ok") setPending(p.data);
    } catch (e) {
      setError(String(e));
    } finally {
      setLoaded(true);
    }
  }

  void refresh();
  setInterval(() => void refresh(), POLL_MS);
  void listen("session::changed", () => void refresh());

  const waiting = () => pending().uuids.length + pending().new_apps.length;

  return { error, loaded, pending, refresh, rows, waiting };
};

export const AppsStore = createRoot(createAppsStore);
