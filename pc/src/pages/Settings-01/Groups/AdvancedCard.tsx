import { createSignal, onMount, type JSX } from "solid-js";
import { invoke } from "@tauri-apps/api/core";
import type { KynthosDnsConfig } from "../../../bindings";
import { GlobalSettingsApi } from "../../../api/settings/api";
import { showError } from "../../../helpers/error";
import { tapRow } from "../../../helpers/tapRow";

export default function AdvancedCard(props: { onOpenDrawer: (drawer: "dns") => void }): JSX.Element {
  const [dnsConfig, setDnsConfig] = createSignal<KynthosDnsConfig | null>(null);

  onMount(async () => {
    try {
      setDnsConfig(await GlobalSettingsApi.getDnsSettings());
    } catch (e) {
      console.warn("DNS settings:", e);
    }
  });

  const dnsLabel = () => {
    const d = dnsConfig();
    if (!d) return "system";
    return d.system_conf ? "system" : d.primary || "custom";
  };

  async function openLogs() {
    try {
      await invoke("open_logs_directory");
    } catch (error: unknown) {
      await showError(error);
    }
  }

  return (
    <div class="sp-card sp-card-full">
      <div class="sp-card-title">
        <h3>Advanced</h3>
      </div>

      <div class="sp-row sp-tap" {...tapRow(() => props.onOpenDrawer("dns"))}>
        <div>
          DNS
          <small>Custom DNS when a website or service is blocked</small>
        </div>
        <span class="sp-v">{dnsLabel()} ›</span>
      </div>

      <div class="sp-row sp-tap" {...tapRow(() => void openLogs())}>
        <div>
          Logs
          <small>Logs can include file paths and game names. Check them before sharing.</small>
        </div>
        <span class="sp-v">open folder ›</span>
      </div>
    </div>
  );
}
