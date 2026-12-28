import { createMemo, createSignal, For, onCleanup, onMount } from "solid-js";
import { useToast } from "solid-notifications";
import { commands } from "../../bindings";
import { AppsStore } from "../../stores/apps";
import { KynthosStore } from "../../stores/kynthos";
import { LightsStore } from "../../stores/lights";
import { StreamingStore } from "../../stores/streaming";

/** Sticky bottom bar shown during Play page Select mode to bulk-update picked games. */
export default function BulkEditBar(props: {
  selectedKeys: string[];
  onApplied: () => void;
}) {
  const { notify } = useToast();
  const [sharper, setSharper] = createSignal("");
  const [stream, setStream] = createSignal("");
  const [lights, setLights] = createSignal("");
  const [coll, setColl] = createSignal("");
  const [busy, setBusy] = createSignal(false);

  onMount(() => {
    LightsStore.init();
    onCleanup(() => LightsStore.dispose());
  });

  const lightProfiles = createMemo(() =>
    (LightsStore.state()?.profiles ?? []).filter((p) => p.id !== "off"),
  );

  async function apply() {
    const ids = props.selectedKeys;
    if (ids.length === 0 || busy()) return;

    const boost = sharper() ? Number(sharper()) : null;
    const streamProfile = stream() || null;
    const lightMode = lights() || null;

    let addCollection: string | null = null;
    let removeCollection: string | null = null;
    if (coll().startsWith("add:")) {
      addCollection = coll().slice(4);
    } else if (coll().startsWith("rem:")) {
      removeCollection = coll().slice(4);
    }

    if (
      boost === null &&
      streamProfile === null &&
      lightMode === null &&
      addCollection === null &&
      removeCollection === null
    ) {
      notify("Pick at least one change to apply.", { type: "info" });
      return;
    }

    setBusy(true);
    const res = await commands.libraryBulkApply(
      ids,
      boost,
      streamProfile,
      lightMode,
      addCollection,
      removeCollection,
    );
    setBusy(false);

    if (res.status === "error") {
      notify(res.error, { type: "error" });
      return;
    }

    setSharper("");
    setStream("");
    setLights("");
    setColl("");
    await Promise.all([
      KynthosStore.refreshCollections(),
      AppsStore.refresh(),
      StreamingStore.refresh(),
      LightsStore.refresh(),
    ]);
    const count = res.data;
    notify(
      count === 0
        ? "No changes needed"
        : `Updated ${count} ${count === 1 ? "game" : "games"}`,
      { type: "success" },
    );
    props.onApplied();
  }

  return (
    <div class="pl-bulk-bar" role="region" aria-label="Bulk edit selected games">
      <div class="pl-bulk-summary">
        <strong>{props.selectedKeys.length} selected</strong>
        <small>Update picked games</small>
      </div>

      <div class="pl-bulk-field">
        <label for="bulk-sharper">Sharper picture</label>
        <select
          id="bulk-sharper"
          class="d-input pl-bulk-select"
          value={sharper()}
          onChange={(e) => setSharper(e.currentTarget.value)}
        >
          <option value="">No change</option>
          <option value="100">100%</option>
          <option value="130">130%</option>
          <option value="150">150%</option>
        </select>
      </div>

      <div class="pl-bulk-field">
        <label for="bulk-stream">Stream quality</label>
        <select
          id="bulk-stream"
          class="d-input pl-bulk-select"
          value={stream()}
          onChange={(e) => setStream(e.currentTarget.value)}
        >
          <option value="">No change</option>
          <option value="phone">Phone decides</option>
          <option value="very_good">Very good</option>
          <option value="good">Good</option>
          <option value="ok">OK</option>
          <option value="poor">Poor</option>
          <option value="very_poor">Very poor</option>
        </select>
      </div>

      <div class="pl-bulk-field">
        <label for="bulk-lights">Lights</label>
        <select
          id="bulk-lights"
          class="d-input pl-bulk-select"
          value={lights()}
          onChange={(e) => setLights(e.currentTarget.value)}
        >
          <option value="">No change</option>
          <option value="auto">Match game art</option>
          <For each={lightProfiles()}>
            {(p) => <option value={`profile:${p.id}`}>{p.name}</option>}
          </For>
          <option value="off">Lights off</option>
        </select>
      </div>

      <div class="pl-bulk-field">
        <label for="bulk-collection">Collection</label>
        <select
          id="bulk-collection"
          class="d-input pl-bulk-select"
          value={coll()}
          onChange={(e) => setColl(e.currentTarget.value)}
        >
          <option value="">No change</option>
          <For each={KynthosStore.collections()}>
            {(c) => <option value={`add:${c.id}`}>Add to {c.name}</option>}
          </For>
          <For each={KynthosStore.collections()}>
            {(c) => <option value={`rem:${c.id}`}>Remove from {c.name}</option>}
          </For>
        </select>
      </div>

      <button
        type="button"
        class="d-btn primary sm"
        style={{ "margin-left": "auto" }}
        disabled={props.selectedKeys.length === 0 || busy()}
        onClick={() => void apply()}
      >
        Apply to {props.selectedKeys.length}
      </button>
    </div>
  );
}
