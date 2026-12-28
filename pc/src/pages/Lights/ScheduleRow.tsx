import { For, Show, type JSX } from "solid-js";
import { ArrowDown, ArrowUp } from "lucide-solid";
import type { Daylight, Profile, Schedule } from "../../api/lights/types";
import {
  dayChipsText,
  dayLetters,
  profileSwatches,
  scheduleSummaryText,
} from "../../api/lights/logic";

export default function ScheduleRow(props: {
  schedule: Schedule;
  profiles: Profile[];
  daylight: Daylight;
  isActive: boolean;
  isFirst: boolean;
  isLast: boolean;
  onMove: (delta: -1 | 1) => void;
  onEdit: () => void;
}): JSX.Element {
  const dotColor = () => {
    if (props.schedule.profile_id === null) return "var(--d-surface-3)";
    const prof = props.profiles.find((p) => p.id === props.schedule.profile_id);
    return profileSwatches(prof)[0] ?? "var(--d-neon)";
  };

  return (
    <div class={`d-card lg-sched-row ${props.isActive ? "on" : ""}`}>
      <div class="d-row d-between" style={{ "flex-wrap": "wrap" }}>
        <div class="d-row d-grow">
          <span
            class="lg-dot"
            style={{ background: dotColor() }}
            aria-hidden="true"
          />
          <div class="d-grow">
            <div class="d-row" style={{ gap: "8px" }}>
              <span class="d-small" style={{ "font-weight": "600" }}>
                {props.schedule.name}
              </span>
              <Show when={props.isActive}>
                <span class="d-chip ok">Active now</span>
              </Show>
            </div>
            <div class="d-tiny">
              {scheduleSummaryText(
                props.schedule,
                props.profiles,
                props.daylight,
              )}
            </div>
          </div>
        </div>

        <div class="d-row" style={{ gap: "6px" }}>
          <button
            type="button"
            class="d-btn sm ghost"
            aria-label={`Move ${props.schedule.name} up`}
            disabled={props.isFirst}
            onClick={() => props.onMove(-1)}
          >
            <ArrowUp size={13} aria-hidden="true" />
          </button>
          <button
            type="button"
            class="d-btn sm ghost"
            aria-label={`Move ${props.schedule.name} down`}
            disabled={props.isLast}
            onClick={() => props.onMove(1)}
          >
            <ArrowDown size={13} aria-hidden="true" />
          </button>
          <button
            type="button"
            class="d-btn sm ghost"
            onClick={props.onEdit}
          >
            Edit
          </button>
        </div>
      </div>

      <div class="lg-days" aria-label={dayChipsText(props.schedule.days)}>
        <For each={[...dayLetters()]}>
          {(letter, idx) => (
            <span
              class={`lg-day ${props.schedule.days.includes(idx()) ? "on" : ""}`}
              aria-hidden="true"
            >
              {letter}
            </span>
          )}
        </For>
      </div>
    </div>
  );
}
