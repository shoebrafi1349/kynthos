import { createSignal, For, onCleanup, Show, type JSX } from "solid-js";
import type { Look } from "../../api/lights/types";
import {
  DEFAULT_LIGHT_COLOR,
  normalizeHexColor,
  SWATCH_PRESETS,
} from "../../api/lights/logic";
import { LightsStore } from "../../stores/lights";

export default function ColorPicker(props: {
  initialColor: string;
  title?: string;
  /** The look to show on the real lights while this colour is being picked (live preview). */
  previewLook?: (hex: string) => Look | null;
  /** True when the caller applies the look itself on confirm, so the preview is kept, not undone. */
  keepPreviewOnConfirm?: boolean;
  /** Inline version for a card: no title bar, a "previewing" note instead. */
  inline?: boolean;
  onCancel: () => void;
  onConfirm: (hex: string) => void;
}): JSX.Element {
  const start = normalizeHexColor(props.initialColor) ?? DEFAULT_LIGHT_COLOR;
  const [hexInput, setHexInput] = createSignal(start);
  const [validHex, setValidHex] = createSignal(start);
  const [invalidMsg, setInvalidMsg] = createSignal<string | null>(null);

  let committing = false;
  let disposed = false;

  // Whatever way the picker closes (confirm, cancel, drawer closed), the lights go back.
  onCleanup(() => {
    disposed = true;
    void LightsStore.previewEnd();
  });

  function pickHex(raw: string) {
    setHexInput(raw.toUpperCase());
    const normalized = normalizeHexColor(raw);
    if (normalized) {
      setValidHex(normalized);
      setInvalidMsg(null);
      const look = props.previewLook?.(normalized);
      if (look) LightsStore.previewLook(look);
    } else {
      setInvalidMsg("Enter a 6-digit hex colour like #3B82F6.");
    }
  }

  async function handleConfirm() {
    const normalized = normalizeHexColor(hexInput());
    if (!normalized) {
      setInvalidMsg("Enter a 6-digit hex colour like #3B82F6.");
      return;
    }
    if (committing) return;
    committing = true;
    try {
      if (props.keepPreviewOnConfirm) await LightsStore.previewCommit();
      if (!disposed) props.onConfirm(normalized);
    } finally {
      committing = false;
    }
  }

  return (
    <div class={props.inline ? "lg-stack lg-picker-inline" : "lg-stack"}>
      <Show
        when={props.inline}
        fallback={
          <div class="sp-drawer-header">
            <span class="sp-drawer-title">{props.title ?? "Pick a colour"}</span>
            <button type="button" class="d-btn sm ghost" onClick={props.onCancel}>
              Back
            </button>
          </div>
        }
      >
        <div class="lg-live">
          <i aria-hidden="true" /> Previewing on your lights right now
        </div>
      </Show>

      <div class="d-row">
        <span
          class="lg-dot lg"
          style={{ background: validHex() }}
          aria-hidden="true"
        />
        <input
          type="color"
          value={validHex()}
          aria-label="Colour spectrum picker"
          class="lg-focus"
          style={{
            background: "transparent",
            border: "0",
            cursor: "pointer",
            height: "36px",
            width: "44px",
          }}
          onInput={(e) => pickHex(e.currentTarget.value)}
        />
        <input
          type="text"
          class="d-input"
          style={{ "max-width": "130px" }}
          value={hexInput()}
          maxLength={7}
          aria-label="Hex colour code"
          onInput={(e) => pickHex(e.currentTarget.value)}
        />
      </div>

      <Show when={invalidMsg()}>
        {(msg) => (
          <div class="d-tiny" style={{ color: "var(--d-warn)" }}>
            {msg()}
          </div>
        )}
      </Show>

      <div class="d-field">
        <label>Preset swatches</label>
        <div class="lg-swatch-grid">
          <For each={SWATCH_PRESETS}>
            {(swatch) => (
              <button
                type="button"
                class={`lg-swatch-pick ${validHex() === swatch ? "on" : ""}`}
                style={{ background: swatch }}
                aria-label={`Select colour ${swatch}`}
                aria-pressed={validHex() === swatch}
                onClick={() => pickHex(swatch)}
              />
            )}
          </For>
        </div>
      </div>

      <div class="d-row" style={{ "justify-content": "flex-end", "margin-top": "8px" }}>
        <button type="button" class="d-btn ghost" onClick={props.onCancel}>
          Cancel
        </button>
        <button type="button" class="d-btn primary" onClick={() => void handleConfirm()}>
          Use this colour
        </button>
      </div>
    </div>
  );
}
