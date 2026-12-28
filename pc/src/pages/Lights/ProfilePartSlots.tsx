import { For, Show, type JSX } from "solid-js";
import { Plus, Trash2 } from "lucide-solid";
import type { EffectInfo, Look, Part } from "../../api/lights/types";
import {
  DEFAULT_LIGHT_COLOR,
  effectSlots,
  normalizeColorsForEffect,
  resolvePartLook,
} from "../../api/lights/logic";
import { Toggle } from "../../components/Kynthos/Parts";
import { oppositeColour } from "./colourMath";

export default function ProfilePartSlots(props: {
  parts: Part[];
  look: Look;
  effect: EffectInfo | undefined;
  onUpdatePart: (partId: string, on: boolean, colors: string[]) => void;
  onPickSlotColor: (partId: string, slotIndex: number) => void;
}): JSX.Element {
  const slots = () => effectSlots(props.effect);

  function handleAddColor(partId: string, colors: string[], on: boolean) {
    if (colors.length >= slots().max) return;
    const nextColor = colors[0] ? oppositeColour(colors[0]) : DEFAULT_LIGHT_COLOR;
    props.onUpdatePart(partId, on, [...colors, nextColor]);
  }

  function handleRemoveColor(
    partId: string,
    colors: string[],
    on: boolean,
    index: number,
  ) {
    if (colors.length <= slots().min) return;
    props.onUpdatePart(
      partId,
      on,
      colors.filter((_, idx) => idx !== index),
    );
  }

  return (
    <div class="d-field">
      <label>Parts and colours</label>
      <div class="lg-stack" style={{ gap: "8px" }}>
        <For each={props.parts}>
          {(part) => {
            const pl = () => resolvePartLook(props.look, part.id);
            const colors = () => normalizeColorsForEffect(pl().colors, props.effect);
            return (
              <div class="d-card lg-stack" style={{ gap: "8px", padding: "10px 12px" }}>
                <div class="d-row d-between">
                  <span class="d-small" style={{ "font-weight": "600" }}>
                    {part.name}
                  </span>
                  <Toggle
                    on={pl().on}
                    onChange={(on) => props.onUpdatePart(part.id, on, colors())}
                    label={`Enable ${part.name}`}
                  />
                </div>
                <Show when={pl().on && slots().max > 0}>
                  <div class="d-row" style={{ "flex-wrap": "wrap", gap: "6px" }}>
                    <For each={colors()}>
                      {(hex, idx) => (
                        <div class="d-row" style={{ gap: "3px" }}>
                          <button
                            type="button"
                            class="d-btn sm ghost"
                            onClick={() => props.onPickSlotColor(part.id, idx())}
                          >
                            <span class="lg-dot" style={{ background: hex }} />
                            <span class="d-mono">{hex}</span>
                          </button>
                          <Show when={colors().length > slots().min}>
                            <button
                              type="button"
                              class="d-btn sm ghost"
                              aria-label={`Remove colour ${idx() + 1}`}
                              onClick={() =>
                                handleRemoveColor(part.id, colors(), pl().on, idx())
                              }
                            >
                              <Trash2 size={12} aria-hidden="true" />
                            </button>
                          </Show>
                        </div>
                      )}
                    </For>
                    <Show when={colors().length < slots().max}>
                      <button
                        type="button"
                        class="d-btn sm ghost"
                        onClick={() => handleAddColor(part.id, colors(), pl().on)}
                      >
                        <Plus size={12} aria-hidden="true" />
                        Add colour
                      </button>
                    </Show>
                  </div>
                </Show>
                <Show when={pl().on && slots().max === 0}>
                  <div class="d-tiny">This effect picks its own colours.</div>
                </Show>
              </div>
            );
          }}
        </For>
      </div>
    </div>
  );
}
