import { createSignal, onCleanup, onMount, For, Show, type JSX } from "solid-js";
import { KynthosStore, gb } from "../../stores/kynthos";
import FreeUpModal from "./FreeUpModal";
import { DiskFloor } from "../../api/setup/api";
import {
  canStepFloor,
  clampFloorGb,
  floorLabel,
  stepFloorGb,
} from "../../helpers/diskFloor";

const SAVE_DELAY_MS = 500;

export default function StorageCard(): JSX.Element {
  const [freeUpOpen, setFreeUpOpen] = createSignal(false);
  const [floorGb, setFloorGb] = createSignal(50);
  const [isFloorSet, setIsFloorSet] = createSignal(false);
  let saveTimer: number | undefined;

  onMount(async () => {
    try {
      const res = await DiskFloor.get();
      if (res.status === "ok") {
        setFloorGb(clampFloorGb(res.data.floorGb));
        setIsFloorSet(res.data.isSet);
      }
    } catch {
      // Use defaults if disk floor cannot be read.
    }
  });

  async function save() {
    saveTimer = undefined;
    try {
      await DiskFloor.set(floorGb());
    } catch {
      // Ignore save error.
    }
  }

  function step(direction: 1 | -1) {
    if (!canStepFloor(floorGb(), direction)) return;
    setFloorGb(stepFloorGb(floorGb(), direction));
    setIsFloorSet(true);
    window.clearTimeout(saveTimer);
    saveTimer = window.setTimeout(() => void save(), SAVE_DELAY_MS);
  }

  onCleanup(() => {
    if (saveTimer !== undefined) {
      window.clearTimeout(saveTimer);
      void DiskFloor.set(floorGb());
    }
  });

  const drives = () => KynthosStore.pc()?.drives ?? [];

  return (
    <div class="d-card tpc-card tpc-span-2">
      <div class="tpc-card-h">
        <span class="d-title">Storage</span>
        <button type="button" class="tpc-repair-btn" onClick={() => setFreeUpOpen(true)}>
          Free up space
        </button>
      </div>

      <div class="tpc-drives">
        <Show
          when={drives().length > 0}
          fallback={<div class="tpc-row"><span class="tpc-muted">Reading drives...</span></div>}
        >
          <For each={drives()}>
            {(drive) => {
              const total = () => drive.total_bytes;
              const free = () => drive.free_bytes;
              const used = () => Math.max(0, total() - free());
              const usedPct = () =>
                total() > 0 ? Math.min(100, Math.round((used() / total()) * 100)) : 0;

              return (
                <div class="tpc-drive">
                  <div class="tpc-row">
                    <div>{drive.root}</div>
                    <div class="tpc-v">
                      {gb(free())} free of {gb(total())}
                    </div>
                  </div>
                  <div class={`d-bar ${drive.below_floor ? "warn" : ""}`}>
                    <i style={{ width: `${usedPct()}%` }} />
                  </div>
                </div>
              );
            }}
          </For>
        </Show>
      </div>

      <div class="tpc-row tpc-stepper-row">
        <div>
          Keep free on each drive
          <small class="tpc-sub">Downloads never start below this free space</small>
        </div>
        <div class="tpc-v">
          <div class="tpc-stepper" role="group" aria-label="Keep free on each drive">
            <button
              type="button"
              class="tpc-step-btn"
              aria-label="Keep less free space"
              disabled={!canStepFloor(floorGb(), -1)}
              onClick={() => step(-1)}
            >
              -
            </button>
            <span class="tpc-step-val" aria-live="polite">
              {floorLabel(floorGb(), isFloorSet())}
            </span>
            <button
              type="button"
              class="tpc-step-btn"
              aria-label="Keep more free space"
              disabled={!canStepFloor(floorGb(), 1)}
              onClick={() => step(1)}
            >
              +
            </button>
          </div>
        </div>
      </div>
      <Show when={freeUpOpen()}>
        <FreeUpModal onClose={() => setFreeUpOpen(false)} />
      </Show>
    </div>
  );
}
