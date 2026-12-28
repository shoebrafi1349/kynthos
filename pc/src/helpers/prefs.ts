const TRAY_NOTICE_KEY = "kynthos.trayNotice";

/** Small per-PC preferences that live in this window's storage. */
export function trayNoticeOn(): boolean {
  try {
    return localStorage.getItem(TRAY_NOTICE_KEY) !== "off";
  } catch {
    return true;
  }
}

export function setTrayNotice(on: boolean): void {
  try {
    localStorage.setItem(TRAY_NOTICE_KEY, on ? "on" : "off");
  } catch {
    // Storage blocked: the notice stays on.
  }
}
