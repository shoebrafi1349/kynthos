import { createSignal, onCleanup, onMount, Show } from "solid-js";
import { Minus, Square, Copy, X } from "lucide-solid";
import { getCurrentWebviewWindow } from "@tauri-apps/api/webviewWindow";
import { trayNoticeOn } from "../../helpers/prefs";
import { sendNotification, isPermissionGranted, requestPermission } from "@tauri-apps/plugin-notification";
import { commands } from "../../bindings";
import { GlobalSettingsApi } from "../../api/settings/api";
import { currentIcon } from "../../api/theme/api";
import { iconUrl } from "../../types/appIcon";
import GlobalSearch from "./GlobalSearch";
import "../../styles/shell-search.css";

/** The top bar: brand on the left, global search, and the window controls. */
export default function TitleBar() {
  const appWindow = getCurrentWebviewWindow();
  const [maximized, setMaximized] = createSignal(false);

  onMount(async () => {
    setMaximized(await appWindow.isMaximized());
    const unlisten = await appWindow.onResized(async () => setMaximized(await appWindow.isMaximized()));
    const onKey = async (e: KeyboardEvent) => {
      if (e.key === "F11") {
        e.preventDefault();
        await appWindow.setFullscreen(!(await appWindow.isFullscreen()));
      }
    };
    document.addEventListener("keydown", onKey);
    onCleanup(() => {
      unlisten();
      document.removeEventListener("keydown", onKey);
    });
  });

  async function close() {
    const settings = await GlobalSettingsApi.getGamehubSettings();
    if (settings.close_to_tray) {
      await appWindow.hide();
      let granted = trayNoticeOn() && (await isPermissionGranted());
      if (!granted && trayNoticeOn()) granted = (await requestPermission()) === "granted";
      if (granted) {
        sendNotification({
          title: "Kynthos is running in the tray",
          body: "Open it again from the tray icon. Settings > Look changes this.",
        });
      }
      return;
    }
    await commands.quitApp();
  }

  return (
    <header class="d-tbar" data-tauri-drag-region>
      <div class="sh-brand" data-tauri-drag-region>
        <img src={iconUrl(currentIcon())} alt="" />
        <span>
          Kynthos
        </span>
      </div>
      <GlobalSearch />
      <div class="d-ctl">
        <button title="Minimize" aria-label="Minimize" onClick={() => appWindow.minimize()}>
          <Minus size={14} />
        </button>
        <button
          title={maximized() ? "Restore" : "Maximize"}
          aria-label={maximized() ? "Restore" : "Maximize"}
          onClick={() => appWindow.toggleMaximize()}
        >
          <Show when={maximized()} fallback={<Square size={12} />}>
            <Copy size={12} />
          </Show>
        </button>
        <button class="close" title="Close" aria-label="Close" onClick={() => void close()}>
          <X size={15} />
        </button>
      </div>
    </header>
  );
}
