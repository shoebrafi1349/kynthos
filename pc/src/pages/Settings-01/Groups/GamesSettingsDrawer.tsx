import { createMemo, createSignal, For, onMount, Show, type JSX } from "solid-js";
import { open as openDialog } from "@tauri-apps/plugin-dialog";
import { Plus } from "lucide-solid";
import { useToast } from "solid-notifications";
import type { StoreId } from "../../../api/discovery/types";
import { Toggle } from "../../../components/Kynthos/Parts";
import {
  checkedTimeLabel,
  isValidFolderPath,
  sortStores,
  storeLabel,
} from "../../../helpers/discoveryLogic";
import { DiscoveryStore } from "../../../stores/discovery";
import "../../../styles/discovery.css";

/** Drawer content for Settings > Games: stores, custom folders, hidden finds, and scan. */
export default function GamesSettingsDrawer(): JSX.Element {
  const { notify } = useToast();
  const [scanBusy, setScanBusy] = createSignal(false);
  const [folderBusy, setFolderBusy] = createSignal(false);
  const [hiddenBusyId, setHiddenBusyId] = createSignal<string | null>(null);

  onMount(() => {
    void DiscoveryStore.refreshSettings();
    void DiscoveryStore.refreshState();
  });

  const settings = () => DiscoveryStore.settings();
  const state = () => DiscoveryStore.state();
  const stores = createMemo(() => sortStores(settings()?.stores ?? []));
  const folders = () => settings()?.folders ?? [];
  const hidden = () => settings()?.hidden ?? [];
  const scanning = () => scanBusy() || Boolean(state()?.scanning);

  async function handleScan() {
    if (scanning()) return;
    setScanBusy(true);
    const res = await DiscoveryStore.scan();
    setScanBusy(false);
    if (res.status === "error") {
      notify(res.error.message || "Could not check for games right now.", { type: "error" });
    }
  }

  async function handleToggleStore(storeId: StoreId, enabled: boolean) {
    const res = await DiscoveryStore.setStoreEnabled(storeId, enabled);
    if (res.status === "error") {
      notify(res.error.message || "Could not update store setting.", { type: "error" });
    }
  }

  async function handleAddFolder() {
    setFolderBusy(true);
    try {
      const picked = await openDialog({
        directory: true,
        multiple: false,
        title: "Choose a games folder",
      });
      if (typeof picked === "string" && isValidFolderPath(picked)) {
        const res = await DiscoveryStore.addFolder(picked.trim());
        if (res.status === "error") {
          notify(res.error.message || "Could not add that folder.", { type: "error" });
        }
      }
    } catch (err: unknown) {
      const msg = err instanceof Error ? err.message : String(err);
      notify(msg || "Could not open the folder picker.", { type: "error" });
    } finally {
      setFolderBusy(false);
    }
  }

  async function handleRemoveFolder(folder: string) {
    setFolderBusy(true);
    const res = await DiscoveryStore.removeFolder(folder);
    setFolderBusy(false);
    if (res.status === "error") {
      notify(res.error.message || "Could not remove that folder.", { type: "error" });
    }
  }

  async function handleRestoreHidden(id: string, title: string) {
    setHiddenBusyId(id);
    const res = await DiscoveryStore.restoreHidden(id);
    setHiddenBusyId(null);
    if (res.status === "error") {
      notify(res.error.message || "Could not restore that game.", { type: "error" });
      return;
    }
    notify(`Kynthos will ask about ${title} at the next check.`, { type: "info" });
  }

  return (
    <div class="gs-drawer">
      <div class="gs-section">
        <div class="gs-section-head">
          <div>
            <div class="gs-section-title">Check for games</div>
            <div class="gs-row-sub">{checkedTimeLabel(state()?.last_scan, scanning())}</div>
          </div>
          <button
            type="button"
            class="d-btn primary sm"
            disabled={scanning()}
            onClick={() => void handleScan()}
          >
            <Show when={scanning()} fallback="Check for games">
              <span class="fd-spinner" aria-hidden="true" /> Checking...
            </Show>
          </button>
        </div>
      </div>

      <div class="gs-section">
        <div class="gs-section-head">
          <div class="gs-section-title">Game stores</div>
        </div>
        <Show
          when={stores().length > 0}
          fallback={<div class="d-tiny">Loading game stores...</div>}
        >
          <div class="gs-list">
            <For each={stores()}>
              {(store) => (
                <div class={`gs-row ${store.installed ? "" : "uninstalled"}`}>
                  <div class="gs-row-main">
                    <div class="gs-row-name">{store.name}</div>
                    <Show when={!store.installed}>
                      <div class="gs-row-sub">Not found on this PC</div>
                    </Show>
                  </div>
                  <Toggle
                    on={store.installed && store.enabled}
                    disabled={!store.installed}
                    label={store.name}
                    onChange={(val) => void handleToggleStore(store.id, val)}
                  />
                </div>
              )}
            </For>
          </div>
        </Show>
      </div>

      <div class="gs-section">
        <div class="gs-section-head">
          <div class="gs-section-title">Custom folders</div>
          <button
            type="button"
            class="d-btn sm"
            disabled={folderBusy()}
            onClick={() => void handleAddFolder()}
          >
            <Plus size={14} /> Add folder
          </button>
        </div>
        <Show
          when={folders().length > 0}
          fallback={
            <div class="d-tiny">
              No custom folders added. Each subfolder with a game program counts as a game.
            </div>
          }
        >
          <div class="gs-list">
            <For each={folders()}>
              {(folder) => (
                <div class="gs-row">
                  <div class="gs-row-main">
                    <div class="gs-row-name">{folder}</div>
                  </div>
                  <button
                    type="button"
                    class="d-btn ghost sm"
                    disabled={folderBusy()}
                    onClick={() => void handleRemoveFolder(folder)}
                  >
                    Remove
                  </button>
                </div>
              )}
            </For>
          </div>
        </Show>
      </div>

      <div class="gs-section">
        <div class="gs-section-head">
          <div class="gs-section-title">Hidden finds</div>
        </div>
        <Show
          when={hidden().length > 0}
          fallback={
            <div class="d-tiny">
              Nothing hidden. Games you mark as Never ask appear here.
            </div>
          }
        >
          <div class="gs-list">
            <For each={hidden()}>
              {(item) => (
                <div class="gs-row">
                  <div class="gs-row-main">
                    <div class="gs-row-name">{item.title}</div>
                    <div class="gs-row-sub">{storeLabel(item.store)}</div>
                  </div>
                  <button
                    type="button"
                    class="d-btn ghost sm"
                    disabled={hiddenBusyId() === item.id}
                    onClick={() => void handleRestoreHidden(item.id, item.title)}
                  >
                    {hiddenBusyId() === item.id ? "Restoring..." : "Undo"}
                  </button>
                </div>
              )}
            </For>
          </div>
        </Show>
      </div>
    </div>
  );
}
