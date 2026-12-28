import { createRoot, createSignal } from "solid-js";
import { commands } from "../bindings";
import { gameTitleOf, isScreenLost, POLL_MS, shouldPoll, type GuardSession } from "../helpers/screenGuard";

/**
 * Stream guard data: is a paused game without its TV screen on this PC. Polls every 15 seconds while the
 * window is visible. A failed or empty answer is ignored, so an error never raises the banner.
 */
const createScreenGuardStore = () => {
  const [now, setNow] = createSignal<GuardSession>(null);
  const [confirmOpen, setConfirmOpen] = createSignal(false);
  const [closing, setClosing] = createSignal(false);
  let started = false;
  let timer: number | undefined;

  let busy = false;
  let again = false;

  async function refresh(): Promise<void> {
    // A visibility change plus the interval must not overlap two reads; a request that arrives
    // meanwhile (e.g. right after closing the game) runs once more when the read is done.
    if (busy) {
      again = true;
      return;
    }
    busy = true;
    try {
      const r = await commands.apolloSessionNow();
      if (r.status === "ok") setNow((r.data ?? null) as GuardSession);
    } catch {
      // Silent on purpose: a failed check must not raise a banner.
    } finally {
      busy = false;
    }
    if (again) {
      again = false;
      await refresh();
    }
  }

  function tick() {
    if (shouldPoll(document.visibilityState)) void refresh();
  }

  function init() {
    if (started) return;
    started = true;
    tick();
    timer = window.setInterval(tick, POLL_MS);
    document.addEventListener("visibilitychange", tick);
  }

  function dispose() {
    clearInterval(timer);
    document.removeEventListener("visibilitychange", tick);
    started = false;
  }

  /** Ends the game on the PC. Returns whether the host accepted it; the session is read again either way. */
  async function closeGame(): Promise<boolean> {
    setClosing(true);
    let ok = false;
    try {
      ok = (await commands.apolloEndSession()).status === "ok";
    } catch {
      ok = false;
    }
    setClosing(false);
    if (ok) setNow(null);
    void refresh();
    return ok;
  }

  return {
    askClose: () => setConfirmOpen(true),
    closeGame,
    closing,
    confirmOpen,
    dismissConfirm: () => setConfirmOpen(false),
    dispose,
    init,
    refresh,
    screenLost: () => isScreenLost(now()),
    title: () => gameTitleOf(now()),
  };
};

export const ScreenGuardStore = createRoot(createScreenGuardStore);
