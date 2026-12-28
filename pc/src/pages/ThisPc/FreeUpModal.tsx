import { createMemo, createSignal, For, onMount, Show, type JSX } from "solid-js";
import { commands, type StoragePlanGame } from "../../bindings";
import { KynthosStore, gb } from "../../stores/kynthos";
import { lastPlayedText } from "../../helpers/upSince";

interface FreeUpModalProps {
  onClose: () => void;
}

export default function FreeUpModal(props: FreeUpModalProps): JSX.Element {
  const [games, setGames] = createSignal<StoragePlanGame[]>([]);
  const [checked, setChecked] = createSignal<ReadonlySet<string>>(new Set());
  const [loading, setLoading] = createSignal(true);
  const [loadError, setLoadError] = createSignal<string | null>(null);
  const [confirming, setConfirming] = createSignal(false);
  const [running, setRunning] = createSignal(false);
  const [progress, setProgress] = createSignal("");
  const [errors, setErrors] = createSignal<string[]>([]);

  async function load() {
    setLoading(true);
    setLoadError(null);
    try {
      const res = await commands.kynthosStoragePlan();
      if (res.status === "ok") {
        setGames(res.data.games);
        setChecked(new Set(res.data.games.filter((g) => g.picked).map((g) => g.game_key)));
      } else {
        setLoadError(res.error);
      }
    } catch (e) {
      setLoadError(e instanceof Error ? e.message : "Could not read the games.");
    }
    setLoading(false);
  }

  onMount(() => void load());

  const removable = (g: StoragePlanGame) => g.refused == null && g.folder != null;
  const picked = createMemo(() => games().filter((g) => checked().has(g.game_key) && removable(g)));
  const freed = createMemo(() => picked().reduce((sum, g) => sum + g.size_bytes, 0));

  function toggle(key: string) {
    const next = new Set(checked());
    if (next.has(key)) next.delete(key);
    else next.add(key);
    setChecked(next);
    setConfirming(false);
  }

  async function removeAll() {
    setRunning(true);
    setErrors([]);
    const failed: string[] = [];
    const list = picked();
    for (const [i, g] of list.entries()) {
      setProgress(`Removing ${g.title} (${i + 1} of ${list.length})`);
      try {
        const res = await commands.kynthosUninstall(g.game_key, g.folder ?? "", false);
        if (res.status === "error") failed.push(`${g.title}: ${res.error}`);
      } catch (e) {
        failed.push(`${g.title}: ${e instanceof Error ? e.message : "could not be removed"}`);
      }
    }
    setErrors(failed);
    setProgress("");
    setConfirming(false);
    await load();
    await KynthosStore.refreshPc();
    setRunning(false);
  }

  return (
    <div
      class="tpc-modal-backdrop"
      onClick={(e) => {
        if (e.target === e.currentTarget && !running()) props.onClose();
      }}
    >
      <div class="tpc-modal">
        <div class="d-row d-between">
          <span class="d-title">Free up space</span>
          <Show when={!running()}>
            <button type="button" class="d-link" onClick={() => props.onClose()}>
              Close
            </button>
          </Show>
        </div>

        <Show when={loading()}>
          <div class="tpc-muted">Reading your games...</div>
        </Show>
        <Show when={loadError()}>
          <div class="tpc-callout warn">{loadError()}</div>
        </Show>

        <div class="tpc-free-list">
          <For each={games()}>
            {(g) => (
              <label class={`tpc-free-row ${removable(g) ? "" : "disabled"}`}>
                <input
                  type="checkbox"
                  checked={checked().has(g.game_key) && removable(g)}
                  disabled={!removable(g) || running()}
                  onChange={() => toggle(g.game_key)}
                />
                <span class="tpc-free-name">
                  {g.title}
                  <small class="tpc-sub">
                    {g.refused ?? `${gb(g.size_bytes)}, ${lastPlayedText(g.last_played)}`}
                  </small>
                </span>
              </label>
            )}
          </For>
        </div>

        <Show when={!loading() && games().length > 0}>
          <div class="tpc-muted">Removing the checked games frees {gb(freed())}</div>
        </Show>
        <Show when={progress()}>
          <div class="tpc-callout info">{progress()}</div>
        </Show>
        <For each={errors()}>{(msg) => <div class="tpc-callout warn">{msg}</div>}</For>

        <div class="d-row tpc-modal-actions">
          <Show
            when={confirming()}
            fallback={
              <button
                type="button"
                class="d-btn primary sm"
                disabled={picked().length === 0 || running()}
                onClick={() => setConfirming(true)}
              >
                Remove
              </button>
            }
          >
            <span class="tpc-muted">Remove {picked().length} game(s)? Your saves are kept.</span>
            <button type="button" class="d-btn sm ghost" disabled={running()} onClick={() => setConfirming(false)}>
              Cancel
            </button>
            <button type="button" class="d-btn primary sm" disabled={running()} onClick={() => void removeAll()}>
              {running() ? "Removing..." : "Yes, remove"}
            </button>
          </Show>
        </div>
      </div>
    </div>
  );
}
