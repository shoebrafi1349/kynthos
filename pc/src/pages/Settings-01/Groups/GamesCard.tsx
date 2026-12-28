import { createEffect, createSignal, on, Show, type JSX } from "solid-js";
import { useToast } from "solid-notifications";
import {
  checkedTimeLabel,
  foldersSummary,
  hiddenSummary,
  storesSummary,
} from "../../../helpers/discoveryLogic";
import { DiscoveryStore } from "../../../stores/discovery";
import { activeDrawer } from "./SettingsDrawers";
import "../../../styles/discovery.css";

/** Settings > Games summary card that opens the Games drawer and runs manual scans. */
export default function GamesCard(props: {
  onOpenDrawer: (drawer: "games") => void;
}): JSX.Element {
  const { notify } = useToast();
  const [scanBusy, setScanBusy] = createSignal(false);

  async function refreshAll() {
    await Promise.all([
      DiscoveryStore.refreshSettings(),
      DiscoveryStore.refreshState(),
    ]);
  }

  createEffect(on(activeDrawer, () => void refreshAll()));

  const settings = () => DiscoveryStore.settings();
  const state = () => DiscoveryStore.state();
  const scanning = () => scanBusy() || Boolean(state()?.scanning);

  async function runScan() {
    if (scanning()) return;
    setScanBusy(true);
    const res = await DiscoveryStore.scan();
    setScanBusy(false);
    if (res.status === "error") {
      notify(res.error.message || "Could not check for games right now.", { type: "error" });
    }
  }

  function handleRowKey(e: KeyboardEvent) {
    if (e.key === "Enter" || e.key === " ") {
      e.preventDefault();
      props.onOpenDrawer("games");
    }
  }

  return (
    <div class="sp-card gs-card">
      <div class="sp-card-title">
        <h3>Games</h3>
        <button
          type="button"
          class="d-link"
          onClick={() => props.onOpenDrawer("games")}
        >
          Manage ›
        </button>
      </div>

      <div
        class="sp-row sp-tap"
        role="button"
        tabindex={0}
        onClick={() => props.onOpenDrawer("games")}
        onKeyDown={handleRowKey}
      >
        <div>
          Game stores
          <small>Where Kynthos looks for installed games</small>
        </div>
        <span class="sp-v">
          {settings() ? storesSummary(settings()!.stores) : "Checking..."} ›
        </span>
      </div>

      <div
        class="sp-row sp-tap"
        role="button"
        tabindex={0}
        onClick={() => props.onOpenDrawer("games")}
        onKeyDown={handleRowKey}
      >
        <div>
          Custom folders
          <small>Extra folders on your PC with games</small>
        </div>
        <span class="sp-v">
          {settings() ? foldersSummary(settings()!.folders) : "Checking..."} ›
        </span>
      </div>

      <div
        class="sp-row sp-tap"
        role="button"
        tabindex={0}
        onClick={() => props.onOpenDrawer("games")}
        onKeyDown={handleRowKey}
      >
        <div>
          Hidden finds
          <small>Games you asked Kynthos not to suggest</small>
        </div>
        <span class="sp-v">
          {settings() ? hiddenSummary(settings()!.hidden) : "Checking..."} ›
        </span>
      </div>

      <div class="sp-row">
        <div>
          Check for games
          <small>{checkedTimeLabel(state()?.last_scan, scanning())}</small>
        </div>
        <button
          type="button"
          class="d-btn sm"
          disabled={scanning()}
          onClick={() => void runScan()}
        >
          <Show when={scanning()} fallback="Check for games">
            <span class="fd-spinner" aria-hidden="true" /> Checking...
          </Show>
        </button>
      </div>
    </div>
  );
}
