import { createSignal, onMount, Show } from "solid-js";
import type { JSX } from "solid-js";
import { invoke } from "@tauri-apps/api/core";
import { confirm } from "@tauri-apps/plugin-dialog";
import { relaunch } from "@tauri-apps/plugin-process";
import { showError } from "../../../../helpers/error";
import DNSPart from "./DNSSettings/DNSSettings";
import { GlobalSettings, GlobalSettingsPart } from "../../../../types/settings/types";
import { GlobalSettingsApi } from "../../../../api/settings/api";
import LoadingPage from "../../../LoadingPage-01/LoadingPage";
import Button from "../../../../components/UI/Button/Button";
import AppInfoSettings from "./AppInfoSettings/AppInfo";

const DNS_PATHS = ["dns.system_conf", "dns.primary", "dns.secondary"];
const SAVED_LABEL_MS = 1000;

function GlobalSettingsPage(props: { settingsPart: GlobalSettingsPart }): JSX.Element {
  const [globalSettings, setGlobalSettings] = createSignal<GlobalSettings | null>(null);
  const [saveLabel, setSaveLabel] = createSignal("Save");
  const [dirtyPaths, setDirtyPaths] = createSignal<Set<string>>(new Set());
  const [pulsePaths, setPulsePaths] = createSignal<Set<string>>(new Set());

  const selectedPart = () => (props.settingsPart.replace("global-", "") || "dns") as "dns" | "appinfo";

  async function getCurrentSettings() {
    try {
      const dns = await GlobalSettingsApi.getDnsSettings();
      const display = await GlobalSettingsApi.getGamehubSettings();
      setGlobalSettings({ dns, display });
      setDirtyPaths(new Set<string>());
    } catch (error: unknown) {
      await showError(error, "Error getting settings");
    }
  }

  onMount(() => {
    void getCurrentSettings();
  });

  async function askRestart() {
    const shouldRestart = await confirm(
      "DNS settings require a restart to take effect.\nWould you like to restart Kynthos now?",
      { title: "Kynthos", kind: "info" }
    );
    if (shouldRestart) await relaunch();
  }

  async function handleOnSave() {
    const settings = globalSettings();
    if (!settings) return console.warn("No settings to save");
    try {
      await GlobalSettingsApi.setDnsSettings(settings.dns);
      await GlobalSettingsApi.setGamehubSettings(settings.display);

      setSaveLabel("Saved");
      setPulsePaths(new Set<string>(dirtyPaths()));
      setTimeout(() => {
        setSaveLabel("Save");
        setPulsePaths(new Set<string>());
        setDirtyPaths(new Set<string>());
      }, SAVED_LABEL_MS);

      if (selectedPart() === "dns") await askRestart();
    } catch (error: unknown) {
      await showError(error, "Error saving settings");
    }
  }

  function updateSetting(path: string, change: (current: unknown) => unknown) {
    setDirtyPaths((prev) => new Set([...prev, path]));
    setGlobalSettings((prev) => {
      if (!prev) return prev;
      const next = structuredClone(prev);
      const keys = path.split(".");
      let obj: Record<string, unknown> = next as unknown as Record<string, unknown>;
      for (let i = 0; i < keys.length - 1; i++) obj = obj[keys[i]] as Record<string, unknown>;
      const last = keys[keys.length - 1];
      obj[last] = change(obj[last]);
      return next;
    });
  }

  const handleSwitchCheckChange = (path: string) => updateSetting(path, (current) => !current);
  const handleTextCheckChange = (path: string, newValue: string | number | boolean) =>
    updateSetting(path, () => newValue);

  async function handleResetSettings() {
    try {
      if (selectedPart() === "dns") await invoke("reset_dns_settings");
      await getCurrentSettings();
      setPulsePaths(new Set<string>(DNS_PATHS));
      setTimeout(() => setPulsePaths(new Set<string>()), SAVED_LABEL_MS);
    } catch (error: unknown) {
      await showError(error, "Error resetting settings");
    }
  }

  const isDirty = (path: string) => dirtyPaths().has(path);
  const savePulse = (path: string) => pulsePaths().has(path);

  return (
    <Show when={globalSettings()} fallback={<LoadingPage />}>
      <div class="flex flex-col gap-6 h-full w-auto p-3 justify-between">
        {{
          dns: (
            <DNSPart
              settings={() => globalSettings()!.dns}
              handleSwitchCheckChange={handleSwitchCheckChange}
              handleTextCheckChange={handleTextCheckChange}
              isDirty={isDirty}
              savePulse={savePulse}
            />
          ),
          appinfo: <AppInfoSettings />,
        }[selectedPart()] || <p>Invalid or unsupported settings part.</p>}

        <Show when={selectedPart() !== "appinfo"}>
          <div class="flex flex-row self-end gap-3 ">
            <Button onClick={handleResetSettings} label="Reset To Default" variant="bordered" />
            <Button onClick={handleOnSave} label={saveLabel()} variant="solid" />
          </div>
        </Show>
      </div>
    </Show>
  );
}

export default GlobalSettingsPage;
