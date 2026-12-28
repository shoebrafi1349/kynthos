import { createSignal, Show, type JSX } from "solid-js";
import { open } from "@tauri-apps/plugin-dialog";
import { useToast } from "solid-notifications";
import { commands, type FoundGameDraft } from "../../bindings";
import { KynthosStore } from "../../stores/kynthos";
import { StreamingStore } from "../../stores/streaming";

export interface LocalWayProps {
  onClose: () => void;
}

export default function LocalWay(props: LocalWayProps): JSX.Element {
  const { notify } = useToast();
  const [draft, setDraft] = createSignal<FoundGameDraft | null>(null);
  const [loading, setLoading] = createSignal(false);
  const [adding, setAdding] = createSignal(false);
  const [error, setError] = createSignal<string | null>(null);

  const handlePath = async (path: string) => {
    setLoading(true);
    setError(null);
    try {
      const res = await commands.draftFromPath(path);
      if (res.status === "ok") {
        setDraft(res.data);
      } else {
        setError(res.error || "Could not read game from path.");
      }
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setLoading(false);
    }
  };

  const chooseFolder = async () => {
    setError(null);
    try {
      const selected = await open({ directory: true });
      if (!selected) return;
      const path = typeof selected === "string" ? selected : selected[0];
      if (path) await handlePath(path);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    }
  };

  const chooseProgram = async () => {
    setError(null);
    try {
      const selected = await open({
        filters: [{ name: "Programs", extensions: ["exe", "lnk", "bat"] }],
      });
      if (!selected) return;
      const path = typeof selected === "string" ? selected : selected[0];
      if (path) await handlePath(path);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    }
  };

  const handleAdd = async () => {
    const curDraft = draft();
    if (!curDraft) return;

    setAdding(true);
    setError(null);

    try {
      const res = await commands.addFoundGames([curDraft]);
      if (res.status === "ok") {
        props.onClose();
        notify(`${curDraft.title} added`, { type: "success" });
        void KynthosStore.refreshDownloaded();
        if (StreamingStore?.refresh) {
          void StreamingStore.refresh();
        }
      } else {
        setError(res.error || "Failed to add game.");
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
        when={draft()}
        fallback={
          <>
            <div class="ag-dashed-box">
              <div class="ag-dashed-title">Choose the game's folder or program</div>
              <div class="ag-dashed-buttons">
                <button type="button" class="d-btn" onClick={chooseFolder} disabled={loading()}>
                  Choose a folder
                </button>
                <button type="button" class="d-btn" onClick={chooseProgram} disabled={loading()}>
                  Choose a program file
                </button>
              </div>
            </div>

            <Show when={loading()}>
              <div class="ag-sub" style={{ "text-align": "center" }}>
                Reading path...
              </div>
            </Show>

            <Show when={error()}>
              <div class="ag-error">{error()}</div>
            </Show>

            <div class="ag-acts">
              <button type="button" class="d-btn" onClick={props.onClose} disabled={loading()}>
                Cancel
              </button>
            </div>
          </>
        }
      >
        {(curDraft) => (
          <>
            <div class="ag-found">
              <div class="ag-found-info">
                <div class="ag-found-title">{curDraft().title}</div>
                <Show when={curDraft().program}>
                  <small class="ag-sub">{curDraft().program}</small>
                </Show>
                <Show when={curDraft().note}>
                  <small class="ag-note">{curDraft().note}</small>
                </Show>
                <small class="ag-source">Pictures come from an online picture library</small>
              </div>
              <button
                type="button"
                class="d-link ag-change"
                onClick={() => {
                  setDraft(null);
                  setError(null);
                }}
              >
                Change
              </button>
            </div>

            <Show when={error()}>
              <div class="ag-error">{error()}</div>
            </Show>

            <div class="ag-acts">
              <button type="button" class="d-btn" onClick={props.onClose} disabled={adding()}>
                Cancel
              </button>
              <button type="button" class="d-btn primary" onClick={handleAdd} disabled={adding()}>
                {adding() ? "Adding..." : `Add ${curDraft().title}`}
              </button>
            </div>
          </>
        )}
      </Show>
    </>
  );
}
