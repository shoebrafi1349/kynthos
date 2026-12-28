import { createMemo, createSignal, For, Show } from "solid-js";
import { useToast } from "solid-notifications";
import type { AppRow } from "../../bindings";
import { AppsStore } from "../../stores/apps";
import { appRowsWithoutGames } from "../../helpers/appRows";
import { KynthosStore } from "../../stores/kynthos";
import { AddAppTile, AppTile } from "./AppTile";
import { AppSettingsDrawer } from "./AppSettingsDrawer";
import "../../styles/play-apps.css";

export default function AppsTab() {
  const { notify } = useToast();
  const [editing, setEditing] = createSignal<AppRow | "new" | null>(null);

  const gameUuids = createMemo(() => {
    const set = new Set<string>();
    for (const g of KynthosStore.games()) {
      if (g.uuid) set.add(g.uuid);
    }
    return set;
  });

  const nonGameRows = createMemo(() => appRowsWithoutGames(AppsStore.rows(), gameUuids()));

  const waiting = AppsStore.waiting;

  function handleSaved(outcome: "saved" | "queued") {
    // A desktop's Kynthos name and pictures never go to the host.
    const row = editing();
    const desktop = row !== "new" && Boolean(row?.desktop);
    setEditing(null);
    notify(
      outcome === "queued"
        ? "Saved. The host gets it when the stream ends."
        : desktop
          ? "Saved."
          : "Saved to the host.",
      { type: "success" }
    );
    void AppsStore.refresh();
  }

  return (
    <div class="pl-apps-root">
      <Show when={waiting() > 0}>
        <div class="d-banner" role="status">
          {waiting()} change{waiting() === 1 ? "" : "s"} waiting: the host's app list is written when the running game or stream ends.
        </div>
      </Show>

      <Show when={AppsStore.error()}>
        {(e) => (
          <div class="d-banner" role="alert">
            The host did not answer: {e()}
          </div>
        )}
      </Show>

      <Show
        when={AppsStore.loaded()}
        fallback={<div class="d-empty">Loading apps...</div>}
      >
        <div class="pl-apps-grid">
          <For each={nonGameRows()}>
            {(app) => <AppTile app={app} onClick={() => setEditing(app)} />}
          </For>
          <AddAppTile onClick={() => setEditing("new")} />
        </div>
      </Show>

      <Show when={editing()}>
        {(e) => (
          <AppSettingsDrawer
            row={e() === "new" ? null : (e() as AppRow)}
            onClose={() => setEditing(null)}
            onSaved={handleSaved}
          />
        )}
      </Show>
    </div>
  );
}
