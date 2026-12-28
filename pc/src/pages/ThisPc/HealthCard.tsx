import { createSignal, onMount, Show, type JSX } from "solid-js";
import { HealthStore } from "../../stores/health";
import { Apollo, type ApolloStatus } from "../../api/apollo/api";
import { TravelMode, type TravelModeState } from "../../api/travel/api";
import { Setup } from "../../api/setup/api";
import RepairModal from "./RepairModal";

export default function HealthCard(): JSX.Element {
  const [apolloStatus, setApolloStatus] = createSignal<ApolloStatus | null>(null);
  const [travelState, setTravelState] = createSignal<TravelModeState | null>(null);
  const [travelBusy, setTravelBusy] = createSignal(false);
  const [encoderName, setEncoderName] = createSignal("");

  onMount(async () => {
    void HealthStore.init();
    void HealthStore.refresh();

    try {
      const gRes = await Setup.runCheck();
      if (gRes.status === "ok") {
        setEncoderName(gRes.data.gpu.encoderName ?? "");
      }
    } catch {
      // The label falls back to a generic "Video encoder".
    }

    try {
      const aRes = await Apollo.status();
      if (aRes.status === "ok") {
        setApolloStatus(aRes.data);
      }
    } catch {
      // Ignore if host is not ready yet.
    }

    await loadTravel();
  });

  async function loadTravel() {
    try {
      const tRes = await TravelMode.get();
      if (tRes.status === "ok") {
        setTravelState(tRes.data);
      }
    } catch {
      // Ignore load error.
    }
  }

  async function toggleTravel() {
    const current = travelState();
    if (!current || travelBusy()) return;
    setTravelBusy(true);
    try {
      const res = await TravelMode.set(!current.enabled);
      if (res.status === "ok") {
        setTravelState(res.data);
      } else {
        await loadTravel();
      }
    } catch {
      await loadTravel();
    } finally {
      setTravelBusy(false);
    }
  }

  const travelEnabled = () => travelState()?.enabled === true;

  const report = () => HealthStore.report();
  const needsRepair = () => HealthStore.tone() !== "ok" || HealthStore.canFix();

  const hostKind = () => apolloStatus()?.host_label || "Streaming host";
  const hostVer = () => report()?.engineVersion || "";
  const hostReachable = () => apolloStatus()?.reachable ?? false;

  const streamingHostText = () => {
    const ver = hostVer();
    const onlineText = hostReachable() ? "online" : "offline";
    return ver ? `${hostKind()} ${ver}, ${onlineText}` : `${hostKind()}, ${onlineText}`;
  };

  const streamingHostOk = () => {
    const item = report()?.items.find((i) => i.id === "engine");
    return hostReachable() && item?.status !== "bad";
  };

  const graphicsItem = () => report()?.items.find((i) => i.id === "graphics");
  const encoderOk = () => graphicsItem()?.status === "ok";
  const encoderText = () =>
    encoderOk() ? `${encoderName() || "Video encoder"} ready` : graphicsItem()?.detail || "check needed";

  const firewallItem = () => report()?.items.find((i) => i.id === "firewall");
  const firewallOk = () => firewallItem()?.status === "ok";
  const firewallText = () => (firewallOk() ? "open" : "blocked");

  return (
    <div class="d-card tpc-card">
      <div class="tpc-card-h">
        <span class="d-title">Health</span>
        <Show when={needsRepair()}>
          <button
            type="button"
            class="tpc-repair-btn"
            onClick={() => void HealthStore.startFix()}
          >
            Repair
          </button>
        </Show>
      </div>

      <div class="tpc-row">
        <div>Streaming host</div>
        <div class="tpc-v">
          <span class={`d-chip ${streamingHostOk() ? "ok" : "warn"}`}>
            {streamingHostText()}
          </span>
        </div>
      </div>

      <div class="tpc-row">
        <div>Encoder</div>
        <div class="tpc-v">
          <span class={`d-chip ${encoderOk() ? "ok" : "warn"}`}>
            {encoderText()}
          </span>
        </div>
      </div>

      <div class="tpc-row">
        <div>Firewall and ports</div>
        <div class="tpc-v">
          <span class={`d-chip ${firewallOk() ? "ok" : "warn"}`}>
            {firewallText()}
          </span>
        </div>
      </div>

      <div class="tpc-row">
        <div>Host updates</div>
        <div class="tpc-v tpc-muted">off until tested</div>
      </div>

      <div class="tpc-row">
        <div>
          Travel mode
          <small class="tpc-sub">hotspot or hotel Wi-Fi</small>
        </div>
        <div class="tpc-v">
          <button
            type="button"
            role="switch"
            aria-checked={travelEnabled()}
            aria-label="Travel mode"
            class={`d-toggle ${travelEnabled() ? "on" : ""}`}
            disabled={travelBusy()}
            onClick={() => void toggleTravel()}
          />
        </div>
      </div>

      <Show when={HealthStore.fixOpen()}>
        <RepairModal />
      </Show>
    </div>
  );
}
