import { createSignal, Show, type JSX } from "solid-js";
import { isPermissionGranted, requestPermission, sendNotification } from "@tauri-apps/plugin-notification";
import { Toggle } from "../../../components/Kynthos/Parts";
import { setTrayNotice, trayNoticeOn } from "../../../helpers/prefs";

export default function NotificationsCard(): JSX.Element {
  const [tray, setTray] = createSignal(trayNoticeOn());
  const [result, setResult] = createSignal<string | null>(null);

  async function testNotify() {
    let granted = await isPermissionGranted();
    if (!granted) granted = (await requestPermission()) === "granted";
    if (!granted) return setResult("Windows blocked notifications for Kynthos. Allow them in Windows Settings.");
    sendNotification({ body: "This is how Kynthos tells you things.", title: "Kynthos" });
    setResult("Sent.");
  }

  function handleTrayChange(v: boolean) {
    setTray(v);
    setTrayNotice(v);
  }

  return (
    <div class="sp-card">
      <div class="sp-card-title">
        <h3>Notifications</h3>
      </div>

      <div class="sp-row">
        <div>
          Tell me when Kynthos hides in the tray
          <small>A notice appears when you close the window to the tray</small>
        </div>
        <Toggle on={tray()} onChange={handleTrayChange} label="Tray notice" />
      </div>

      <div class="sp-row">
        <div>
          Send a test notification
          <Show when={result()}>
            <small>{result()}</small>
          </Show>
        </div>
        <button class="d-btn sm ghost" onClick={() => void testNotify()}>
          Test
        </button>
      </div>
    </div>
  );
}
