import { createRoot, createSignal } from "solid-js";
import { listen, type UnlistenFn } from "@tauri-apps/api/event";
import { Health } from "../api/health/api";
import type { ApiError } from "../api/setup/types";
import type { FixProgressEvent, FixStep, HealthReport, RecentFix } from "../api/health/types";
import { applyFixProgress, bannerKind, canFixIt, firstProblem, fixFailed, fixFinished, fixOutcome, fixRunIsEmpty, healthTone } from "./setupLogic";

const POLL_MS = 60_000;

/** Health report, "Fix it for me" runs and the repair log. Nothing here throws: a missing command just leaves the report empty. */
const createHealthStore = () => {
  const [report, setReport] = createSignal<HealthReport | null>(null);
  const [recent, setRecent] = createSignal<RecentFix[]>([]);
  const [error, setError] = createSignal<ApiError | null>(null);
  const [checking, setChecking] = createSignal(false);
  const [fixOpen, setFixOpen] = createSignal(false);
  const [fixSteps, setFixSteps] = createSignal<FixStep[]>([]);
  const [fixRunning, setFixRunning] = createSignal(false);
  // Set only after the repair call answered, so a failed call is never shown as "nothing needed fixing".
  const [fixCompleted, setFixCompleted] = createSignal(false);
  const [reinstalling, setReinstalling] = createSignal(false);
  let started = false;
  let unlisten: UnlistenFn[] = [];
  let timer: number | undefined;

  async function refresh(now = false) {
    setChecking(now);
    const r = await (now ? Health.checkNow() : Health.status());
    setChecking(false);
    if (r.status === "ok") {
      setReport(r.data);
      setError(null);
    } else {
      setError(r.error);
    }
    return r.status === "ok";
  }

  async function loadRecent() {
    const r = await Health.recentFixes();
    if (r.status === "ok") setRecent(r.data);
  }

  /** Starts a repair run. Progress arrives as `health::fixProgress`; the run ends when no step is waiting. */
  async function startFix() {
    setFixOpen(true);
    setFixCompleted(false);
    setFixRunning(true);
    const r = await Health.fixItForMe();
    if (r.status === "error") {
      setError(r.error);
      setFixRunning(false);
      return;
    }
    setFixSteps(r.data.steps);
    setFixCompleted(true);
    if (fixRunIsEmpty(r.data.steps)) {
      // Nothing to wait for: do not leave the dialog "running" forever.
      setFixRunning(false);
      void refresh(true);
      return;
    }
    finishIfDone();
  }

  function finishIfDone() {
    if (!fixFinished(fixSteps())) return;
    setFixRunning(false);
    void refresh(true);
    void loadRecent();
  }

  async function reinstall() {
    setReinstalling(true);
    const r = await Health.reinstallEngine();
    setReinstalling(false);
    if (r.status === "error") setError(r.error);
    await refresh(true);
    return r.status === "ok";
  }

  async function setAutoUpdate(enabled: boolean) {
    const before = report();
    if (before) setReport({ ...before, autoUpdate: enabled });
    const r = await Health.setAutoUpdate(enabled);
    if (r.status === "error" && before) setReport(before);
    return r.status === "ok";
  }

  function closeFix() {
    setFixOpen(false);
    setFixSteps([]);
    setFixCompleted(false);
  }

  async function init() {
    if (started) return;
    started = true;
    await refresh();
    void loadRecent();
    timer = window.setInterval(() => void refresh(), POLL_MS);
    unlisten = await Promise.all([
      listen<{ overall: string }>("health::changed", () => void refresh()),
      listen<FixProgressEvent>("health::fixProgress", (e) => {
        setFixSteps((steps) => applyFixProgress(steps, e.payload.stepId, e.payload.status));
        finishIfDone();
      }),
    ]);
  }

  function dispose() {
    clearInterval(timer);
    unlisten.forEach((u) => u());
    unlisten = [];
    started = false;
  }

  return {
    bannerKind: () => bannerKind(report()?.items),
    canFix: () => canFixIt(report()?.items),
    checking,
    closeFix,
    dispose,
    error,
    fixFailed: () => fixFailed(fixSteps()),
    fixOpen,
    fixOutcome: () => fixOutcome(fixSteps(), fixRunning(), fixCompleted()),
    fixRunning,
    fixSteps,
    init,
    loadRecent,
    problem: () => firstProblem(report()?.items),
    recent,
    refresh,
    reinstall,
    reinstalling,
    report,
    setAutoUpdate,
    setFixOpen,
    startFix,
    tone: () => (report() ? healthTone(report()!.overall) : null),
  };
};

export const HealthStore = createRoot(createHealthStore);
