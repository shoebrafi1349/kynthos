import { createMemo, createSignal, For, onMount, Show } from "solid-js";
import { useNavigate } from "@solidjs/router";
import { useToast } from "solid-notifications";
import { commands } from "../../bindings";
import type { AddProgress } from "../../api/discovery/types";
import {
  isNoHostError,
  splitVisibleFinds,
  visibleFinds,
} from "../../helpers/discoveryLogic";
import { KynthosStore } from "../../stores/kynthos";
import { DiscoveryStore } from "../../stores/discovery";
import AddingGameRow from "./AddingGameRow";
import FoundGameRow from "./FoundGameRow";
import "../../styles/discovery.css";

/** Card on the Play page showing games found on this PC and live add progress. */
export default function FoundGamesCard() {
  const navigate = useNavigate();
  const { notify } = useToast();
  const [expanded, setExpanded] = createSignal(false);
  const [busyId, setBusyId] = createSignal<string | null>(null);

  onMount(() => {
    void DiscoveryStore.refreshState();
  });

  const state = () => DiscoveryStore.state();
  const adding = () => state()?.adding ?? [];
  const finds = createMemo(() => visibleFinds(state()));
  const split = createMemo(() => splitVisibleFinds(finds(), expanded()));
  const hostReady = () => state()?.host_ready ?? true;
  const hasContent = () => adding().length > 0 || finds().length > 0;

  async function handleAdd(id: string) {
    setBusyId(id);
    const res = await DiscoveryStore.addGame(id);
    setBusyId(null);
    if (res.status === "error") {
      if (isNoHostError(res.error)) {
        notify(res.error.message || "Set up the streaming host first.", { type: "info" });
        void DiscoveryStore.refreshState();
        return;
      }
      notify(res.error.message || "Could not add that game.", { type: "error" });
    }
  }

  async function handleNotNow(id: string) {
    setBusyId(id);
    const res = await DiscoveryStore.notNow(id);
    setBusyId(null);
    if (res.status === "error") {
      notify(res.error.message || "Could not hide that game for now.", { type: "error" });
    }
  }

  async function handleNeverAsk(id: string) {
    setBusyId(id);
    const res = await DiscoveryStore.neverAsk(id);
    setBusyId(null);
    if (res.status === "error") {
      notify(res.error.message || "Could not update hidden finds.", { type: "error" });
      return;
    }
    notify("Moved to Hidden finds in Settings > Games", { type: "info" });
  }

  async function handlePlayNow(item: AddProgress) {
    const running = KynthosStore.session();
    if (running) {
      notify(`${running.session.app_name} is running. Quit it first.`, { type: "info" });
      return;
    }
    const key =
      item.game_key ??
      KynthosStore.games().find((g) => g.title.toLowerCase() === item.title.toLowerCase())?.key ??
      null;
    if (!key) {
      notify("This game is still finishing setup. Try again in a moment.", { type: "info" });
      return;
    }
    try {
      const r = await commands.launchGame(key);
      if (r.status === "error") {
        notify(r.error.message, { type: "error" });
      } else {
        setTimeout(() => void KynthosStore.refreshSession(), 1500);
        setTimeout(() => void KynthosStore.refreshSession(), 4000);
      }
    } catch (err: unknown) {
      const msg = err instanceof Error ? err.message : String(err);
      notify(msg, { type: "error" });
    }
  }

  const goSetupHost = () => navigate("/setup-health");

  return (
    <Show when={hasContent()}>
      <section class="fd-card" aria-label="Games found on this PC">
        <div class="fd-head">
          <span class="d-eyebrow live">
            {finds().length > 0 ? "Found on this PC" : "Adding to Kynthos"}
          </span>
          <Show when={!hostReady()}>
            <button type="button" class="d-link" onClick={goSetupHost}>
              Open Setup and health
            </button>
          </Show>
        </div>

        <div class="fd-list">
          <For each={adding()}>
            {(item) => (
              <AddingGameRow
                busy={busyId() === item.id}
                hostReady={hostReady()}
                item={item}
                onPlayNow={(it) => void handlePlayNow(it)}
                onRetry={(id) => void handleAdd(id)}
                onSetupHost={goSetupHost}
              />
            )}
          </For>

          <Show when={split().primary}>
            {(primary) => (
              <FoundGameRow
                busy={busyId() === primary().id}
                find={primary()}
                hostReady={hostReady()}
                onAdd={(id) => void handleAdd(id)}
                onNeverAsk={(id) => void handleNeverAsk(id)}
                onNotNow={(id) => void handleNotNow(id)}
                onSetupHost={goSetupHost}
              />
            )}
          </Show>

          <For each={split().extra}>
            {(find) => (
              <FoundGameRow
                busy={busyId() === find.id}
                find={find}
                hostReady={hostReady()}
                onAdd={(id) => void handleAdd(id)}
                onNeverAsk={(id) => void handleNeverAsk(id)}
                onNotNow={(id) => void handleNotNow(id)}
                onSetupHost={goSetupHost}
              />
            )}
          </For>
        </div>

        <Show when={finds().length > 1}>
          <div class="fd-more-row">
            <button
              type="button"
              class="d-btn ghost sm"
              aria-expanded={expanded()}
              onClick={() => setExpanded((prev) => !prev)}
            >
              {expanded() ? "Show fewer" : `+${split().hiddenCount} more`}
            </button>
          </div>
        </Show>
      </section>
    </Show>
  );
}
