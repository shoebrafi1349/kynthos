import { For, type JSX } from "solid-js";
import type { LightsState } from "../../api/lights/types";
import { LightsStore } from "../../stores/lights";
import { Toggle } from "../../components/Kynthos/Parts";

const SIGNAL_HINTS: Record<string, string> = {
  download_done: "Green flash when a download or install finishes.",
  pc_hot: "Amber warning flash when this PC reaches 85 C or above.",
  stream_joined: "Blue flash when someone joins your stream.",
};

export default function SignalsTab(props: { state: LightsState }): JSX.Element {
  const s = () => props.state;
  const disabled = () => !s().openrgb_installed;

  return (
    <div class={`lg-stack ${disabled() ? "lg-dim" : ""}`}>
      <div class="d-card lg-stack" style={{ gap: "4px" }}>
        <div class="d-sect">
          <b>Light signals</b>
        </div>
        <div class="d-tiny" style={{ "margin-bottom": "4px" }}>
          Slow pulses in the signal colour that hold until you open Kynthos or dismiss them.
        </div>

        <div class="d-list">
          <For each={s().signals}>
            {(sig) => (
              <div class="lg-part-row">
                <div class="d-row d-grow" style={{ gap: "12px" }}>
                  <span
                    class="lg-dot"
                    style={{ background: sig.color }}
                    aria-hidden="true"
                  />
                  <div class="d-grow">
                    <div class="d-small" style={{ "font-weight": "600" }}>
                      {sig.name}
                    </div>
                    <div class="d-tiny">
                      {SIGNAL_HINTS[sig.id] ?? "Flashes your PC lights briefly."}
                    </div>
                  </div>
                </div>

                <div class="d-row" style={{ gap: "8px" }}>
                  <button
                    type="button"
                    class="d-btn sm ghost"
                    disabled={disabled()}
                    onClick={() => void LightsStore.previewSignal(sig.id)}
                  >
                    Preview
                  </button>
                  <Toggle
                    on={sig.enabled}
                    onChange={(enabled) => void LightsStore.setSignal(sig.id, enabled)}
                    disabled={disabled()}
                    label={sig.name}
                  />
                </div>
              </div>
            )}
          </For>
        </div>
      </div>

      <div class="d-card d-row d-between">
        <div class="d-grow">
          <div class="d-title">Screen match</div>
          <div class="d-tiny">
            While you play at this PC, your lights gently follow the main colour on your screen.
          </div>
        </div>
        <Toggle
          on={s().screen_match}
          onChange={(on) => void LightsStore.setScreenMatch(on)}
          disabled={disabled()}
          label="Screen match"
        />
      </div>
    </div>
  );
}
