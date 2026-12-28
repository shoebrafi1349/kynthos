import { createMemo, createSignal, For, Show, type JSX } from "solid-js";
import { ChevronDown, ChevronRight, Eye, EyeOff, Pencil, Sparkles } from "lucide-solid";
import type { Part } from "../../api/lights/types";
import { LightsStore } from "../../stores/lights";

const KIND_LABELS: Record<Part["kind"], string> = {
  device: "Device",
  gpu: "Graphics card",
  header: "ARGB header",
  onboard: "Onboard lights",
};

export default function PartsList(props: {
  parts: Part[];
  openRgbInstalled: boolean;
}): JSX.Element {
  const [editingId, setEditingId] = createSignal<string | null>(null);
  const [draftName, setDraftName] = createSignal("");
  const [showHidden, setShowHidden] = createSignal(false);
  const [findingId, setFindingId] = createSignal<string | null>(null);

  const visibleParts = createMemo(() => props.parts.filter((p) => !p.hidden));
  const hiddenParts = createMemo(() => props.parts.filter((p) => p.hidden));

  function startRename(part: Part) {
    setEditingId(part.id);
    setDraftName(part.name);
  }

  async function saveRename(part: Part) {
    const trimmed = draftName().trim();
    setEditingId(null);
    if (!trimmed || trimmed === part.name) return;
    await LightsStore.setPart(part.id, { name: trimmed });
  }

  async function handleFind(id: string) {
    setFindingId(id);
    await LightsStore.findPart(id);
    window.setTimeout(() => {
      if (findingId() === id) setFindingId(null);
    }, 3000);
  }

  return (
    <div class={`d-card lg-stack ${props.openRgbInstalled ? "" : "lg-dim"}`}>
      <div class="d-sect">
        <b>Light parts</b>
        <span class="d-tiny">{visibleParts().length} visible</span>
      </div>

      <Show
        when={props.parts.length > 0}
        fallback={<div class="d-tiny">No light parts found on this PC yet.</div>}
      >
        <div class="d-list">
          <For each={visibleParts()}>
            {(part) => (
              <div class="lg-part-row">
                <div class="d-grow">
                  <Show
                    when={editingId() === part.id}
                    fallback={
                      <div>
                        <div class="d-small" style={{ "font-weight": "600" }}>
                          {part.name}
                        </div>
                        <div class="d-tiny">
                          {KIND_LABELS[part.kind]}
                          {part.name !== part.default_name ? ` (${part.default_name})` : ""}
                        </div>
                      </div>
                    }
                  >
                    <form
                      class="d-row"
                      onSubmit={(e) => {
                        e.preventDefault();
                        void saveRename(part);
                      }}
                    >
                      <input
                        class="d-input"
                        style={{ "max-width": "240px" }}
                        value={draftName()}
                        maxLength={40}
                        aria-label={`Rename ${part.name}`}
                        onInput={(e) => setDraftName(e.currentTarget.value)}
                        onKeyDown={(e) => {
                          if (e.key === "Escape") setEditingId(null);
                        }}
                      />
                      <button type="submit" class="d-btn sm primary">
                        Save
                      </button>
                      <button
                        type="button"
                        class="d-btn sm ghost"
                        onClick={() => setEditingId(null)}
                      >
                        Cancel
                      </button>
                    </form>
                  </Show>
                </div>

                <div class="d-row">
                  <button
                    type="button"
                    class="d-btn sm ghost"
                    onClick={() => void handleFind(part.id)}
                  >
                    <Sparkles size={13} aria-hidden="true" />
                    {findingId() === part.id ? "Blinking..." : "Find it"}
                  </button>
                  <button
                    type="button"
                    class="d-btn sm ghost"
                    aria-label={`Rename ${part.name}`}
                    onClick={() => startRename(part)}
                  >
                    <Pencil size={13} aria-hidden="true" />
                    Rename
                  </button>
                  <button
                    type="button"
                    class="d-btn sm ghost"
                    aria-label={`Hide ${part.name}`}
                    onClick={() => void LightsStore.setPart(part.id, { hidden: true })}
                  >
                    <EyeOff size={13} aria-hidden="true" />
                    Hide
                  </button>
                </div>
              </div>
            )}
          </For>
        </div>

        <Show when={hiddenParts().length > 0}>
          <div>
            <button
              type="button"
              class="d-btn sm ghost"
              aria-expanded={showHidden()}
              onClick={() => setShowHidden(!showHidden())}
            >
              {showHidden() ? (
                <ChevronDown size={14} aria-hidden="true" />
              ) : (
                <ChevronRight size={14} aria-hidden="true" />
              )}
              Hidden parts ({hiddenParts().length})
            </button>

            <Show when={showHidden()}>
              <div class="d-list" style={{ "margin-top": "8px" }}>
                <For each={hiddenParts()}>
                  {(part) => (
                    <div class="lg-part-row">
                      <div class="d-grow">
                        <div class="d-small">{part.name}</div>
                        <div class="d-tiny">{KIND_LABELS[part.kind]}</div>
                      </div>
                      <button
                        type="button"
                        class="d-btn sm ghost"
                        aria-label={`Show ${part.name}`}
                        onClick={() => void LightsStore.setPart(part.id, { hidden: false })}
                      >
                        <Eye size={13} aria-hidden="true" />
                        Show
                      </button>
                    </div>
                  )}
                </For>
              </div>
            </Show>
          </div>
        </Show>
      </Show>
    </div>
  );
}
