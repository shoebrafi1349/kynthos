import { createSignal, onMount, Show, type JSX } from "solid-js";
import { useToast } from "solid-notifications";
import { Toggle } from "../../components/Kynthos/Parts";
import { SetupStore } from "../../stores/setup";
import { About, type AboutInfo } from "../../api/about/api";
import { Wake } from "../../api/setup/api";
import type { WakeStatus } from "../../api/setup/types";
import { PlainWords } from "../../helpers/plainWords";

export default function ReachPcCard(): JSX.Element {
  const { notify } = useToast();
  const [about, setAbout] = createSignal<AboutInfo | null>(null);
  const [wakeStatus, setWakeStatus] = createSignal<WakeStatus | null>(null);
  const [wakeBusy, setWakeBusy] = createSignal(false);

  async function loadAbout() {
    const r = await About.info();
    if (r.status === "ok") {
      setAbout(r.data);
    }
  }

  async function loadWake() {
    const r = await Wake.status();
    if (r.status === "ok") {
      setWakeStatus(r.data);
    }
  }

  onMount(() => {
    void loadAbout();
    void loadWake();
    void SetupStore.refreshLan();
  });

  async function toggleLan(enabled: boolean) {
    const ok = await SetupStore.setLanMode(enabled);
    if (!ok) {
      notify(PlainWords.devices.wifiFailed, { type: "error" });
    }
  }

  async function turnOnWake() {
    setWakeBusy(true);
    try {
      const r = await Wake.enable();
      if (r.status === "ok") {
        setWakeStatus(r.data);
        notify(
          r.data.state === "on"
            ? PlainWords.devices.wakeDone
            : PlainWords.devices.wakeFailed,
          { type: r.data.state === "on" ? "success" : "error" },
        );
        return;
      }
      if (r.error.code === "cancelled") {
        notify(PlainWords.devices.wakeNo, { type: "info" });
        return;
      }
      notify(
        r.error.message?.trim() || PlainWords.devices.wakeFailed,
        { type: "error" },
      );
    } finally {
      setWakeBusy(false);
    }
  }

  const lanEnabled = () => SetupStore.lan()?.enabled ?? false;

  const wakeLine = () => {
    const s = wakeStatus()?.state;
    if (s === "on") return PlainWords.devices.wakeOn;
    if (s === "off") return PlainWords.devices.wakeOff;
    if (s === "unsupported") return PlainWords.devices.wakeCannot;
    return PlainWords.devices.wakeChecking;
  };

  return (
    <div class="d-card dev-card">
      <div class="dev-card-h">
        <h3>How they reach this PC</h3>
      </div>

      <div class="dev-row">
        <div class="dev-row-main">
          <div class="dev-row-label">Home Wi-Fi</div>
          <small class="dev-row-sub">Direct on your home network</small>
          <Show when={lanEnabled() && SetupStore.lan()?.firewallOk === false}>
            <small class="dev-row-sub" style={{ color: "var(--d-warn)" }}>
              {PlainWords.devices.wifiFirewall}
            </small>
          </Show>
        </div>
        <div class="dev-row-val">
          <span class={`dev-pill ${lanEnabled() ? "ok" : ""}`}>
            {lanEnabled() ? "on" : "off"}
          </span>
          <Toggle
            on={lanEnabled()}
            disabled={SetupStore.lan() === null}
            onChange={(on) => void toggleLan(on)}
            label="Home Wi-Fi"
          />
        </div>
      </div>

      <div class="dev-row">
        <div class="dev-row-main">
          <div class="dev-row-label">Away connection</div>
          <small class="dev-row-sub">Your own phone away from home</small>
        </div>
        <div class="dev-row-val">
          <Show
            when={about()?.tailscaleIp}
            fallback={<span class="dev-pill">not connected</span>}
          >
            {(ip) => <span class="d-mono">{ip()}</span>}
          </Show>
        </div>
      </div>

      <div class="dev-row">
        <div class="dev-row-main">
          <div class="dev-row-label">Wake this PC from the TV</div>
          <small class="dev-row-sub">{wakeLine()}</small>
        </div>
        <div class="dev-row-val">
          <span class={`dev-pill ${wakeStatus()?.state === "on" ? "ok" : ""}`}>
            {wakeStatus()?.state === "on" ? "on" : "off"}
          </span>
          <Toggle
            on={wakeStatus()?.state === "on"}
            disabled={wakeBusy() || wakeStatus()?.state === "unsupported"}
            onChange={(on) => {
              if (on && wakeStatus()?.state === "off") {
                void turnOnWake();
              }
            }}
            label="Wake this PC from the TV"
          />
        </div>
      </div>
    </div>
  );
}
