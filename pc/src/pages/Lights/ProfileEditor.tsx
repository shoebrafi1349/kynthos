import { createMemo, createSignal, For, Show, type JSX } from "solid-js";
import type { EffectInfo, Look, Part, Profile } from "../../api/lights/types";
import {
  DEFAULT_LIGHT_COLOR,
  defaultLook,
  isBuiltInOffProfile,
  normalizeLookForEffect,
  resolvePartLook,
} from "../../api/lights/logic";
import { LightsStore } from "../../stores/lights";
import { Field } from "../../components/Kynthos/Parts";
import ColorPicker from "./ColorPicker";
import ProfilePartSlots from "./ProfilePartSlots";

type ColorTarget = { partId: string; slotIndex: number };

export default function ProfileEditor(props: {
  profile: Profile | null;
  effects: EffectInfo[];
  parts: Part[];
  onClose: () => void;
}): JSX.Element {
  const isNew = () => props.profile === null;
  const initialLook = () =>
    props.profile
      ? (JSON.parse(JSON.stringify(props.profile.look)) as Look)
      : defaultLook(props.effects, props.parts);

  const [name, setName] = createSignal(props.profile?.name ?? "");
  const [look, setLook] = createSignal<Look>(initialLook());
  const [confirmDelete, setConfirmDelete] = createSignal(false);
  const [colorTarget, setColorTarget] = createSignal<ColorTarget | null>(null);
  const [validationError, setValidationError] = createSignal<string | null>(null);
  const [busy, setBusy] = createSignal(false);

  const currentEffect = createMemo(
    () => props.effects.find((e) => e.id === look().effect) ?? props.effects[0],
  );
  const editableParts = createMemo(() => {
    const visible = props.parts.filter((p) => !p.hidden);
    return visible.length > 0 ? visible : props.parts;
  });
  const canDelete = () =>
    props.profile !== null && !isBuiltInOffProfile(props.profile);

  function updatePartLook(partId: string, on: boolean, colors: string[]) {
    const cur = look();
    setLook({
      ...cur,
      parts: { ...cur.parts, [partId]: { colors, on } },
    });
  }

  function handleEffect(effectId: string) {
    const fx = props.effects.find((e) => e.id === effectId);
    if (!fx) return;
    setLook(normalizeLookForEffect(look(), fx, props.parts));
  }

  async function handleSave() {
    const trimmed = name().trim();
    if (!trimmed) {
      setValidationError("Enter a profile name.");
      return;
    }
    setValidationError(null);
    setBusy(true);
    const ok = isNew()
      ? await LightsStore.createProfile(trimmed, look())
      : await LightsStore.updateProfile(props.profile!.id, {
          look: look(),
          name: trimmed,
        });
    setBusy(false);
    if (ok) props.onClose();
  }

  async function handleDuplicate() {
    if (!props.profile) return;
    setBusy(true);
    const ok = await LightsStore.duplicateProfile(props.profile.id);
    setBusy(false);
    if (ok) props.onClose();
  }

  async function handleDelete() {
    if (!props.profile || !canDelete()) return;
    setBusy(true);
    const ok = await LightsStore.deleteProfile(props.profile.id);
    setBusy(false);
    if (ok) props.onClose();
  }

  const targetColor = () => {
    const t = colorTarget();
    if (!t) return DEFAULT_LIGHT_COLOR;
    return resolvePartLook(look(), t.partId).colors[t.slotIndex] ?? DEFAULT_LIGHT_COLOR;
  };

  return (
    <Show
      when={!colorTarget()}
      fallback={
        <ColorPicker
          initialColor={targetColor()}
          title="Pick slot colour"
          previewLook={(hex) => {
            const t = colorTarget();
            if (!t) return null;
            const cur = resolvePartLook(look(), t.partId);
            const colors = [...cur.colors];
            colors[t.slotIndex] = hex;
            return {
              ...look(),
              parts: { ...look().parts, [t.partId]: { colors, on: cur.on } },
            };
          }}
          onCancel={() => setColorTarget(null)}
          onConfirm={(hex) => {
            const t = colorTarget();
            if (!t) return;
            const cur = resolvePartLook(look(), t.partId);
            const nextColors = [...cur.colors];
            nextColors[t.slotIndex] = hex;
            updatePartLook(t.partId, cur.on, nextColors);
            setColorTarget(null);
          }}
        />
      }
    >
      <div class="lg-stack">
        <div class="sp-drawer-header">
          <span class="sp-drawer-title">
            {isNew() ? "New profile" : "Edit profile"}
          </span>
          <button type="button" class="d-btn sm ghost" onClick={props.onClose}>
            Close
          </button>
        </div>

        <Field label="Profile name (max 28 characters)">
          <input
            type="text"
            class="d-input"
            maxLength={28}
            value={name()}
            placeholder="e.g. Movie night"
            onInput={(e) => setName(e.currentTarget.value)}
          />
        </Field>

        <Show when={validationError()}>
          {(msg) => (
            <div class="d-tiny" style={{ color: "var(--d-warn)" }}>
              {msg()}
            </div>
          )}
        </Show>

        <div class="d-field">
          <label>Effect</label>
          <div class="lg-fx-grid">
            <For each={props.effects}>
              {(fx) => (
                <button
                  type="button"
                  class={`lg-fx-btn ${look().effect === fx.id ? "on" : ""}`}
                  aria-pressed={look().effect === fx.id}
                  onClick={() => handleEffect(fx.id)}
                >
                  {fx.name}
                </button>
              )}
            </For>
          </div>
        </div>

        <Show when={(currentEffect()?.styles.length ?? 0) > 0}>
          <div class="d-field">
            <label>Wave style</label>
            <div class="lg-fx-grid">
              <For each={currentEffect()?.styles ?? []}>
                {(style) => (
                  <button
                    type="button"
                    class={`lg-fx-btn ${look().wave_style === style ? "on" : ""}`}
                    onClick={() => setLook({ ...look(), wave_style: style })}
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
            aria-label="Profile brightness"
            value={look().brightness}
            onInput={(e) =>
              setLook({ ...look(), brightness: Number(e.currentTarget.value) })
            }
          />
          <span class="d-mono d-small" style={{ "text-align": "right" }}>
            {look().brightness}%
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
              aria-label="Profile speed"
              value={look().speed}
              onInput={(e) =>
                setLook({ ...look(), speed: Number(e.currentTarget.value) })
              }
            />
            <span class="d-mono d-small" style={{ "text-align": "right" }}>
              {look().speed}%
            </span>
          </div>
        </Show>

        <ProfilePartSlots
          parts={editableParts()}
          look={look()}
          effect={currentEffect()}
          onUpdatePart={updatePartLook}
          onPickSlotColor={(partId, slotIndex) =>
            setColorTarget({ partId, slotIndex })
          }
        />

        <Show when={props.profile && isBuiltInOffProfile(props.profile)}>
          <div class="d-tiny">The built-in Off profile cannot be deleted.</div>
        </Show>

        <Show
          when={!confirmDelete()}
          fallback={
            <div class="d-card lg-stack" style={{ "border-color": "var(--d-neon)" }}>
              <div class="d-small">
                Delete "{name().trim() || props.profile?.name}"? Schedules using it will switch to your default profile.
              </div>
              <div class="d-row">
                <button
                  type="button"
                  class="d-btn sm danger"
                  disabled={busy()}
                  onClick={() => void handleDelete()}
                >
                  Yes, delete
                </button>
                <button
                  type="button"
                  class="d-btn sm ghost"
                  onClick={() => setConfirmDelete(false)}
                >
                  Keep it
                </button>
              </div>
            </div>
          }
        >
          <div class="d-row" style={{ "flex-wrap": "wrap", "margin-top": "4px" }}>
            <button
              type="button"
              class="d-btn primary"
              disabled={busy()}
              onClick={() => void handleSave()}
            >
              Save
            </button>
            <Show when={!isNew()}>
              <button
                type="button"
                class="d-btn ghost"
                disabled={busy()}
                onClick={() => void handleDuplicate()}
              >
                Duplicate
              </button>
            </Show>
            <Show when={canDelete()}>
              <button
                type="button"
                class="d-btn danger"
                disabled={busy()}
                onClick={() => setConfirmDelete(true)}
              >
                Delete
              </button>
            </Show>
          </div>
        </Show>
      </div>
    </Show>
  );
}
