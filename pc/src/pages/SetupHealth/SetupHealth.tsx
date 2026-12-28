import PageHead from "../../components/Kynthos/PageHead";
import { createMemo, createSignal, For, onCleanup, onMount, Show, type JSX } from "solid-js";
import { open as openUrl } from "@tauri-apps/plugin-shell";
import { Apollo } from "../../api/apollo/api";
import { Health } from "../../api/health/api";
import { SetupHealth as SetupHealthApi } from "../../api/setupHealth/api";
import type { Item, ItemStatus, Report } from "../../api/setupHealth/types";
import { isSettingsUri } from "../../helpers/healthHelp";
import "../../styles/setup-health.css";
import { Seg } from "../../components/Kynthos/Parts";
import GuideTab, { GUIDES } from "./GuideTab";
import HealthRow from "./HealthRow";
import SummaryHeader from "./SummaryHeader";
import UnlockTab from "./UnlockTab";
import {
  computeSummary,
  partitionFilteredItems,
  type FilterKey,
  type RowFeedback,
} from "./helpers";

export type SetupHealthTab = "checks" | "unlock" | "wol" | "tailscale";

const TABS: { value: SetupHealthTab; label: string }[] = [
  { label: "All checks", value: "checks" },
  { label: "Wake and unlock", value: "unlock" },
  { label: "Wake from sleep", value: "wol" },
  { label: "Away setup", value: "tailscale" },
];

const [tab, setTab] = createSignal<SetupHealthTab>("checks");

export function setSetupHealthTab(next: SetupHealthTab): void {
  setTab(next);
}

const POLL_INTERVAL_MS = 3_000;
const POLL_MAX_MS = 90_000;

export default function SetupHealth(): JSX.Element {
  const [report, setReport] = createSignal<Report | null>(null);
  const [loading, setLoading] = createSignal(true);
  const [loadError, setLoadError] = createSignal<string | null>(null);
  const [bannerError, setBannerError] = createSignal<string | null>(null);
  const [filter, setFilter] = createSignal<FilterKey>("all");
  const [expandedId, setExpandedId] = createSignal<string | null>(null);
  const [checkingAll, setCheckingAll] = createSignal(false);
  const [checkingById, setCheckingById] = createSignal<Record<string, boolean>>({});
  const [fixingById, setFixingById] = createSignal<Record<string, boolean>>({});
  const [waitingById, setWaitingById] = createSignal<Record<string, boolean>>({});
  const [feedbackById, setFeedbackById] = createSignal<Record<string, RowFeedback>>({});
  const [savingArtKey, setSavingArtKey] = createSignal(false);
  const [artKeyError, setArtKeyError] = createSignal<string | null>(null);

  let disposed = false;
  const pollTimers = new Map<string, number>();
  const waitingInitialStatus = new Map<string, ItemStatus | null>();

  function stopPoll(id: string) {
    const timer = pollTimers.get(id);
    if (timer !== undefined) {
      window.clearTimeout(timer);
      pollTimers.delete(id);
    }
    waitingInitialStatus.delete(id);
    setWaitingById((prev) => {
      if (!prev[id]) return prev;
      const next = { ...prev };
      delete next[id];
      return next;
    });
  }

  function stopAllPolls() {
    for (const timer of pollTimers.values()) {
      window.clearTimeout(timer);
    }
    pollTimers.clear();
    waitingInitialStatus.clear();
    setWaitingById({});
  }

  function setChecking(id: string, active: boolean) {
    setCheckingById((prev) => ({ ...prev, [id]: active }));
  }

  function setFixing(id: string, active: boolean) {
    setFixingById((prev) => ({ ...prev, [id]: active }));
  }

  function setFeedback(id: string, fb: RowFeedback | null) {
    setFeedbackById((prev) => {
      const next = { ...prev };
      if (fb) next[id] = fb;
      else delete next[id];
      return next;
    });
  }

  async function loadInitial() {
    setLoading(true);
    setLoadError(null);
    setBannerError(null);
    const res = await SetupHealthApi.list();
    if (disposed) return;
    setLoading(false);
    if (res.status === "ok") {
      setReport(res.data);
      if (expandedId() === null) {
        const firstIssue =
          res.data.items.find((item) => item.status === "problem") ??
          res.data.items.find((item) => item.status === "needs");
        if (firstIssue) setExpandedId(firstIssue.id);
      }
    } else {
      setLoadError(
        res.error.message?.trim() || "Could not load setup and health status from this PC.",
      );
    }
  }

  onMount(() => {
    void loadInitial();
  });

  onCleanup(() => {
    disposed = true;
    stopAllPolls();
  });

  async function handleCheckAll() {
    if (checkingAll()) return;
    stopAllPolls();
    setBannerError(null);
    setCheckingAll(true);
    const res = await SetupHealthApi.check(null);
    if (disposed) return;
    setCheckingAll(false);
    if (res.status === "ok") {
      setReport(res.data);
      setFeedbackById({});
      setArtKeyError(null);
    } else {
      setBannerError(
        res.error.message?.trim() || "Could not check everything right now. Please try again.",
      );
    }
  }

  async function handleCheckItem(id: string) {
    if (checkingAll() || checkingById()[id] || fixingById()[id]) return;
    if (id === "art" && savingArtKey()) return;
    setBannerError(null);
    setChecking(id, true);
    const res = await SetupHealthApi.check(id);
    if (disposed) return;
    setChecking(id, false);
    if (res.status === "ok") {
      setReport(res.data);
      if (waitingById()[id]) {
        const baseline = waitingInitialStatus.get(id) ?? null;
        const current = res.data.items.find((item) => item.id === id)?.status ?? null;
        if (baseline !== null && current !== null && current !== baseline) {
          stopPoll(id);
          setFeedback(id, null);
        }
      } else {
        setFeedback(id, null);
      }
    } else {
      setFeedback(id, {
        kind: "error",
        message: res.error.message?.trim() || "Could not check this item right now.",
      });
    }
  }

  function startWaitingPoll(id: string, initialStatus: ItemStatus | null) {
    stopPoll(id);
    const startedAt = Date.now();
    waitingInitialStatus.set(id, initialStatus);
    setWaitingById((prev) => ({ ...prev, [id]: true }));

    const scheduleNext = () => {
      if (disposed || !waitingById()[id]) return;
      if (Date.now() - startedAt >= POLL_MAX_MS) {
        stopPoll(id);
        setFeedback(id, {
          kind: "error",
          message: "Still waiting for changes on this PC. Click Check once you finish.",
        });
        return;
      }

      const timerId = window.setTimeout(async () => {
        pollTimers.delete(id);
        if (disposed || !waitingById()[id]) return;
        setChecking(id, true);
        const res = await SetupHealthApi.check(id);
        if (disposed) return;
        setChecking(id, false);
        if (res.status === "ok") {
          setReport(res.data);
          const nextStatus = res.data.items.find((item) => item.id === id)?.status ?? null;
          if (initialStatus !== null && nextStatus !== null && nextStatus !== initialStatus) {
            stopPoll(id);
            setFeedback(id, null);
            return;
          }
        }
        scheduleNext();
      }, POLL_INTERVAL_MS);

      pollTimers.set(id, timerId);
    };

    scheduleNext();
  }

  async function handleFixItem(id: string) {
    if (checkingAll() || checkingById()[id] || fixingById()[id] || waitingById()[id]) return;
    if (id === "art" && savingArtKey()) return;
    stopPoll(id);
    setBannerError(null);
    setFeedback(id, null);
    setFixing(id, true);

    const beforeStatus = report()?.items.find((item) => item.id === id)?.status ?? null;
    const res = await SetupHealthApi.fix(id);
    if (disposed) return;
    setFixing(id, false);

    if (res.status === "error") {
      setFeedback(id, {
        kind: "error",
        message: res.error.message?.trim() || "That fix did not work. Please try again.",
      });
      return;
    }

    const reply = res.data;
    setReport(reply.report);

    if (reply.state === "done") {
      if (reply.message?.trim()) {
        setFeedback(id, { kind: "done", message: reply.message });
      }
      return;
    }

    if (reply.state === "failed") {
      setFeedback(id, {
        kind: "error",
        message: reply.message?.trim() || "That fix did not work. Please try again.",
      });
      return;
    }

    if (reply.state === "waitingOnPc") {
      const baseline =
        reply.report.items.find((item) => item.id === id)?.status ?? beforeStatus;
      setFeedback(id, {
        kind: "waiting",
        message:
          reply.message?.trim() || "Waiting for this PC. Checking automatically...",
      });
      startWaitingPoll(id, baseline);
    }
  }

  async function handleSaveArtKey(rawKey: string) {
    if (savingArtKey() || checkingAll() || checkingById().art || fixingById().art) return;
    const trimmed = rawKey.trim();
    if (!trimmed) {
      setArtKeyError("Paste a SteamGridDB API key first.");
      return;
    }

    setArtKeyError(null);
    setSavingArtKey(true);
    const saveRes = await Apollo.setSteamGridDbKey(trimmed);
    if (disposed) return;

    if (saveRes.status === "error") {
      setSavingArtKey(false);
      setArtKeyError(saveRes.error || "Could not verify that SteamGridDB key. Please check it and try again.");
      return;
    }

    setChecking("art", true);
    const checkRes = await SetupHealthApi.check("art");
    if (disposed) return;
    setChecking("art", false);
    setSavingArtKey(false);

    if (checkRes.status === "ok") {
      setReport(checkRes.data);
      setFeedback("art", { kind: "done", message: "SteamGridDB API key saved." });
    } else {
      setArtKeyError(
        checkRes.error.message?.trim() ||
          "Key saved, but could not refresh the Game art check.",
      );
    }
  }

  async function handleOpenLink(url: string) {
    setBannerError(null);
    try {
      if (isSettingsUri(url)) {
        const res = await Health.openHelpLink(url);
        if (res.status === "error") {
          setBannerError("Could not open Windows Settings. Please open it from the Start menu.");
        }
        return;
      }
      await openUrl(url);
    } catch {
      setBannerError("Could not open that link in your browser.");
    }
  }

  const stats = createMemo(() => {
    const r = report();
    return r ? computeSummary(r) : null;
  });

  const partitioned = createMemo(() => {
    const r = report();
    if (!r) return { optional: [] as Item[], required: [] as Item[] };
    return partitionFilteredItems(r.items, filter());
  });

  const isRowBusy = (id: string) =>
    checkingAll() ||
    !!checkingById()[id] ||
    !!fixingById()[id] ||
    (id === "art" && savingArtKey());

  const emptyMessage = () => {
    const r = report();
    if (!r || r.items.length === 0) {
      return "No setup or health checks are available on this PC yet.";
    }
    if (filter() === "attention") {
      return "Nothing needs attention right now. Everything active is ready.";
    }
    if (filter() === "optional") {
      return "No optional extras are available on this PC.";
    }
    return "No checks match this filter.";
  };

  return (
    <div class="d-body shl-page">
      <PageHead
        title="Setup and health"
        sub="Everything Kynthos relies on for streaming, remote access, and optional extras on this PC."
        time="day"
      />
      <div class="shl-inner">

        <Seg value={tab()} options={TABS} onChange={setTab} />

        <Show when={bannerError()}>
          {(err) => (
            <div class="shl-note warn" role="alert">
              {err()}
            </div>
          )}
        </Show>

        <Show when={tab() === "unlock"}>
          <UnlockTab />
        </Show>
        <Show when={tab() === "wol"}>
          <GuideTab guide={GUIDES.wol} onOpenLink={(url) => void handleOpenLink(url)} />
        </Show>
        <Show when={tab() === "tailscale"}>
          <GuideTab guide={GUIDES.tailscale} onOpenLink={(url) => void handleOpenLink(url)} />
        </Show>

        <Show when={tab() === "checks" && loading() && !report()}>
          <div class="shl-state-card" role="status" aria-live="polite">
            <div class="shl-state-row">
              <span class="shl-spinner" aria-hidden="true" />
              <span>Checking this PC...</span>
            </div>
            <span>Looking at streaming, network, and optional extras.</span>
          </div>
        </Show>

        <Show when={tab() === "checks" && !loading() && !report() && loadError()}>
          {(err) => (
            <div class="shl-state-card" role="alert">
              <div class="shl-state-row">Could not load Setup and health</div>
              <span>{err()}</span>
              <button type="button" class="d-btn primary sm" onClick={() => void loadInitial()}>
                Try again
              </button>
            </div>
          )}
        </Show>

        <Show when={tab() === "checks" && report()}>
          {(rep) => (
            <>
              <SummaryHeader
                report={rep()}
                checkingAll={checkingAll()}
                onCheckAll={() => void handleCheckAll()}
              />

              <div class="shl-filters" role="group" aria-label="Filter checks">
                <button
                  type="button"
                  class={`shl-filter-btn ${filter() === "all" ? "on" : ""}`}
                  aria-pressed={filter() === "all"}
                  onClick={() => setFilter("all")}
                >
                  All ({rep().items.length})
                </button>
                <button
                  type="button"
                  class={`shl-filter-btn ${filter() === "attention" ? "on" : ""}`}
                  aria-pressed={filter() === "attention"}
                  onClick={() => setFilter("attention")}
                >
                  Needs attention ({stats()?.attentionCount ?? 0})
                </button>
                <button
                  type="button"
                  class={`shl-filter-btn ${filter() === "optional" ? "on" : ""}`}
                  aria-pressed={filter() === "optional"}
                  onClick={() => setFilter("optional")}
                >
                  Optional extras ({stats()?.optionalItems.length ?? 0})
                </button>
              </div>

              <Show
                when={partitioned().required.length > 0 || partitioned().optional.length > 0}
                fallback={<div class="shl-state-card">{emptyMessage()}</div>}
              >
                <Show when={partitioned().required.length > 0}>
                  <div class="shl-list">
                    <For each={partitioned().required}>
                      {(item) => (
                        <HealthRow
                          item={item}
                          open={expandedId() === item.id}
                          busy={isRowBusy(item.id)}
                          checking={checkingAll() || !!checkingById()[item.id]}
                          fixing={!!fixingById()[item.id]}
                          waitingOnPc={!!waitingById()[item.id]}
                          feedback={feedbackById()[item.id]}
                          savingArtKey={item.id === "art" && savingArtKey()}
                          artKeyError={item.id === "art" ? artKeyError() : null}
                          onToggle={() =>
                            setExpandedId((cur) => (cur === item.id ? null : item.id))
                          }
                          onCheck={() => void handleCheckItem(item.id)}
                          onFix={() => void handleFixItem(item.id)}
                          onOpenLink={(url) => void handleOpenLink(url)}
                          onSaveArtKey={(key) => void handleSaveArtKey(key)}
                        />
                      )}
                    </For>
                  </div>
                </Show>

                <Show when={partitioned().optional.length > 0}>
                  <div class="shl-group-label">Optional extras</div>
                  <div class="shl-list">
                    <For each={partitioned().optional}>
                      {(item) => (
                        <HealthRow
                          item={item}
                          open={expandedId() === item.id}
                          busy={isRowBusy(item.id)}
                          checking={checkingAll() || !!checkingById()[item.id]}
                          fixing={!!fixingById()[item.id]}
                          waitingOnPc={!!waitingById()[item.id]}
                          feedback={feedbackById()[item.id]}
                          savingArtKey={item.id === "art" && savingArtKey()}
                          artKeyError={item.id === "art" ? artKeyError() : null}
                          onToggle={() =>
                            setExpandedId((cur) => (cur === item.id ? null : item.id))
                          }
                          onCheck={() => void handleCheckItem(item.id)}
                          onFix={() => void handleFixItem(item.id)}
                          onOpenLink={(url) => void handleOpenLink(url)}
                          onSaveArtKey={(key) => void handleSaveArtKey(key)}
                        />
                      )}
                    </For>
                  </div>
                </Show>
              </Show>
            </>
          )}
        </Show>
      </div>
    </div>
  );
}
