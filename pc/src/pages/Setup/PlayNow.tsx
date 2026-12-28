import { createEffect, createMemo, createSignal, For, onMount, Show, type JSX } from "solid-js";
import { useNavigate } from "@solidjs/router";
import { Apollo } from "../../api/apollo/api";
import { Wake } from "../../api/setup/api";
import { SetupHealth as SetupHealthApi } from "../../api/setupHealth/api";
import { Unlock } from "../../api/unlock/api";
import CheckRow from "../../components/Setup/CheckRow";
import GameArtSteps from "../../components/Setup/GameArtSteps";
import Wiz from "../../components/Setup/Wiz";
import { PlainWords } from "../../helpers/plainWords";
import { SetupStore } from "../../stores/setup";
import {
  addLaterId,
  parseLaterIds,
  partitionNiceItems,
  removeLaterId,
  SETUP_LATER_STORAGE_KEY,
  type Mark,
  type NiceItemId,
} from "../../stores/setupLogic";
import { setSetupHealthTab } from "../SetupHealth/SetupHealth";

function readLaterIds(): NiceItemId[] {
  try {
    return parseLaterIds(window.localStorage.getItem(SETUP_LATER_STORAGE_KEY));
  } catch {
    return [];
  }
}

function writeLaterIds(ids: readonly NiceItemId[]): void {
  try {
    window.localStorage.setItem(SETUP_LATER_STORAGE_KEY, JSON.stringify(ids));
  } catch {
    // Ignore storage failures so the wizard never blocks finishing setup.
  }
}

const DONE_MARK: Mark = { symbol: "\u2713", tone: "ok" };
const IDLE_MARK: Mark = { symbol: "\u25CB", tone: "wait" };
const LATER_MARK: Mark = { symbol: "\u25CB", tone: "todo" };

/**
 * Last setup screen, "You can play now" (round-108-setup-for-anyone.html): lets the person open Kynthos
 * right away, or set up / defer five optional extras.
 */
export default function PlayNow(): JSX.Element {
  const w = PlainWords.playNow;
  const navigate = useNavigate();
  const [pcName, setPcName] = createSignal<string | null>(null);
  const [laterIds, setLaterIds] = createSignal<NiceItemId[]>(readLaterIds());
  const [doneApi, setDoneApi] = createSignal<Partial<Record<NiceItemId, boolean>>>({});
  const [artOpen, setArtOpen] = createSignal(false);
  const [finishing, setFinishing] = createSignal(false);

  const doneMap = createMemo<Partial<Record<NiceItemId, boolean>>>(() => ({
    ...doneApi(),
    away: SetupStore.away()?.state === "running",
  }));

  const lists = createMemo(() => partitionNiceItems(doneMap(), laterIds()));

  // If an item is already set up (e.g. finished via AwayFromHome), clear it from the saved Later list.
  createEffect(() => {
    const done = doneMap();
    const current = laterIds();
    const filtered = current.filter((id) => !done[id]);
    if (filtered.length !== current.length) {
      setLaterIds(filtered);
      writeLaterIds(filtered);
    }
  });

  onMount(() => {
    void Apollo.status().then((r) => {
      if (r.status === "ok" && r.data.host_name) setPcName(r.data.host_name);
    });
    void Apollo.steamGridDbKeySaved().then((saved) => {
      if (saved) setDoneApi((m) => ({ ...m, art: true }));
    });
    void SetupStore.refreshAway();
    void Wake.status().then((r) => {
      if (r.status === "ok" && r.data.state === "on") setDoneApi((m) => ({ ...m, wake: true }));
    });
    void Unlock.state().then((r) => {
      if (r.status === "ok" && r.data.setUp && !r.data.needsNewPassword && !r.data.partial) {
        setDoneApi((m) => ({ ...m, unlock: true }));
      }
    });
    void SetupHealthApi.list().then((r) => {
      if (r.status === "ok" && r.data.items.find((item) => item.id === "lights")?.status === "ready") {
        setDoneApi((m) => ({ ...m, lights: true }));
      }
    });
  });

  async function finishAndGo(path: string, beforeNavigate?: () => void) {
    if (finishing()) return;
    setFinishing(true);
    await SetupStore.finish();
    beforeNavigate?.();
    navigate(path);
  }

  function markLater(id: NiceItemId) {
    const next = addLaterId(laterIds(), id);
    setLaterIds(next);
    writeLaterIds(next);
    if (id === "art") setArtOpen(false);
  }

  function onArtSaved() {
    setDoneApi((m) => ({ ...m, art: true }));
    setArtOpen(false);
    const next = removeLaterId(laterIds(), "art");
    setLaterIds(next);
    writeLaterIds(next);
  }

  function openSetUp(id: NiceItemId) {
    switch (id) {
      case "art":
        setArtOpen((open) => !open);
        break;
      case "away":
        void SetupStore.openAway();
        break;
      case "wake":
        void finishAndGo("/setup-health", () => setSetupHealthTab("wol"));
        break;
      case "unlock":
        void finishAndGo("/setup-health", () => setSetupHealthTab("unlock"));
        break;
      case "lights":
        void finishAndGo("/lights");
        break;
    }
  }

  function renderNiceRow(id: NiceItemId, status: "idle" | "later" | "done"): JSX.Element {
    const copy = w.items[id];
    const mark = status === "done" ? DONE_MARK : status === "later" ? LATER_MARK : IDLE_MARK;
    const hint = status === "idle" ? `${copy.desc} (${copy.time})` : copy.desc;

    return (
      <>
        <CheckRow mark={mark} title={copy.title} hint={hint}>
          <Show
            when={status !== "done"}
            fallback={<span class="d-chip ok">{w.done}</span>}
          >
            <Show
              when={status === "later"}
              fallback={
                <div class="s-rowacts">
                  <button type="button" class="d-btn sm ghost" onClick={() => markLater(id)}>
                    {w.later}
                  </button>
                  <button type="button" class="d-btn sm" onClick={() => openSetUp(id)}>
                    {w.setUp}
                  </button>
                </div>
              }
            >
              <button type="button" class="d-btn sm ghost" onClick={() => openSetUp(id)}>
                {w.setUp}
              </button>
            </Show>
          </Show>
        </CheckRow>
        <Show when={id === "art" && artOpen() && status !== "done"}>
          <div class="s-nice-inline">
            <GameArtSteps onSaved={onArtSaved} />
          </div>
        </Show>
      </>
    );
  }

  return (
    <Wiz step={4} title={w.title} sub={w.sub(pcName())} practice={SetupStore.isPractice()}>
      <div class="s-foot" style={{ "margin-top": "0" }}>
        <button
          type="button"
          class="d-btn primary big"
          disabled={finishing()}
          onClick={() => void finishAndGo("/")}
        >
          {w.openKynthos}
        </button>
      </div>

      <div class="s-nice-head">
        <h2>{w.niceTitle}</h2>
        <span class="d-tiny">{w.niceHint}</span>
      </div>

      <Show
        when={lists().active.length > 0}
        fallback={<div class="d-tiny">{w.allMoved}</div>}
      >
        <div class="s-chk">
          <For each={lists().active}>{(entry) => renderNiceRow(entry.id, entry.status)}</For>
        </div>
      </Show>

      <Show when={lists().later.length > 0}>
        <div class="s-nice-head">
          <h2>{w.waitingTitle}</h2>
          <span class="d-tiny">{w.waitingHint}</span>
        </div>
        <div class="s-chk">
          <For each={lists().later}>{(id) => renderNiceRow(id, "later")}</For>
        </div>
      </Show>
    </Wiz>
  );
}
