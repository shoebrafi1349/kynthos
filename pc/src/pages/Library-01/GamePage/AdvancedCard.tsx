import { createResource, createSignal, For, onMount, Show } from "solid-js";
import { useToast } from "solid-notifications";
import { About, type HostAppMatch } from "../../../api/about/api";
import { AppsStore } from "../../../stores/apps";
import { KynthosStore, type LibGame } from "../../../stores/kynthos";
import { StreamingStore } from "../../../stores/streaming";
import type { createGameActions } from "./useGameActions";
import LinkHostAppModal from "./LinkHostAppModal";
import EditHostEntryModal from "./EditHostEntryModal";
import { tapRow } from "../../../helpers/tapRow";

/**
 * Advanced card: Streaming host entry, Hide from Kynthos, and Uninstall.
 */
export default function AdvancedCard(props: {
  game: LibGame;
  actions: ReturnType<typeof createGameActions>;
}) {
  const { notify } = useToast();
  const [editingHostEntry, setEditingHostEntry] = createSignal(false);
  const [choosingHostApp, setChoosingHostApp] = createSignal(false);
  const [togglingId, setTogglingId] = createSignal<string | null>(null);

  onMount(() => {
    void KynthosStore.refreshCollections();
  });

  async function toggleCollection(collectionId: string) {
    if (togglingId()) return;
    setTogglingId(collectionId);
    const res = await KynthosStore.toggleGameCollection(props.game.key, collectionId);
    setTogglingId(null);
    if (res.status === "error") notify(res.error, { type: "error" });
  }

  const [matches] = createResource(
    () => props.game.key,
    async (key): Promise<HostAppMatch[]> => {
      const r = await About.hostMatches(key);
      return r.status === "ok" && Array.isArray(r.data) ? r.data : [];
    },
  );

  async function linkApp(appId: string) {
    const r = await About.linkExisting(props.game.key, appId);
    if (r.status === "error") return void notify(r.error, { type: "error" });
    notify(`${props.game.title} linked to your streaming host`, { type: "success" });
    setChoosingHostApp(false);
    await StreamingStore.refresh();
    await AppsStore.refresh();
  }

  function handleHostEntryClick() {
    if (props.actions.row()) {
      setEditingHostEntry(true);
    } else {
      setChoosingHostApp(true);
    }
  }

  return (
    <>
      <div class="d-card gp-card" style={{ "margin-top": "14px" }}>
        <div class="gp-card-head">
          <h3>Advanced</h3>
        </div>
        <div class="gp-row gp-row-tap" {...tapRow(handleHostEntryClick)}>
          <div>Streaming host entry</div>
          <span class="gp-row-v">command, working folder, shape ›</span>
        </div>
        <div class="gp-row gp-row-stack">
          <div class="gp-row-label">Collections</div>
          <div class="gp-coll-chips">
            <Show
              when={KynthosStore.collections().length > 0}
              fallback={<span class="d-tiny">No collections yet. Create them on the Play page.</span>}
            >
              <For each={KynthosStore.collections()}>
                {(c) => {
                  const active = () => c.game_keys.includes(props.game.key);
                  return (
                    <button
                      type="button"
                      class={`pl-coll-chip ${active() ? "on" : ""}`}
                      aria-pressed={active()}
                      disabled={togglingId() === c.id}
                      onClick={() => void toggleCollection(c.id)}
                    >
                      <span class="pl-coll-dot" style={{ background: c.color }} />
                      <span>{c.name}</span>
                    </button>
                  );
                }}
              </For>
            </Show>
          </div>
        </div>
        <div class="gp-row gp-row-tap" {...tapRow(() => props.actions.hide())}>
          <div>Hide from Kynthos</div>
          <span class="gp-row-v"> ›</span>
        </div>
        <div class="gp-row gp-row-tap" {...tapRow(() => void props.actions.uninstall())}>
          <div>
            Uninstall
            <small>runs its uninstaller, keeps save backups</small>
          </div>
          <span class="gp-row-v"> ›</span>
        </div>
      </div>

      <Show when={editingHostEntry()}>
        <EditHostEntryModal
          title={props.game.title}
          actions={props.actions}
          close={() => setEditingHostEntry(false)}
          openLinkModal={() => setChoosingHostApp(true)}
        />
      </Show>

      <Show when={choosingHostApp()}>
        <LinkHostAppModal
          title={props.game.title}
          host="streaming host"
          matches={matches() ?? []}
          apps={AppsStore.rows()}
          close={() => setChoosingHostApp(false)}
          link={linkApp}
        />
      </Show>
    </>
  );
}
