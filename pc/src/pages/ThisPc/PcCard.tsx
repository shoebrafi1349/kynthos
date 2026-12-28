import { createSignal, onMount, Show, type JSX } from "solid-js";
import { KynthosStore } from "../../stores/kynthos";
import { Apollo } from "../../api/apollo/api";
import { PcExtraStore } from "../../stores/pcExtra";
import { memoryText, upSince } from "../../helpers/upSince";

const HOT_TEMP = 85;

export default function PcCard(): JSX.Element {
  const [computerName, setComputerName] = createSignal("This PC");

  onMount(async () => {
    try {
      const res = await Apollo.status();
      if (res.status === "ok" && res.data.host_name) {
        setComputerName(res.data.host_name);
      }
    } catch {
      // Keep fallback name if status cannot be read.
    }
  });

  const pc = () => KynthosStore.pc();
  const cpu = () => pc()?.cpu_celsius;
  const gpu = () => pc()?.gpu_celsius;
  const battery = () => pc()?.battery_percent;
  const pluggedIn = () => pc()?.plugged_in;

  const runningGame = () => KynthosStore.session()?.session?.app_name;
  const isRunning = () => !!runningGame();
  const statusText = () => (runningGame() ? `running ${runningGame()}` : "ready");

  const cpuHot = () => cpu() != null && cpu()! >= HOT_TEMP;
  const gpuHot = () => gpu() != null && gpu()! >= HOT_TEMP;

  const cpuDisplay = () => (cpu() != null ? `${Math.round(cpu()!)}°` : "-");
  const gpuDisplay = () => (gpu() != null ? `${Math.round(gpu()!)}°` : "-");
  const batteryDisplay = () => (battery() != null ? `${battery()!}%` : "-");

  const batterySub = () => {
    if (pluggedIn() === true) return "battery, plugged in";
    if (pluggedIn() === false) return "on battery";
    return "battery";
  };

  const extra = () => PcExtraStore.pcExtra();
  const powerText = () => {
    if (pluggedIn() == null) return null;
    const state = pluggedIn() ? "Plugged in" : "On battery";
    return battery() != null ? `${state}, ${battery()}%` : state;
  };

  return (
    <div class="d-card tpc-card">
      <div class="tpc-card-h">
        <span class="d-title">{computerName()}</span>
        <span class={`tpc-status ${isRunning() ? "running" : ""}`}>
          {statusText()}
        </span>
      </div>

      <div class="tpc-gauges">
        <div class={`tpc-gauge ${cpuHot() ? "tpc-hot" : ""}`}>
          <b>{cpuDisplay()}</b>
          <small>CPU</small>
        </div>
        <div class={`tpc-gauge ${gpuHot() ? "tpc-hot" : ""}`}>
          <b>{gpuDisplay()}</b>
          <small>GPU</small>
        </div>
        {/* A desktop PC has no battery, so it gets no empty tile for one. */}
        <Show when={battery() != null}>
          <div class="tpc-gauge">
            <b>{batteryDisplay()}</b>
            <small>{batterySub()}</small>
          </div>
        </Show>
      </div>

      <Show when={extra()}>
        {(e) => (
          <>
            <div class="tpc-row">
              <div>Memory</div>
              <div class="tpc-v">{memoryText(e().memory_used_bytes, e().memory_total_bytes)}</div>
            </div>
            <div class="tpc-row">
              <div>Up since</div>
              <div class="tpc-v">{upSince(e().boot_unix)}</div>
            </div>
          </>
        )}
      </Show>
      <Show when={powerText()}>
        <div class="tpc-row">
          <div>Power</div>
          <div class="tpc-v">{powerText()}</div>
        </div>
      </Show>
    </div>
  );
}
