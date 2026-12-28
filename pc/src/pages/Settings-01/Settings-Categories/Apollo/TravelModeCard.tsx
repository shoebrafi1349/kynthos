import { createSignal, For, onMount, Show } from "solid-js";
import type { JSX } from "solid-js";
import { TravelMode, type TravelModeState } from "../../../../api/travel/api";
import { formatSinceTime, plainTravelError } from "../../../../helpers/healthHelp";
import { PlainWords } from "../../../../helpers/plainWords";
import "../../../Setup/setup.css";

/**
 * Settings > Streaming host: the Travel mode switch (round-17-offline-and-new.html, 3b). One toggle, the
 * list of what it changes (from the backend, so it is never out of date) and when it was turned on.
 */
export default function TravelModeCard(): JSX.Element {
  const w = PlainWords.travel;
  const [state, setState] = createSignal<TravelModeState | null>(null);
  const [busy, setBusy] = createSignal(false);
  const [message, setMessage] = createSignal<string | null>(null);

  /** Reads the state. `keepMessage` leaves an error already on screen alone (the refresh after a failed switch). */
  async function load(keepMessage = false) {
    const r = await TravelMode.get();
    if (r.status === "ok") {
      setState(r.data);
      return;
    }
    if (!keepMessage) setMessage(plainTravelError(r.error, w.loadFailed));
  }

  onMount(() => void load());

  async function retryLoad() {
    setBusy(true);
    setMessage(null);
    await load();
    setBusy(false);
  }

  async function toggle() {
    const current = state();
    if (!current || busy()) return;
    setBusy(true);
    setMessage(null);
    const r = await TravelMode.set(!current.enabled);
    if (r.status === "ok") {
      setState(r.data);
    } else {
      setMessage(plainTravelError(r.error, w.setFailed));
      await load(true);
    }
    setBusy(false);
  }

  const enabled = () => state()?.enabled === true;
  const since = () => formatSinceTime(state()?.sinceIso);

  return (
    <div class="bg-background-30 border border-secondary-20 rounded-xl p-5 flex flex-col gap-4">
      <div class="flex items-center justify-between gap-4">
        <div>
          <h3 class="text-lg font-semibold text-text">{w.title}</h3>
          <p class="text-sm text-muted">{w.body}</p>
        </div>
        <div class="flex items-center gap-3">
          <Show when={busy()}>
            <span class="d-tiny" aria-live="polite">
              {enabled() ? w.busyOff : w.busyOn}
            </span>
          </Show>
          <Show when={!state() && !busy()}>
            <button type="button" class="d-btn" onClick={() => void retryLoad()}>
              {w.retry}
            </button>
          </Show>
          <button
            type="button"
            role="switch"
            aria-checked={enabled()}
            aria-busy={busy()}
            aria-label={w.title}
            class={`d-toggle ${enabled() ? "on" : ""}`}
            disabled={!state() || busy()}
            onClick={() => void toggle()}
          />
        </div>
      </div>
      <Show when={message()}>
        <div class="d-tiny s-bad" role="alert">
          {message()}
        </div>
      </Show>
      <Show when={state()?.note}>
        {(note) => <div class="d-tiny">{note()}</div>}
      </Show>
      <Show when={(state()?.effects.length ?? 0) > 0}>
        <div class="grid grid-cols-1 md:grid-cols-2 gap-2">
          <For each={state()!.effects}>
            {(effect) => (
              <span class="flex flex-col gap-0.5 px-3 py-2 rounded-lg border border-secondary-20 text-sm text-muted">
                {effect.label}
                <b class="text-text font-semibold">{`${effect.from} → ${effect.to}`}</b>
              </span>
            )}
          </For>
        </div>
      </Show>
      <Show when={enabled()}>
        <div class="flex flex-wrap gap-2">
          <Show when={since()}>{(time) => <span class="d-chip">{w.chipSince(time())}</span>}</Show>
          <span class="d-chip ok">{w.chipRestore}</span>
        </div>
      </Show>
    </div>
  );
}
