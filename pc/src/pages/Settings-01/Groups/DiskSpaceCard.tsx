import { createSignal, onCleanup, onMount, Show, type JSX } from "solid-js";
import { commands } from "../../../bindings";
import { DiskFloor } from "../../../api/setup/api";
import { canStepFloor, clampFloorGb, floorExceedsSmallestDrive, floorLabel, stepFloorGb } from "../../../helpers/diskFloor";

const SAVE_DELAY_MS = 500;
const DEFAULT_FLOOR_GB = 50;

/** How much free space Kynthos keeps on every drive before it warns. */
export default function DiskSpaceCard(): JSX.Element {
  const [floorGb, setFloorGb] = createSignal(DEFAULT_FLOOR_GB);
  const [floorIsSet, setFloorIsSet] = createSignal(false);
  const [drives, setDrives] = createSignal<{ total_bytes: number }[]>([]);
  let floorTimer: number | undefined;

  onMount(async () => {
    try {
      const floor = await DiskFloor.get();
      if (floor.status === "ok") {
        setFloorGb(clampFloorGb(floor.data.floorGb));
        setFloorIsSet(floor.data.isSet);
      }
      const pcStatus = await commands.kynthosPcStatus();
      if (pcStatus.status === "ok") setDrives(pcStatus.data.drives);
    } catch (e) {
      console.warn("Disk floor:", e);
    }
  });

  async function saveFloor() {
    floorTimer = undefined;
    await DiskFloor.set(floorGb());
  }

  function stepFloor(direction: 1 | -1) {
    if (!canStepFloor(floorGb(), direction)) return;
    setFloorGb(stepFloorGb(floorGb(), direction));
    setFloorIsSet(true);
    window.clearTimeout(floorTimer);
    floorTimer = window.setTimeout(() => void saveFloor(), SAVE_DELAY_MS);
  }

  onCleanup(() => {
    if (floorTimer === undefined) return;
    window.clearTimeout(floorTimer);
    void DiskFloor.set(floorGb());
  });

  return (
    <div class="sp-card">
      <div class="sp-card-title">
        <h3>Disk space</h3>
      </div>

      <div class="sp-row">
        <div>
          Keep free on each drive
          <Show when={floorExceedsSmallestDrive(floorGb(), drives())}>
            <small style={{ color: "var(--d-warn)" }}>More than smallest drive capacity</small>
          </Show>
        </div>
        <div class="sp-step" role="group" aria-label="Keep free on each drive">
          <button
            class="sp-stepbtn"
            aria-label="Keep less free space"
            disabled={!canStepFloor(floorGb(), -1)}
            onClick={() => stepFloor(-1)}
          >
            {"-"}
          </button>
          <span class="sp-stepval">{floorLabel(floorGb(), floorIsSet())}</span>
          <button
            class="sp-stepbtn"
            aria-label="Keep more free space"
            disabled={!canStepFloor(floorGb(), 1)}
            onClick={() => stepFloor(1)}
          >
            +
          </button>
        </div>
      </div>
    </div>
  );
}
