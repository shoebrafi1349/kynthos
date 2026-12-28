import { createMemo, createSignal, For, Show, type JSX } from "solid-js";
import { Plus, X } from "lucide-solid";
import type { LightsState, Look } from "../../api/lights/types";
import {
  DEFAULT_LIGHT_COLOR,
  defaultLook,
  effectSlots,
  formatSignalBanner,
  normalizeColorsForEffect,
  normalizeLookForEffect,
  resolvePartLook,
} from "../../api/lights/logic";
import { LightsStore } from "../../stores/lights";
import { Toggle } from "../../components/Kynthos/Parts";
import ColorPicker from "./ColorPicker";
import PartsList from "./PartsList";
import { oppositeColour } from "./colourMath";

/** One plain sentence on how several colours play in each effect. */
const COLOUR_RULES: Record<string, string> = {
  breathe: "Several colours sit in even bands and the whole strip breathes together.",
  dazzle: "Colours sparkle across the strip.",
  double_flash: "Several colours sit in even bands and the whole strip double-flashes together.",
  flash: "Several colours sit in even bands and the whole strip flashes together.",
  gradient: "Colours blend into each other along the strip.",
  colour_shift: "The whole strip fades from one colour to the next.",
  still: "Several colours alternate LED by LED.",
};

export default function NowTab(props: { state: LightsState }): JSX.Element {
  const s = () => props.state;
  const disabled = () => !s().openrgb_installed;

  function isBlankOffLook(look: Look): boolean {
    const parts = Object.values(look.parts);
    if (parts.length === 0) return look.brightness === 0;
    return parts.every((p) => !p.on && p.colors.length === 0);
  }

  const editableLook = createMemo<Look>(() => {
    const now = s().now;
    if (now && (s().on || !isBlankOffLook(now))) return now;
    const manual = s().manual;
    if (manual && (s().on || !isBlankOffLook(manual))) return manual;
    const def = s().profiles.find((p) => p.id === s().default_profile_id);
    return def?.look ?? defaultLook(s().effects, s().parts);
  });

  const currentEffect = createMemo(() => {
    const id = editableLook().effect;
    return s().effects.find((e) => e.id === id) ?? s().effects[0];
  });

  const visibleParts = createMemo(() => s().parts.filter((p) => !p.hidden));
  const signalBanner = createMemo(() => formatSignalBanner(s().active_signal));

  const activeSwatches = createMemo(() => {
    const look = s().now;
    if (!s().on || !look) return [];
    const seen = new Set<string>();
    const out: string[] = [];
    for (const part of visibleParts()) {
      const pl = resolvePartLook(look, part.id);
      if (!pl.on) continue;
      for (const c of pl.colors) {
        if (!seen.has(c)) {
          seen.add(c);
          out.push(c);
        }
      }
    }
    return out.slice(0, 8);
  });

  function applyLook(next: Look): Promise<boolean> {
    return LightsStore.set({ look: next });
  }

  // Colours: one list shared by every lit part, shown as chips (like the phone's Now tab).
  const [pickIndex, setPickIndex] = createSignal<number | null>(null);
  const [pendingColours, setPendingColours] = createSignal<string[] | null>(null);
  const activePick = createMemo(() => {
    const idx = pickIndex();
    return idx === null ? null : { index: idx };
  });
  const slots = createMemo(() => effectSlots(currentEffect()));
  const slotColours = createMemo(() => {
    const look = editableLook();
    const partLooks = visibleParts().map((p) => resolvePartLook(look, p.id));
    const lit =
      partLooks.find((pl) => pl.on && pl.colors.length > 0) ??
      partLooks.find((pl) => pl.on) ??
      partLooks.find((pl) => pl.colors.length > 0) ??
      Object.values(look.parts).find((pl) => pl.colors.length > 0) ??
      Object.values(look.parts)[0];
    return normalizeColorsForEffect(lit?.colors ?? [], currentEffect());
  });
  const displayedColours = createMemo(() => pendingColours() ?? slotColours());

  /** The current look with `colors` on every part that has a colour list. */
  function lookWithColours(colors: string[]): Look {
    const base = editableLook();
    const ids = Object.keys(base.parts).length > 0 ? Object.keys(base.parts) : s().parts.map((p) => p.id);
    const anyLit = ids.some((id) => resolvePartLook(base, id).on);
    const brightness =
      (!anyLit || !s().on) && base.brightness <= 0 ? 80 : base.brightness;
    const parts = Object.fromEntries(
      ids.map((id) => [
        id,
        { colors: [...colors], on: anyLit ? resolvePartLook(base, id).on : true },
      ]),
    );
    return { ...base, brightness, parts };
  }

  function replaceColour(index: number, hex: string): string[] {
    return displayedColours().map((c, i) => (i === index ? hex : c));
  }

  function openPicker(index: number) {
    if (pickIndex() === index) {
      setPendingColours(null);
      setPickIndex(null);
      return;
    }
    const switchingPicker = pickIndex() !== null;
    setPendingColours(null);
    setPickIndex(index);
    if (!s().on || switchingPicker) {
      LightsStore.previewLook(lookWithColours(slotColours()));
    }
  }

  function addColour() {
    const current = displayedColours();
    if (current.length >= slots().max) return;
    const first = current[0];
    const nextColor = first ? oppositeColour(first) : DEFAULT_LIGHT_COLOR;
    const colors = [...current, nextColor];
    setPendingColours(colors);
    setPickIndex(colors.length - 1);
    LightsStore.previewLook(lookWithColours(colors));
  }

  function removeColour(index: number) {
    const current = displayedColours();
    if (current.length <= Math.max(slots().min, 1)) return;
    const nextColors = current.filter((_, i) => i !== index);
    setPendingColours(null);
    setPickIndex(null);
    void applyLook(lookWithColours(nextColors));
  }

  function handleEffectPick(effectId: string) {
    const fx = s().effects.find((e) => e.id === effectId);
    if (!fx) return;
    setPendingColours(null);
    setPickIndex(null);
    void applyLook(normalizeLookForEffect(editableLook(), fx, s().parts));
  }

  function handleWaveStyle(style: string) {
    applyLook({ ...editableLook(), wave_style: style });
  }

  function handleBrightness(val: number) {
    applyLook({ ...editableLook(), brightness: val });
  }

  function handleSpeed(val: number) {
    applyLook({ ...editableLook(), speed: val });
  }

  function handleTogglePart(partId: string) {
    const base = editableLook();
    const current = resolvePartLook(base, partId);
    const nextParts = {
      ...base.parts,
      [partId]: { colors: [...current.colors], on: !current.on },
    };
    applyLook({ ...base, parts: nextParts });
  }

  const headline = () => {
    if (!s().openrgb_installed) return "OpenRGB needed";
    if (!s().on) return "Lights are off";
    return currentEffect()?.name ?? "Lights are on";
  };

  return (
    <div class="lg-stack">
      <Show when={signalBanner()}>
        {(banner) => (
          <div
            class="d-card d-row d-between lg-signal-banner"
            role="status"
            style={{ "--lg-signal": banner().color }}
          >
            <div class="d-row d-grow" style={{ gap: "12px" }}>
              <span
                class="lg-signal-swatch"
                style={{ background: banner().color }}
                aria-hidden="true"
              />
              <div class="d-grow">
                <div class="d-title">{banner().name}</div>
                <div class="d-tiny">
                  Since {banner().since}. Your lights pulse slowly until you look.
                </div>
              </div>
            </div>
            <button
              type="button"
              class="d-btn sm ghost"
              onClick={() => void LightsStore.dismissSignal()}
            >
              Dismiss
            </button>
          </div>
        )}
      </Show>

      <div class={`d-card lg-stack ${disabled() ? "lg-dim" : ""}`}>
        <div class="d-row d-between">
          <div class="d-grow">
            <div class="d-title">{headline()}</div>
            {/* When off, the PC sends the headline again as its reason: say it once. */}
            <Show when={s().source_label !== headline()}>
              <div class="d-tiny">{s().source_label || "Ready"}</div>
            </Show>
          </div>
          <div class="d-row">
            <Show when={s().manual !== null}>
              <button
                type="button"
                class="d-btn sm ghost"
                onClick={() => void LightsStore.resume()}
              >
                Use schedule
              </button>
            </Show>
            <Toggle
              on={s().on}
              onChange={(on) => void LightsStore.set({ on })}
              disabled={disabled()}
              label="Master lights switch"
            />
          </div>
        </div>

        <Show when={activeSwatches().length > 0}>
          <div class="lg-swatches" aria-label="Active colours">
            <For each={activeSwatches()}>
              {(color) => (
                <span class="lg-dot" style={{ background: color }} title={color} />
              )}
            </For>
          </div>
        </Show>
      </div>

      <div class={`d-card lg-stack ${disabled() ? "lg-dim" : ""}`}>
        <div class="d-sect">
          <b>Quick controls</b>
        </div>

        <div class="d-field">
          <label>Effect</label>
          <div class="lg-fx-grid" role="group" aria-label="Light effect">
            <For each={s().effects}>
              {(fx) => (
                <button
                  type="button"
                  class={`lg-fx-btn ${editableLook().effect === fx.id ? "on" : ""}`}
                  aria-pressed={editableLook().effect === fx.id}
                  onClick={() => handleEffectPick(fx.id)}
                >
                  {fx.name}
                </button>
              )}
            </For>
          </div>
        </div>

        <Show when={slots().max > 0}>
          <div class="d-field">
            <label>Colours</label>
            <div class="lg-chip-row">
              <For each={displayedColours()}>
                {(hex, i) => (
                  <div class={`lg-colour-chip ${pickIndex() === i() ? "sel" : ""}`}>
                    <button
                      type="button"
                      class="lg-colour-main"
                      aria-label={`Change colour ${i() + 1}`}
                      onClick={() => openPicker(i())}
                    >
                      <span class="lg-dot" style={{ background: hex }} />
                      <span class="d-mono d-small">{hex}</span>
                    </button>
                    <Show when={displayedColours().length > Math.max(slots().min, 1)}>
                      <button
                        type="button"
                        class="lg-colour-rm"
                        aria-label={`Remove colour ${i() + 1}`}
                        onClick={() => removeColour(i())}
                      >
                        <X size={12} aria-hidden="true" />
                      </button>
                    </Show>
                  </div>
                )}
              </For>
              <Show when={displayedColours().length < slots().max}>
                <button type="button" class="d-btn sm ghost" onClick={addColour}>
                  <Plus size={12} aria-hidden="true" /> Add colour
                </button>
              </Show>
            </div>
            <Show when={activePick()} keyed>
              {({ index }) => (
                <ColorPicker
                  inline
                  keepPreviewOnConfirm
                  initialColor={displayedColours()[index] ?? DEFAULT_LIGHT_COLOR}
                  previewLook={(hex) => lookWithColours(replaceColour(index, hex))}
                  onCancel={() => {
                    setPendingColours(null);
                    setPickIndex(null);
                  }}
                  onConfirm={(hex) => {
                    const pending = pendingColours();
                    const next = lookWithColours(replaceColour(index, hex));
                    setPickIndex(null);
                    void applyLook(next).finally(() => {
                      if (pendingColours() === pending) {
                        setPendingColours(null);
                      }
                    });
                  }}
                />
              )}
            </Show>
            <Show when={COLOUR_RULES[currentEffect()?.id ?? ""]}>
              {(rule) => <div class="d-tiny">{rule()}</div>}
            </Show>
          </div>
        </Show>

        <Show when={(currentEffect()?.styles.length ?? 0) > 0}>
          <div class="d-field">
            <label>Wave style</label>
            <div class="lg-fx-grid" role="group" aria-label="Wave style">
              <For each={currentEffect()?.styles ?? []}>
                {(style) => (
                  <button
                    type="button"
                    class={`lg-fx-btn ${editableLook().wave_style === style ? "on" : ""}`}
                    aria-pressed={editableLook().wave_style === style}
                    onClick={() => handleWaveStyle(style)}
                  >
                    {style}
                  </button>
                )}
              </For>
            </div>
          </div>
        </Show>

        <div class="lg-slider-row">
          <span class="d-small">Brightness</span>
          <input
            type="range"
            min="0"
            max="100"
            class="lg-range"
            aria-label="Brightness"
            value={editableLook().brightness}
            onChange={(e) => handleBrightness(Number(e.currentTarget.value))}
          />
          <span class="d-mono d-small" style={{ "text-align": "right" }}>
            {editableLook().brightness}%
          </span>
        </div>

        <Show when={currentEffect()?.has_speed}>
          <div class="lg-slider-row">
            <span class="d-small">Speed</span>
            <input
              type="range"
              min="0"
              max="100"
              class="lg-range"
              aria-label="Speed"
              value={editableLook().speed}
              onChange={(e) => handleSpeed(Number(e.currentTarget.value))}
            />
            <span class="d-mono d-small" style={{ "text-align": "right" }}>
              {editableLook().speed}%
            </span>
          </div>
        </Show>

        <Show when={visibleParts().length > 0}>
          <div class="d-field">
            <label>Quick part switches</label>
            <div class="lg-parts-chips">
              <For each={visibleParts()}>
                {(part) => {
                  const pl = () => resolvePartLook(editableLook(), part.id);
                  const dotColor = () =>
                    pl().on && pl().colors[0] ? pl().colors[0] : "var(--d-surface-3)";
                  return (
                    <button
                      type="button"
                      class={`lg-part-chip ${pl().on ? "on" : ""}`}
                      aria-pressed={pl().on}
                      onClick={() => handleTogglePart(part.id)}
                    >
                      <div>
                        <div class="d-small" style={{ "font-weight": "600" }}>
                          {part.name}
                        </div>
                        <div class="d-tiny">{!pl().on ? "Off" : s().on ? "Lit" : "Lights up when on"}</div>
                      </div>
                      <span class="lg-dot" style={{ background: dotColor() }} />
                    </button>
                  );
                }}
              </For>
            </div>
          </div>
        </Show>
      </div>

      <PartsList parts={s().parts} openRgbInstalled={s().openrgb_installed} />
    </div>
  );
}
