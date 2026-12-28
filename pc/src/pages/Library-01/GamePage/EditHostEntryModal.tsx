import { createSignal } from "solid-js";
import { Portal } from "solid-js/web";
import { X } from "lucide-solid";
import { open as openDialog } from "@tauri-apps/plugin-dialog";
import type { Orientation } from "../../../bindings";
import { Seg, useDialogKeys } from "../../../components/Kynthos/Parts";
import type { createGameActions } from "./useGameActions";

const SHAPES: { label: string; value: Orientation }[] = [
  { label: "Landscape", value: "landscape" },
  { label: "Portrait", value: "portrait" },
];

/**
 * Edit host entry modal: command, working folder, shape, plus link to choose another host app.
 */
export default function EditHostEntryModal(props: {
  title: string;
  actions: ReturnType<typeof createGameActions>;
  close: () => void;
  openLinkModal: () => void;
}) {
  const r = () => props.actions.row();
  const [cmd, setCmd] = createSignal(r()?.cmd ?? "");
  const [workingDir, setWorkingDir] = createSignal(r()?.working_dir ?? "");
  const [shape, setShape] = createSignal<Orientation>(r()?.shape ?? "landscape");
  const [busy, setBusy] = createSignal(false);

  const focusBox = useDialogKeys(() => props.close());

  async function browseFolder() {
    const picked = await openDialog({
      directory: true,
      multiple: false,
      title: "Choose the working folder",
    });
    if (typeof picked === "string") {
      setWorkingDir(picked);
    }
  }

  async function save() {
    setBusy(true);
    await props.actions.saveRow({
      cmd: cmd().trim(),
      shape: shape(),
      working_dir: workingDir().trim(),
    });
    setBusy(false);
    props.close();
  }

  return (
    <Portal>
      <div class="d-scrim" onMouseDown={(e) => e.target === e.currentTarget && props.close()}>
        <div
          class="d-modal"
          style={{ outline: "none", width: "min(520px, 100%)" }}
          role="dialog"
          aria-modal="true"
          aria-label={`Streaming host entry for ${props.title}`}
          tabindex="-1"
          ref={focusBox}
        >
          <div class="d-row d-between">
            <h2>Streaming host entry</h2>
            <button class="d-btn sm ghost" aria-label="Close" onClick={props.close}>
              <X size={14} />
            </button>
          </div>
          <div class="d-note">The command, working folder and shape the streaming host uses for this game.</div>
          <div class="d-modal-body" style={{ display: "flex", "flex-direction": "column", gap: "12px", "margin-top": "12px" }}>
            <div class="d-field">
              <label>Command</label>
              <input
                class="d-input"
                value={cmd()}
                onInput={(e) => setCmd(e.currentTarget.value)}
                placeholder='e.g. "D:\Games\Game.exe"'
              />
            </div>
            <div class="d-field">
              <label>Working folder</label>
              <div class="d-row" style={{ gap: "8px" }}>
                <input
                  class="d-input"
                  value={workingDir()}
                  onInput={(e) => setWorkingDir(e.currentTarget.value)}
                  placeholder="e.g. D:\Games"
                />
                <button class="d-btn sm" onClick={() => void browseFolder()}>
                  Browse
                </button>
              </div>
            </div>
            <div class="d-field">
              <label>Shape</label>
              <Seg value={shape()} options={SHAPES} onChange={setShape} />
            </div>
          </div>
          <div class="d-row d-between" style={{ "margin-top": "20px" }}>
            <button
              class="d-btn ghost sm"
              onClick={() => {
                props.close();
                props.openLinkModal();
              }}
            >
              Choose another host app…
            </button>
            <div class="d-row" style={{ gap: "8px" }}>
              <button class="d-btn sm" onClick={props.close}>
                Cancel
              </button>
              <button class="d-btn primary sm" disabled={busy()} onClick={() => void save()}>
                Save
              </button>
            </div>
          </div>
        </div>
      </div>
    </Portal>
  );
}
