import { createSignal, For, onCleanup, onMount, Show, type JSX } from "solid-js";
import {
  commands,
  type DisplayState,
  type LaptopState,
  type VolumeState,
} from "../../bindings";
import { Toggle } from "../../components/Kynthos/Parts";

const VOLUME_DELAY_MS = 150;
const SCALE_CHOICES: readonly number[] = [0, 100, 125, 150, 175, 200];

function message(e: unknown): string {
  return e instanceof Error ? e.message : "Something went wrong.";
}

export default function LaptopCard(): JSX.Element {
  const [laptop, setLaptop] = createSignal<LaptopState | null>(null);
  const [volume, setVolume] = createSignal<VolumeState | null>(null);
  const [display, setDisplay] = createSignal<DisplayState | null>(null);
  const [busy, setBusy] = createSignal(false);
  const [laptopError, setLaptopError] = createSignal<string | null>(null);
  const [soundError, setSoundError] = createSignal<string | null>(null);
  const [displayError, setDisplayError] = createSignal<string | null>(null);
  let volumeTimer: number | undefined;

  onMount(async () => {
    try {
      const l = await commands.kynthosLaptopGet();
      if (l.status === "ok") setLaptop(l.data);
    } catch {
      // Not a laptop: the two rows stay hidden.
    }
    try {
      const v = await commands.kynthosVolumeGet();
      if (v.status === "ok") setVolume(v.data);
      else setSoundError(v.error);
    } catch (e) {
      setSoundError(message(e));
    }
    try {
      const d = await commands.kynthosDisplayGet();
      if (d.status === "ok") setDisplay(d.data);
      else setDisplayError(d.error);
    } catch (e) {
      setDisplayError(message(e));
    }
  });

  onCleanup(() => window.clearTimeout(volumeTimer));

  async function changeLaptop(screenOn: boolean | null, keyboardOn: boolean | null) {
    setBusy(true);
    setLaptopError(null);
    try {
      const res = await commands.kynthosLaptopSet(screenOn, keyboardOn);
      if (res.status === "ok") {
        setLaptop(res.data);
        setLaptopError(res.data.refused);
      } else {
        setLaptopError(res.error);
      }
    } catch (e) {
      setLaptopError(message(e));
    }
    setBusy(false);
  }

  async function sendVolume(level: number | null, muted: boolean | null) {
    setSoundError(null);
    try {
      const res = await commands.kynthosVolumeSet(level, muted);
      if (res.status === "ok") setVolume(res.data);
      else setSoundError(res.error);
    } catch (e) {
      setSoundError(message(e));
    }
  }

  function onSlide(level: number) {
    const current = volume();
    if (current) setVolume({ ...current, level });
    window.clearTimeout(volumeTimer);
    volumeTimer = window.setTimeout(() => void sendVolume(level, null), VOLUME_DELAY_MS);
  }

  async function changeScale(scale: number) {
    setBusy(true);
    setDisplayError(null);
    try {
      const res = await commands.kynthosDisplaySet(scale);
      if (res.status === "ok") setDisplay(res.data);
      else setDisplayError(res.error);
    } catch (e) {
      setDisplayError(message(e));
    }
    setBusy(false);
  }

  const currentScale = () => display()?.displays[0]?.scale ?? 0;

  return (
    <div class="d-card tpc-card">
      <div class="tpc-card-h">
        <span class="d-title">Laptop and sound</span>
      </div>

      <Show when={laptop()}>
        {(l) => (
          <>
            <div class="tpc-row">
              <div>Laptop screen</div>
              <div class="tpc-v">
                <span class="d-chip ghost">{l().screen_on ? "On" : "Off"}</span>
                <Toggle
                  on={l().screen_on}
                  disabled={busy()}
                  label="Laptop screen"
                  onChange={(on) => void changeLaptop(on, null)}
                />
              </div>
            </div>
            <div class="tpc-row">
              <div>Built-in keyboard</div>
              <div class="tpc-v">
                <span class="d-chip ghost">{l().keyboard_on ? "On" : "Off"}</span>
                <Toggle
                  on={l().keyboard_on}
                  disabled={busy()}
                  label="Built-in keyboard"
                  onChange={(on) => void changeLaptop(null, on)}
                />
              </div>
            </div>
            <Show when={l().restart_needed}>
              <small class="tpc-sub">Changes after a restart</small>
            </Show>
            <Show when={l().setup_needed}>
              <small class="tpc-sub">The keyboard switch needs a one-time setup on this PC first.</small>
            </Show>
            <Show when={laptopError()}>
              <div class="tpc-callout warn">{laptopError()}</div>
            </Show>
          </>
        )}
      </Show>

      <div class="tpc-row">
        <div>Volume</div>
        <div class="tpc-v">
          <input
            type="range"
            min="0"
            max="100"
            aria-label="Volume"
            disabled={volume() == null}
            value={volume()?.level ?? 0}
            onInput={(e) => onSlide(Number(e.currentTarget.value))}
          />
          <span>{volume()?.level ?? "-"}</span>
          <button
            type="button"
            class="d-btn sm ghost"
            disabled={volume() == null}
            onClick={() => void sendVolume(null, !volume()?.muted)}
          >
            {volume()?.muted ? "Unmute" : "Mute"}
          </button>
        </div>
      </div>
      <Show when={soundError()}>
        <div class="tpc-callout warn">{soundError()}</div>
      </Show>

      <div class="tpc-row">
        <div>Scaling and display</div>
        <div class="tpc-v">
          <select
            aria-label="Display scaling"
            disabled={busy() || display() == null}
            value={SCALE_CHOICES.includes(currentScale()) ? currentScale() : 0}
            onChange={(e) => void changeScale(Number(e.currentTarget.value))}
          >
            <For each={SCALE_CHOICES}>
              {(s) => <option value={s}>{s === 0 ? "Recommended" : `${s}%`}</option>}
            </For>
          </select>
        </div>
      </div>
      <Show when={displayError()}>
        <div class="tpc-callout warn">{displayError()}</div>
      </Show>
    </div>
  );
}
