import { createSignal, onMount, Show, For, type JSX } from "solid-js";
import { useToast } from "solid-notifications";
import { commands, type FoundGameDraft } from "../../bindings";
import { KynthosStore } from "../../stores/kynthos";
import { StreamingStore } from "../../stores/streaming";
import { Toggle } from "../Kynthos/Parts";

export interface ScanWayProps {
  onClose: () => void;
}

export default function ScanWay(props: ScanWayProps): JSX.Element {
  const { notify } = useToast();
  const [scanning, setScanning] = createSignal(true);
  const [drafts, setDrafts] = createSignal<FoundGameDraft[]>([]);
  const [selected, setSelected] = createSignal<boolean[]>([]);
  const [adding, setAdding] = createSignal(false);
  const [error, setError] = createSignal<string | null>(null);

  const runScan = async () => {
    setScanning(true);
    setError(null);
    try {
      const res = await commands.findMyGames();
      if (res.status === "ok") {
        setDrafts(res.data);
        setSelected(res.data.map((d) => !d.note));
      } else {
        setError(res.error || "Could not find games on this PC.");
      }
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setScanning(false);
    }
  };

  onMount(() => {
    void runScan();
  });

  const toggleItem = (idx: number, val: boolean) => {
    setSelected((prev) => {
      const next = [...prev];
      next[idx] = val;
      return next;
    });
  };

  const tickedCount = () => selected().filter(Boolean).length;

  const handleAddTicked = async () => {
    const allDrafts = drafts();
    const sel = selected();
    const ticked = allDrafts.filter((_, i) => sel[i]);
    if (ticked.length === 0) return;

    setAdding(true);
    setError(null);

    try {
      const res = await commands.addFoundGames(ticked);
      if (res.status === "ok") {
        const count = res.data;
        props.onClose();
        notify(`${count} ${count === 1 ? "game" : "games"} added`, { type: "success" });
        void KynthosStore.refreshDownloaded();
        if (StreamingStore?.refresh) {
          void StreamingStore.refresh();
        }
      } else {
        setError(res.error || "Failed to add games.");
      }
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setAdding(false);
    }
  };

  return (
    <>
      <Show
        when={!scanning()}
        fallback={
          <>
            <div class="ag-scan-bar">
              <i class="ag-scan-bar-fill" />
            </div>
            <p class="ag-scan-msg">Looking in Steam, Epic, GOG, HoYoPlay and emulator folders...</p>
          </>
        }
      >
        <Show when={error()}>
          <div class="ag-error">{error()}</div>
        </Show>

        <Show
          when={drafts().length > 0}
          fallback={
            <>
              <p class="ag-empty">No new games found. Use A game on this PC for anything we missed.</p>
              <div class="ag-acts">
                <button type="button" class="d-btn" onClick={props.onClose}>
                  Cancel
                </button>
              </div>
            </>
          }
        >
          <div class="ag-count">
            Found {drafts().length} {drafts().length === 1 ? "game" : "games"}
          </div>

          <div class="ag-scan-list">
            <For each={drafts()}>
              {(draft, index) => {
                const sub = `${draft.store} - ${draft.folder || draft.program || ""}`;
                return (
                  <div class="ag-found">
                    <div class="ag-found-info">
                      <div class="ag-found-title">{draft.title}</div>
                      <small class="ag-sub">{sub}</small>
                      <Show when={draft.note}>
                        <small class="ag-note">{draft.note}</small>
                      </Show>
                    </div>
                    <Toggle
                      on={selected()[index()]}
                      onChange={(val) => toggleItem(index(), val)}
                      label={`Include ${draft.title}`}
                    />
                  </div>
                );
              }}
            </For>
          </div>

          <div class="ag-acts">
            <button type="button" class="d-btn" onClick={props.onClose} disabled={adding()}>
              Cancel
            </button>
            <button
              type="button"
              class="d-btn primary"
              onClick={handleAddTicked}
              disabled={adding() || tickedCount() === 0}
            >
              {adding() ? "Adding..." : "Add the ticked games"}
            </button>
          </div>
        </Show>
      </Show>
    </>
  );
}
