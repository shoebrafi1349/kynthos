import { createMemo, createRoot, createSignal } from "solid-js";
import { listen, type UnlistenFn } from "@tauri-apps/api/event";
import { Away } from "../api/health/api";
import type { AwayStateEvent, AwayStatus } from "../api/health/types";
import type { DeviceAccess } from "../api/remote/api";
import { Connect, Setup } from "../api/setup/api";
import type {
  ApiError,
  ApiResult,
  CheckReport,
  DeviceConnectedEvent,
  LanStatus,
  PairAbandonedEvent,
  PairRequestEvent,
  PairingView,
  SetupFailedEvent,
  SetupProgressEvent,
  SetupStateEvent,
  SetupStatus,
} from "../api/setup/types";
import { HealthStore } from "./health";
import {
  applyProgress,
  etaMinutes,
  findNewDeviceId,
  gateFor,
  isNoExistingInstall,
  isNotImplemented,
  isRequestGone,
  lanFailureStillApplies,
  mergePeers,
  needsExistingCheck,
  openRequests,
  readAbandoned,
  roleForKind,
  renameTarget,
  screenForState,
  secondsLeft,
  typedNumberDigits,
  upsertDevice,
  viewAfterCancel,
  type AbandonedNotice,
  type Peer,
  type Screen,
} from "./setupLogic";

/** Safety net: if the engine never answers the first status call, show the normal app. */
const GATE_TIMEOUT_MS = 8000;
/** Reading the status and asking "is this PC already set up?" are retried: one hiccup must never decide. */
const STATUS_TRIES = 3;
const START_UP_GUARD_TRIES = 3;
const CLICK_GUARD_TRIES = 1;
const RETRY_DELAY_MS = 1200;
const TICK_MS = 1000;
const AWAY_POLL_MS = 3000;

/** The user's own navigation inside the assistant, on top of what the engine says. */
type View = Screen | null;

type KeepOutcome = "kept" | "none" | "unsure";

const sleep = (ms: number) => new Promise<void>((resolve) => window.setTimeout(resolve, ms));

/** Reads the status, trying again after a short pause when the engine is not answering yet. */
async function readStatus(): Promise<ApiResult<SetupStatus>> {
  let last = await Setup.status();
  for (let i = 1; i < STATUS_TRIES && last.status === "error" && !isNotImplemented(last.error); i++) {
    await sleep(RETRY_DELAY_MS);
    last = await Setup.status();
  }
  return last;
}

/**
 * Asks the engine to keep an install that is already set up. "kept": done. "none": this PC really has
 * none (a new family PC). "unsure": the engine could not tell, so the caller must fail open.
 */
async function keepExisting(tries: number): Promise<KeepOutcome> {
  let outcome: KeepOutcome = "unsure";
  for (let i = 0; i < tries; i++) {
    const r = await Setup.skipForExisting();
    if (r.status === "ok") return "kept";
    outcome = isNoExistingInstall(r.error) ? "none" : "unsure";
    if (i < tries - 1) await sleep(RETRY_DELAY_MS);
  }
  return outcome;
}

/** Setup assistant, away-from-home and device connection state, fed by `setup::*`, `remote::*` and `away::*` events. */
const createSetupStore = () => {
  const [status, setStatus] = createSignal<SetupStatus | null>(null);
  const [loaded, setLoaded] = createSignal(false);
  const [error, setError] = createSignal<ApiError | null>(null);
  const [view, setView] = createSignal<View>(null);
  const [report, setReport] = createSignal<CheckReport | null>(null);
  const [checking, setChecking] = createSignal(false);
  const [etaSeconds, setEtaSeconds] = createSignal<number | null>(null);
  const [failure, setFailure] = createSignal<SetupFailedEvent | null>(null);
  const [awayOpen, setAwayOpen] = createSignal(false);
  const [away, setAway] = createSignal<AwayStatus | null>(null);
  const [awayBusy, setAwayBusy] = createSignal(false);
  const [pairing, setPairing] = createSignal<PairingView | null>(null);
  const [now, setNow] = createSignal(Date.now());
  const [peers, setPeers] = createSignal<Peer[]>([]);
  const [requests, setRequests] = createSignal<PairRequestEvent[]>([]);
  const [answering, setAnswering] = createSignal(false);
  const [lan, setLan] = createSignal<LanStatus | null>(null);
  const [uncertain, setUncertain] = createSignal(false);
  const [steamCount, setSteamCount] = createSignal<number | null>(null);
  const [lastDevice, setLastDevice] = createSignal<string | null>(null);
  const [nameNotSaved, setNameNotSaved] = createSignal(false);
  /** Plain words from the PC when the streaming host kept the device's old name; null when there is nothing to say. */
  const [hostNote, setHostNote] = createSignal<string | null>(null);
  const [abandoned, setAbandoned] = createSignal<AbandonedNotice | null>(null);
  /** The open Connect window gives out a guest pass; a renewed code must stay one. */
  let guestMode = false;
  let started = false;
  let unlisten: UnlistenFn[] = [];
  let tick: number | undefined;
  let awayPoll: number | undefined;

  const gate = createMemo(() => gateFor(status(), loaded(), awayOpen(), uncertain()));
  const pendingRequests = createMemo(() => openRequests(requests(), now()));
  const screen = createMemo<Screen>(() => view() ?? screenForState(status()?.state ?? "notStarted"));
  const isFamily = () => status() !== null && !status()!.existingInstall;
  const isPractice = () => status()?.mode === "fake";
  const secondsToExpiry = () => (pairing() ? secondsLeft(pairing()!.expiresAtMs, now()) : 0);
  const etaMin = () => etaMinutes(etaSeconds());

  // ------------------------------------------------------------ setup

  /**
   * Reads the engine's status. With `guardTries` above zero, a PC that has not started the assistant
   * is first asked to keep an install that is already set up, so an existing install is never trapped
   * in the assistant. The status is shown only after that question is answered. When the engine cannot
   * tell, the normal app shows (`uncertain`).
   */
  async function refresh(guardTries = 0) {
    const r = await readStatus();
    if (r.status === "error") {
      setError(r.error);
      setLoaded(true);
      return;
    }
    let data = r.data;
    let unsure = false;
    if (guardTries > 0 && needsExistingCheck(data)) {
      const outcome = await keepExisting(guardTries);
      if (outcome === "kept") {
        const again = await Setup.status();
        if (again.status === "ok") data = again.data;
      }
      unsure = outcome === "unsure";
    }
    setUncertain(unsure && needsExistingCheck(data));
    setStatus(data);
    setError(null);
    setLoaded(true);
  }

  /** Welcome calls this when it appears: one more chance to keep an install that is already set up. */
  async function guardExisting() {
    if (needsExistingCheck(status())) await refresh(CLICK_GUARD_TRIES);
  }

  /** Welcome to Check: runs the read-only check, after one last look for an install that is already set up. */
  async function runCheck() {
    await guardExisting();
    if (gate() !== "wizard") return false;
    setChecking(true);
    setView("check");
    const r = await Setup.runCheck();
    setChecking(false);
    if (r.status === "ok") {
      setReport(r.data);
      setError(null);
    } else {
      setError(r.error);
      if (!report()) setView(null);
    }
    await refresh();
    return r.status === "ok";
  }

  async function chooseDrive(drive: string) {
    setChecking(true);
    const r = await Setup.chooseDrive(drive);
    setChecking(false);
    if (r.status === "ok") {
      setReport(r.data);
      setError(null);
      await refresh();
    }
    return r.status === "ok";
  }

  async function useOwnEngine() {
    setChecking(true);
    const r = await Setup.useOwnEngine();
    if (r.status === "error") {
      setChecking(false);
      setError(r.error);
      return false;
    }
    setChecking(false);
    return await runCheck();
  }

  function stopForOtherHost() {
    setError(null);
    setView("stopped");
  }

  function startOver() {
    setError(null);
    setReport(null);
    setView("welcome");
  }

  /** Check to Install. The screen follows the engine's states from here on. */
  async function start() {
    setView(null);
    setFailure(null);
    const r = await Setup.start();
    if (r.status === "error") setError(r.error);
    await refresh();
    return r.status === "ok";
  }

  async function retry() {
    setFailure(null);
    const r = await Setup.retry();
    if (r.status === "error") setError(r.error);
    await refresh();
  }

  async function installedMyself() {
    const r = await Setup.markInstalledManually();
    if (r.status === "ok") setStatus(r.data);
    else setError(r.error);
    setView(null);
    return r.status === "ok";
  }

  /** The engine's own state decides the screen after Cancel, so a restart question is never hidden. */
  async function cancel() {
    await Setup.cancel();
    await refresh();
    setView(viewAfterCancel(status()?.state ?? "welcome"));
  }

  /** Connect a device to Ready: the engine moves on, then the screen follows its state. */
  async function continueToReady() {
    const r = await Setup.continue();
    if (r.status === "ok") {
      setStatus(r.data);
      setError(null);
    } else {
      setError(r.error);
    }
    setView(null);
    return r.status === "ok";
  }

  /** How many installed Steam games Kynthos can see (read only); null until known or when it cannot tell. */
  async function scanSteam() {
    const r = await Setup.scanSteam();
    setSteamCount(r.status === "ok" ? r.data.count : null);
  }

  async function finish() {
    const r = await Setup.finish();
    if (r.status === "error") setError(r.error);
    setView(null);
    await refresh();
    return r.status === "ok";
  }

  // ------------------------------------------------------------ connect a device

  async function refreshPeers() {
    const r = await Connect.devices();
    if (r.status === "ok") setPeers((current) => mergePeers(current, r.data));
  }

  /** Remove on a device row of the Connect dialog. */
  async function removeDevice(id: string) {
    const r = await Connect.revokeDevice(id);
    if (r.status === "error") setError(r.error);
    else await refreshPeers();
    return r.status === "ok";
  }

  async function startPairing() {
    const r = await (guestMode ? Connect.startGuestPass() : Connect.startPairing("phone"));
    if (r.status === "ok") {
      setPairing(r.data);
      setError(null);
    } else {
      if (guestMode) setPairing(null);
      setError(r.error);
    }
    return r.status === "ok";
  }

  /**
   * Opens a pairing window. The assistant turns home Wi-Fi connection on for a family install
   * (`enableLan`); the Settings dialog only reports it and offers a switch. `guest` gives out a guest pass.
   */
  async function openConnect(enableLan: boolean, guest = false) {
    guestMode = guest;
    const l = await Connect.lanStatus();
    if (l.status === "ok") {
      setLan(l.data);
      if (enableLan && !l.data.enabled) await setLanMode(true);
    }
    await refreshPeers();
    await startPairing();
    const waiting = await Connect.pairRequests();
    if (waiting.status === "ok") {
      setRequests((list) => [...list.filter((q) => !waiting.data.some((w) => w.requestId === q.requestId)), ...waiting.data]);
    }
  }

  /** Closes the pairing window when a Connect screen goes away, so an old code cannot be used later. */
  async function closeConnect() {
    guestMode = false;
    setPairing(null);
    setRequests([]);
    setNameNotSaved(false);
    setHostNote(null);
    setAbandoned(null);
    // Devices shown as "connected just now" belong to this dialog session only.
    setPeers((list) => list.map((p) => ({ ...p, fresh: false })));
    await Connect.cancelPairing();
  }

  async function refreshLan() {
    const l = await Connect.lanStatus();
    if (l.status === "ok") setLan(l.data);
  }

  async function setLanMode(enabled: boolean) {
    const r = await Connect.setLanMode(enabled);
    if (r.status === "ok") {
      setLan(r.data);
      setError(null);
      return true;
    }
    // The call failed, but the switch may still have changed: re-read so the toggle never goes stale,
    // and report a failure only when the real status still differs from what was asked.
    const l = await Connect.lanStatus();
    if (l.status === "ok") setLan(l.data);
    const stillFailed = lanFailureStillApplies(enabled, l.status === "ok" ? l.data.enabled : null);
    setError(stillFailed ? r.error : null);
    return !stillFailed;
  }

  /** Don't allow, for a device that asked to connect. True when the PC took the answer. */
  async function denyRequest(requestId: string) {
    setAnswering(true);
    const r = await Connect.denyPairRequest(requestId);
    setAnswering(false);
    setRequests((list) => list.filter((q) => q.requestId !== requestId));
    // A request that already ran out or was answered is a success: nothing is waiting.
    if (r.status === "error" && isRequestGone(r.error)) return true;
    if (r.status === "error") setError(r.error);
    return r.status === "ok";
  }

  /** Allow, with what the person chose. A TV gets the TV role, which can only play. */
  async function allowRequest(request: PairRequestEvent, shownNumber: string | null, access: DeviceAccess) {
    setAnswering(true);
    const r = await Connect.acceptPairRequest(request.requestId, shownNumber, roleForKind(request.deviceKind), access);
    setAnswering(false);
    setRequests((list) => list.filter((q) => q.requestId !== request.requestId));
    if (r.status === "error") setError(r.error);
    return r.status === "ok";
  }

  /**
   * Allow, then give the device the name the person chose. The device list is read before and after, so
   * the new device is told apart from the others (the answer to Allow carries no id). A name that could
   * not be saved never undoes the Allow: it only sets `nameNotSaved`.
   */
  async function allowWithName(request: PairRequestEvent, shownNumber: string | null, typedName: string, access: DeviceAccess) {
    setNameNotSaved(false);
    setHostNote(null);
    const target = renameTarget(typedName, request.deviceName);
    const before = target ? await Connect.devices() : null;
    const ok = await allowRequest(request, shownNumber, access);
    if (!ok || !target) return ok;
    // Known limit, left as is: the new device is found by comparing the two lists (the answer to Allow carries no id).
    const after = before?.status === "ok" ? await Connect.devices() : null;
    const id = before?.status === "ok" && after?.status === "ok" ? findNewDeviceId(before.data.map((d) => d.id), after.data, request.deviceName) : null;
    const renamed = id ? await Connect.renameDevice(id, target) : null;
    if (renamed?.status === "ok") {
      setLastDevice(target);
      if (!renamed.data.hostNameChanged) setHostNote(renamed.data.hostNote);
    } else setNameNotSaved(true);
    await refreshPeers();
    return ok;
  }

  /** The six digit number a TV shows on its own screen, typed on the PC (pairing v2.1). */
  async function submitDeviceCode(text: string) {
    const code = typedNumberDigits(text);
    const r = await Connect.submitDeviceCode(code, "tv");
    if (r.status === "ok") {
      setPeers((list) => upsertDevice(list, { fresh: true, id: r.data.id, name: r.data.name, role: r.data.role ?? "tv" }));
      setLastDevice(r.data.name);
    }
    return r.status === "ok";
  }

  // ------------------------------------------------------------ away from home

  async function refreshAway() {
    const r = await Away.status();
    if (r.status === "ok") setAway(r.data);
    return r.status === "ok" ? r.data : null;
  }

  async function openAway() {
    setAwayOpen(true);
    await refreshAway();
  }

  async function installAway() {
    setAwayBusy(true);
    const r = await Away.install();
    setAwayBusy(false);
    if (r.status === "error") setError(r.error);
    await refreshAway();
  }

  async function signInAway() {
    setAwayBusy(true);
    const r = await Away.startSignIn();
    setAwayBusy(false);
    if (r.status === "ok") setAway(r.data);
    else setError(r.error);
  }

  async function skipAway() {
    await Away.skip();
    setAwayOpen(false);
  }

  async function cancelAway() {
    await Away.cancel();
    await refreshAway();
  }

  function closeAway() {
    setAwayOpen(false);
    void HealthStore.refresh(true);
  }

  // ------------------------------------------------------------ lifecycle

  async function init() {
    if (started) return;
    started = true;
    const failsafe = window.setTimeout(() => setLoaded(true), GATE_TIMEOUT_MS);
    await refresh(START_UP_GUARD_TRIES);
    clearTimeout(failsafe);
    void HealthStore.init();
    tick = window.setInterval(() => setNow(Date.now()), TICK_MS);
    awayPoll = window.setInterval(() => {
      if (awayOpen()) void refreshAway();
    }, AWAY_POLL_MS);
    unlisten = await Promise.all([
      listen<SetupProgressEvent>("setup::progress", (e) => {
        setStatus((s) => (s ? { ...s, steps: applyProgress(s.steps, e.payload) } : s));
        setEtaSeconds(e.payload.etaSeconds ?? null);
      }),
      listen<SetupStateEvent>("setup::state", (e) => {
        setStatus((s) => (s ? { ...s, state: e.payload.state, step: e.payload.step } : s));
        void refresh();
      }),
      listen<SetupFailedEvent>("setup::failed", (e) => {
        setFailure(e.payload);
        void refresh();
      }),
      listen<DeviceConnectedEvent>("remote::deviceConnected", (e) => {
        setPeers((list) => upsertDevice(list, { fresh: true, id: e.payload.deviceId, name: e.payload.name, role: e.payload.role }));
        setLastDevice(e.payload.name);
      }),
      listen<string>("remote::paired", (e) => {
        setLastDevice(typeof e.payload === "string" ? e.payload : null);
        void refreshPeers();
      }),
      listen<PairRequestEvent>("remote::pairRequest", (e) =>
        setRequests((list) => [...list.filter((q) => q.requestId !== e.payload.requestId), e.payload]),
      ),
      listen<PairAbandonedEvent>("remote::pairAbandoned", (e) => {
        const notice = readAbandoned(e.payload);
        if (notice) setAbandoned(notice);
      }),
      listen<AwayStateEvent>("away::state", (e) => {
        setAway((a) => ({
          authUrl: e.payload.authUrl ?? a?.authUrl ?? null,
          dnsName: a?.dnsName ?? null,
          installedVersion: a?.installedVersion ?? null,
          ips: a?.ips ?? null,
          latestVersion: a?.latestVersion ?? null,
          state: e.payload.state,
        }));
      }),
    ]);
  }

  function dispose() {
    clearInterval(tick);
    clearInterval(awayPoll);
    unlisten.forEach((u) => u());
    unlisten = [];
    started = false;
  }

  return {
    abandoned,
    allowWithName,
    answering,
    away,
    awayBusy,
    awayOpen,
    cancel,
    cancelAway,
    checking,
    chooseDrive,
    closeAway,
    closeConnect,
    continueToReady,
    denyRequest,
    dismissAbandoned: () => setAbandoned(null),
    dispose,
    error,
    etaMin,
    failure,
    finish,
    gate,
    guardExisting,
    hostNote,
    init,
    installAway,
    installedMyself,
    isFamily,
    isPractice,
    lan,
    lastDevice,
    loaded,
    nameNotSaved,
    openAway,
    openConnect,
    pairing,
    peers,
    pendingRequests,
    refresh,
    refreshAway,
    refreshLan,
    refreshPeers,
    removeDevice,
    report,
    requests,
    retry,
    runCheck,
    scanSteam,
    screen,
    secondsToExpiry,
    setError,
    setLanMode,
    setView,
    signInAway,
    skipAway,
    start,
    startOver,
    startPairing,
    status,
    steamCount,
    stopForOtherHost,
    submitDeviceCode,
    useOwnEngine,
    view,
  };
};

export const SetupStore = createRoot(createSetupStore);
