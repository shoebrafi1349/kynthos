import { createSignal, For, Show, type JSX } from "solid-js";
import { Plus } from "lucide-solid";
import type { LightsState, Profile } from "../../api/lights/types";
import { LightsStore } from "../../stores/lights";
import { Drawer } from "../../components/Kynthos/Parts";
import ProfileCard from "./ProfileCard";
import ProfileEditor from "./ProfileEditor";

export default function ProfilesTab(props: { state: LightsState }): JSX.Element {
  const [editing, setEditing] = createSignal<{ open: boolean; profile: Profile | null }>({
    open: false,
    profile: null,
  });

  const s = () => props.state;
  const disabled = () => !s().openrgb_installed;

  const isProfileActive = (p: Profile) =>
    s().on &&
    s().now !== null &&
    JSON.stringify(s().now) === JSON.stringify(p.look);

  return (
    <div class="lg-stack">
      <div class="d-card d-row d-between" style={{ "flex-wrap": "wrap" }}>
        <div class="d-row" style={{ "flex-wrap": "wrap" }}>
          <span class="d-small">{s().profiles.length} saved profiles</span>
          <label class="d-row d-tiny" style={{ gap: "6px" }}>
            <span>Default when idle:</span>
            <select
              class="d-input"
              style={{ height: "30px", width: "auto" }}
              aria-label="Default profile"
              value={s().default_profile_id}
              onChange={(e) => void LightsStore.setDefaultProfile(e.currentTarget.value)}
            >
              <For each={s().profiles}>
                {(prof) => <option value={prof.id}>{prof.name}</option>}
              </For>
            </select>
          </label>
        </div>
        <button
          type="button"
          class="d-btn primary sm"
          onClick={() => setEditing({ open: true, profile: null })}
        >
          <Plus size={14} aria-hidden="true" />
          New profile
        </button>
      </div>

      <div class={`lg-prof-grid ${disabled() ? "lg-dim" : ""}`}>
        <For each={s().profiles}>
          {(prof) => (
            <ProfileCard
              profile={prof}
              effects={s().effects}
              isActive={isProfileActive(prof)}
              isDefault={s().default_profile_id === prof.id}
              disabled={disabled()}
              onApply={() => void LightsStore.applyProfile(prof.id)}
              onEdit={() => setEditing({ open: true, profile: prof })}
              onSetDefault={() => void LightsStore.setDefaultProfile(prof.id)}
            />
          )}
        </For>
      </div>

      <Show when={editing().open}>
        <Drawer
          label={editing().profile ? "Edit profile" : "New profile"}
          width="520px"
          onClose={() => setEditing({ open: false, profile: null })}
        >
          <ProfileEditor
            profile={editing().profile}
            effects={s().effects}
            parts={s().parts}
            onClose={() => setEditing({ open: false, profile: null })}
          />
        </Drawer>
      </Show>
    </div>
  );
}
