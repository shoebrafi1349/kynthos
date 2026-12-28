import { createMemo, createSignal, For, onCleanup, onMount, Show, type JSX } from "solid-js";
import { useNavigate } from "@solidjs/router";
import { Plus } from "lucide-solid";
import type { LightsState, Schedule } from "../../api/lights/types";
import {
  activeScheduleAt,
  buildTimelineSegments,
  contractWeekday,
  formatMinutes,
  profileNameFor,
} from "../../api/lights/logic";
import { LightsStore } from "../../stores/lights";
import { Drawer, Toggle } from "../../components/Kynthos/Parts";
import ScheduleRow from "./ScheduleRow";
import ScheduleEditor from "./ScheduleEditor";

export default function SchedulesTab(props: { state: LightsState }): JSX.Element {
  const navigate = useNavigate();
  const [now, setNow] = createSignal(new Date());
  const [editing, setEditing] = createSignal<{ open: boolean; schedule: Schedule | null }>({
    open: false,
    schedule: null,
  });

  onMount(() => {
    const timer = window.setInterval(() => setNow(new Date()), 30_000);
    onCleanup(() => window.clearInterval(timer));
  });

  const s = () => props.state;
  const weekday = () => contractWeekday(now());
  const nowMinutes = () => now().getHours() * 60 + now().getMinutes();
  const nowPct = () => (nowMinutes() / 1440) * 100;

  const activeSched = createMemo(() =>
    activeScheduleAt(
      s().schedules,
      s().schedules_paused,
      weekday(),
      nowMinutes(),
      s().daylight,
    ),
  );

  const segments = createMemo(() =>
    buildTimelineSegments(s().schedules, weekday(), s().profiles, s().daylight),
  );

  function moveSchedule(index: number, delta: -1 | 1) {
    const list = [...s().schedules];
    const target = index + delta;
    if (target < 0 || target >= list.length) return;
    const [item] = list.splice(index, 1);
    list.splice(target, 0, item);
    void LightsStore.orderSchedules(list.map((row) => row.id));
  }

  const daylightLine = () => {
    const d = s().daylight;
    if (!d.city_name) {
      return "Pick your city in Settings for sunrise and sunset times.";
    }
    return `${d.city_name}: sunrise ${d.sunrise ?? "--:--"}, sunset ${d.sunset ?? "--:--"}`;
  };

  const statusHeadline = () => {
    if (s().schedules_paused) return "All schedules are paused";
    const act = activeSched();
    if (!act) return "No schedule active right now";
    return `Active now: ${act.name} (${profileNameFor(act.profile_id, s().profiles)})`;
  };

  return (
    <div class="lg-stack">
      <div class="d-card lg-stack" style={{ gap: "8px" }}>
        <div class="d-row d-between" style={{ "flex-wrap": "wrap" }}>
          <div>
            <div class="d-title">{statusHeadline()}</div>
            <div class="d-row d-tiny" style={{ gap: "8px", "margin-top": "2px" }}>
              <span>{daylightLine()}</span>
              <button
                type="button"
                class="d-link"
                onClick={() => navigate("/settings")}
              >
                Change in Settings
              </button>
            </div>
          </div>
          <label class="d-row d-small" style={{ gap: "8px" }}>
            <span>Pause all</span>
            <Toggle
              on={s().schedules_paused}
              onChange={(paused) => void LightsStore.pauseSchedules(paused)}
              label="Pause all schedules"
            />
          </label>
        </div>

        <div
          class={`lg-tl-bar ${s().schedules_paused ? "paused" : ""}`}
          aria-label="24 hour schedule timeline"
        >
          <For each={segments()}>
            {(seg) => (
              <div
                class="lg-tl-seg"
                style={{
                  background: seg.color,
                  left: `${seg.leftPct.toFixed(2)}%`,
                  width: `${seg.widthPct.toFixed(2)}%`,
                }}
                title={seg.label}
              >
                {seg.widthPct > 10 ? seg.label : ""}
              </div>
            )}
          </For>
          <div
            class="lg-tl-now"
            style={{ left: `${nowPct().toFixed(2)}%` }}
            title={`Now (${formatMinutes(nowMinutes())})`}
          />
        </div>
        <div class="lg-tl-ticks">
          <span>00:00</span>
          <span>06:00</span>
          <span>12:00</span>
          <span>18:00</span>
          <span>24:00</span>
        </div>
      </div>

      <div class="d-row d-between" style={{ "flex-wrap": "wrap" }}>
        <span class="d-tiny">Later rows win when they overlap</span>
        <button
          type="button"
          class="d-btn primary sm"
          onClick={() => setEditing({ open: true, schedule: null })}
        >
          <Plus size={14} aria-hidden="true" />
          Add schedule
        </button>
      </div>

      <Show
        when={s().schedules.length > 0}
        fallback={
          <div class="d-card d-empty">
            No schedules yet. Add one to change your lights automatically by time of day.
          </div>
        }
      >
        <div class="lg-stack" style={{ gap: "8px" }}>
          <For each={s().schedules}>
            {(sched, idx) => (
              <ScheduleRow
                schedule={sched}
                profiles={s().profiles}
                daylight={s().daylight}
                isActive={activeSched()?.id === sched.id}
                isFirst={idx() === 0}
                isLast={idx() === s().schedules.length - 1}
                onMove={(delta) => moveSchedule(idx(), delta)}
                onEdit={() => setEditing({ open: true, schedule: sched })}
              />
            )}
          </For>
        </div>
      </Show>

      <Show when={editing().open}>
        <Drawer
          label={editing().schedule ? "Edit schedule" : "Add schedule"}
          width="480px"
          onClose={() => setEditing({ open: false, schedule: null })}
        >
          <ScheduleEditor
            schedule={editing().schedule}
            profiles={s().profiles}
            defaultProfileId={s().default_profile_id}
            daylight={s().daylight}
            onClose={() => setEditing({ open: false, schedule: null })}
          />
        </Drawer>
      </Show>
    </div>
  );
}
