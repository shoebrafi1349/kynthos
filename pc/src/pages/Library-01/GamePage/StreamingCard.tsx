import { Show } from "solid-js";
import { Seg, Toggle } from "../../../components/Kynthos/Parts";
import type { createGameActions } from "./useGameActions";

const BOOSTS = [100, 130, 150].map((v) => ({ label: `${v}%`, value: v }));

/**
 * Streaming this game card: Sharper picture seg (100% 130% 150%),
 * Stream quality profile select, Quit when the stream ends toggle.
 */
export default function StreamingCard(props: { actions: ReturnType<typeof createGameActions> }) {
  const a = () => props.actions;
  return (
    <Show when={a().row()}>
      {(r) => (
        <div class="d-card gp-card">
          <div class="gp-card-head">
            <h3>Streaming this game</h3>
          </div>
          <div class="gp-row">
            <div>Sharper picture</div>
            <Seg
              value={r().resolution_boost}
              options={BOOSTS}
              onChange={(v) => void a().saveRow({ resolution_boost: v })}
            />
          </div>
          <div class="gp-row">
            <div>Stream quality</div>
            <select
              class="d-input gp-select"
              aria-label="Stream quality"
              value={a().streamProfile() ?? ""}
              onChange={(e) => {
                const v = e.currentTarget.value;
                void a().setStreamProfile(v === "" ? null : v);
              }}
            >
              <option value="">Phone decides</option>
              <option value="very_good">Very good</option>
              <option value="good">Good</option>
              <option value="ok">OK</option>
              <option value="poor">Poor</option>
              <option value="very_poor">Very poor</option>
            </select>
          </div>
          <div class="gp-row">
            <div>Quit when the stream ends</div>
            <Toggle
              on={r().quit_on_disconnect}
              onChange={(v) => void a().saveRow({ quit_on_disconnect: v })}
              label="Quit when the stream ends"
            />
          </div>
        </div>
      )}
    </Show>
  );
}
