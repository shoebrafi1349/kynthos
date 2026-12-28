import { For, Show, type JSX } from "solid-js";
import type { EffectInfo, Profile } from "../../api/lights/types";
import { profileSwatches } from "../../api/lights/logic";

export default function ProfileCard(props: {
  profile: Profile;
  effects: EffectInfo[];
  isActive: boolean;
  isDefault: boolean;
  disabled: boolean;
  onApply: () => void;
  onEdit: () => void;
  onSetDefault: () => void;
}): JSX.Element {
  const swatches = () => profileSwatches(props.profile);
  const effectName = () =>
    props.effects.find((e) => e.id === props.profile.look.effect)?.name ??
    props.profile.look.effect;

  const barBackground = () => {
    const sw = swatches();
    if (sw.length === 0) return "var(--d-surface-3)";
    if (sw.length === 1) return sw[0];
    return `linear-gradient(90deg, ${sw.join(", ")})`;
  };

  return (
    <div class={`d-card lg-prof-card ${props.isActive ? "on" : ""}`}>
      <div class="lg-prof-bar" style={{ background: barBackground() }} />

      <div class="d-row d-between" style={{ "align-items": "flex-start" }}>
        <div class="d-grow">
          <div class="d-title">{props.profile.name}</div>
          <div class="d-tiny">
            {effectName()}, {props.profile.look.brightness}% brightness
          </div>
        </div>
        <div class="d-row" style={{ gap: "4px" }}>
          <Show when={props.isDefault}>
            <span class="d-chip ok">Default</span>
          </Show>
          <Show when={props.profile.built_in}>
            <span class="d-chip ghost">Built-in</span>
          </Show>
        </div>
      </div>

      <Show when={swatches().length > 0}>
        <div class="lg-swatches">
          <For each={swatches().slice(0, 5)}>
            {(color) => (
              <span class="lg-dot" style={{ background: color }} title={color} />
            )}
          </For>
        </div>
      </Show>

      <div class="d-row" style={{ "flex-wrap": "wrap" }}>
        <button
          type="button"
          class={`d-btn sm ${props.isActive ? "primary" : ""}`}
          disabled={props.disabled}
          onClick={props.onApply}
        >
          {props.isActive ? "Active" : "Apply"}
        </button>
        <button
          type="button"
          class="d-btn sm ghost"
          onClick={props.onEdit}
        >
          Edit
        </button>
        <Show when={!props.isDefault}>
          <button
            type="button"
            class="d-btn sm ghost"
            onClick={props.onSetDefault}
          >
            Set default
          </button>
        </Show>
      </div>
    </div>
  );
}
