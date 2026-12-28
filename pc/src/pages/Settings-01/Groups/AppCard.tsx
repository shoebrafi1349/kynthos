import { createSignal, onMount, type JSX } from "solid-js";
import { getVersion } from "@tauri-apps/api/app";
import { message } from "@tauri-apps/plugin-dialog";
import { commands, type GamehubSettings, type StartupStatus } from "../../../bindings";
import { GlobalSettingsApi } from "../../../api/settings/api";
import { currentTheme } from "../../../api/theme/api";
import { kynthosThemes } from "../../../types/theme";
import { Toggle } from "../../../components/Kynthos/Parts";
import { tapRow } from "../../../helpers/tapRow";

export default function AppCard(props: { onOpenDrawer: (drawer: "look" | "support" | "about") => void }): JSX.Element {
  const [startup, setStartup] = createSignal<StartupStatus | null>(null);
  const [gamehubSettings, setGamehubSettings] = createSignal<GamehubSettings | null>(null);
  const [appVersion, setAppVersion] = createSignal("1.0.0");

  onMount(async () => {
    try {
      setStartup(await commands.kynthosStartupStatus());
    } catch (e) {
      console.warn("Startup status:", e);
    }

    try {
      setGamehubSettings(await GlobalSettingsApi.getGamehubSettings());
    } catch (e) {
      console.warn("Gamehub settings:", e);
    }

    try {
      const v = await getVersion();
      if (v) setAppVersion(v);
    } catch (e) {
      console.warn("App version:", e);
    }
  });

  async function toggleCloseToTray(val: boolean) {
    const now = gamehubSettings();
    if (!now) return;
    const next = { ...now, close_to_tray: val };
    setGamehubSettings(next);
    const r = await GlobalSettingsApi.setGamehubSettings(next);
    if (r.status === "error") setGamehubSettings(now);
  }

  async function handleCheckUpdates() {
    await message(
      "Kynthos is updated from its own builds, so there is no online update check here. Phones and TVs offer their own updates when a new build is published.",
      { title: "Kynthos", kind: "info" }
    );
  }

  const themeLabel = () => {
    const cur = currentTheme();
    const t = kynthosThemes.find((theme) => theme.key === cur);
    return t ? t.name : "Your own colour";
  };

  return (
    <div class="sp-card">
      <div class="sp-card-title">
        <h3>App</h3>
      </div>

      <div class="sp-row">
        <div>
          Start with Windows
          <small>hidden, in the tray</small>
        </div>
        <span class={`d-chip ${startup()?.registered ? "ok" : startup()?.installed_copy ? "warn" : "ghost"}`}>
          {startup()?.registered ? "on" : startup()?.installed_copy ? "task missing" : "development build"}
        </span>
      </div>

      <div class="sp-row">
        <div>Close to the tray</div>
        <Toggle
          on={gamehubSettings()?.close_to_tray ?? false}
          onChange={toggleCloseToTray}
          label="Close to the tray"
        />
      </div>

      <div class="sp-row sp-tap" {...tapRow(() => props.onOpenDrawer("look"))}>
        <div>Look</div>
        <span class="sp-v">{themeLabel()} ›</span>
      </div>

      <div class="sp-row sp-tap" {...tapRow(() => void handleCheckUpdates())}>
        <div>Updates</div>
        <span class="sp-v">Kynthos {appVersion()}, up to date ›</span>
      </div>

      <div class="sp-row sp-tap" {...tapRow(() => props.onOpenDrawer("support"))}>
        <div>
          Support Kynthos
          <small>UPI or GitHub Sponsors</small>
        </div>
        <span class="sp-v">›</span>
      </div>

      <div class="sp-row sp-tap" {...tapRow(() => props.onOpenDrawer("about"))}>
        <div>
          About Kynthos
          <small>System details, paired devices, helpful folders</small>
        </div>
        <span class="sp-v">›</span>
      </div>
    </div>
  );
}
