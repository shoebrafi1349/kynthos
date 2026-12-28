import { createSignal, For, Show, type JSX } from "solid-js";
import type { Daylight, Profile, Schedule } from "../../api/lights/types";
import { dayLetters, stepTimeHHMM } from "../../api/lights/logic";
import { LightsStore } from "../../stores/lights";
import { Field, Toggle } from "../../components/Kynthos/Parts";

const DAY_FULL = [
  "Monday",
  "Tuesday",
  "Wednesday",
  "Thursday",
  "Friday",
  "Saturday",
  "Sunday",
];

export default function ScheduleEditor(props: {
  schedule: Schedule | null;
  profiles: Profile[];
  defaultProfileId: string;
  daylight: Daylight;
  onClose: () => void;
}): JSX.Element {
  const isNew = () => props.schedule === null;
  const initStart = props.schedule?.start ?? "19:00";
  const initEnd = props.schedule?.end ?? "23:00";

  const [name, setName] = createSignal(props.schedule?.name ?? "");
  const [days, setDays] = createSignal<number[]>(
    props.schedule?.days ? [...props.schedule.days] : [0, 1, 2, 3, 4],
  );
  const [useSunset, setUseSunset] = createSignal(initStart === "sunset");
  const [startTime, setStartTime] = createSignal(
    initStart === "sunset" ? (props.daylight.sunset ?? "18:00") : initStart,
  );
  const [useSunrise, setUseSunrise] = createSignal(initEnd === "sunrise");
  const [endTime, setEndTime] = createSignal(
    initEnd === "sunrise" ? (props.daylight.sunrise ?? "07:00") : initEnd,
  );
  const [profileId, setProfileId] = createSignal<string | null>(
    props.schedule ? props.schedule.profile_id : props.defaultProfileId,
  );
  const [confirmDelete, setConfirmDelete] = createSignal(false);
  const [validationError, setValidationError] = createSignal<string | null>(null);
  const [busy, setBusy] = createSignal(false);

  function toggleDay(dayIndex: number) {
    setDays((prev) =>
      prev.includes(dayIndex)
        ? prev.filter((d) => d !== dayIndex)
        : [...prev, dayIndex].sort((a, b) => a - b),
    );
  }

  async function handleSave() {
    const trimmed = name().trim();
    if (!trimmed) {
      setValidationError("Enter a schedule name.");
      return;
    }
    if (days().length === 0) {
      setValidationError("Pick at least one day.");
      return;
    }
    setValidationError(null);
    setBusy(true);
    const payload = {
      days: days(),
      end: useSunrise() ? "sunrise" : endTime(),
      name: trimmed,
      profile_id: profileId(),
      start: useSunset() ? "sunset" : startTime(),
    };
    const ok = isNew()
      ? await LightsStore.createSchedule(payload)
      : await LightsStore.updateSchedule(props.schedule!.id, payload);
    setBusy(false);
    if (ok) props.onClose();
  }

  async function handleDelete() {
    if (!props.schedule) return;
    setBusy(true);
    const ok = await LightsStore.deleteSchedule(props.schedule.id);
    setBusy(false);
    if (ok) props.onClose();
  }

  return (
    <div class="lg-stack">
      <div class="sp-drawer-header">
        <span class="sp-drawer-title">
          {isNew() ? "Add schedule" : "Edit schedule"}
        </span>
        <button type="button" class="d-btn sm ghost" onClick={props.onClose}>
          Close
        </button>
      </div>

      <Field label="Schedule name (max 28 characters)">
        <input
          type="text"
          class="d-input"
          maxLength={28}
          value={name()}
          placeholder="e.g. Weeknights"
          onInput={(e) => setName(e.currentTarget.value)}
        />
      </Field>

      <div class="d-field">
        <label>Days</label>
        <div class="lg-days">
          <For each={[...dayLetters()]}>
            {(letter, idx) => (
              <button
                type="button"
                class={`lg-day ${days().includes(idx()) ? "on" : ""}`}
                aria-label={DAY_FULL[idx()]}
                aria-pressed={days().includes(idx())}
                onClick={() => toggleDay(idx())}
              >
                {letter}
              </button>
            )}
          </For>
        </div>
      </div>

      <div class="d-card lg-stack" style={{ gap: "8px", padding: "10px 12px" }}>
        <div class="d-row d-between">
          <span class="d-small" style={{ "font-weight": "600" }}>Start time</span>
          <label class="d-row d-tiny" style={{ gap: "6px" }}>
            <span>
              At sunset{props.daylight.sunset ? ` (${props.daylight.sunset})` : ""}
            </span>
            <Toggle
              on={useSunset()}
              onChange={setUseSunset}
              label="Start at sunset"
            />
          </label>
        </div>
        <Show when={!useSunset()}>
          <div class="d-row">
            <button
              type="button"
              class="d-btn sm ghost"
              onClick={() => setStartTime((t) => stepTimeHHMM(t, -30))}
            >
              -30m
            </button>
            <input
              type="time"
              class="d-input"
              aria-label="Start time"
              value={startTime()}
              onInput={(e) => {
                if (e.currentTarget.value) setStartTime(e.currentTarget.value);
              }}
            />
            <button
              type="button"
              class="d-btn sm ghost"
              onClick={() => setStartTime((t) => stepTimeHHMM(t, 30))}
            >
              +30m
            </button>
          </div>
        </Show>
      </div>

      <div class="d-card lg-stack" style={{ gap: "8px", padding: "10px 12px" }}>
        <div class="d-row d-between">
          <span class="d-small" style={{ "font-weight": "600" }}>End time</span>
          <label class="d-row d-tiny" style={{ gap: "6px" }}>
            <span>
              At sunrise{props.daylight.sunrise ? ` (${props.daylight.sunrise})` : ""}
            </span>
            <Toggle
              on={useSunrise()}
              onChange={setUseSunrise}
              label="End at sunrise"
            />
          </label>
        </div>
        <Show when={!useSunrise()}>
          <div class="d-row">
            <button
              type="button"
              class="d-btn sm ghost"
              onClick={() => setEndTime((t) => stepTimeHHMM(t, -30))}
            >
              -30m
            </button>
            <input
              type="time"
              class="d-input"
              aria-label="End time"
              value={endTime()}
              onInput={(e) => {
                if (e.currentTarget.value) setEndTime(e.currentTarget.value);
              }}
            />
            <button
              type="button"
              class="d-btn sm ghost"
              onClick={() => setEndTime((t) => stepTimeHHMM(t, 30))}
            >
              +30m
            </button>
          </div>
        </Show>
      </div>

      <div class="d-field">
        <label>Profile to use</label>
        <div class="lg-fx-grid">
          <For each={props.profiles}>
            {(prof) => (
              <button
                type="button"
                class={`lg-fx-btn ${profileId() === prof.id ? "on" : ""}`}
                onClick={() => setProfileId(prof.id)}
              >
                {prof.name}
              </button>
            )}
          </For>
          <button
            type="button"
            class={`lg-fx-btn ${profileId() === null ? "on" : ""}`}
            onClick={() => setProfileId(null)}
          >
            Lights off
          </button>
        </div>
      </div>

      <Show when={validationError()}>
        {(msg) => (
          <div class="d-tiny" style={{ color: "var(--d-warn)" }}>
            {msg()}
          </div>
        )}
      </Show>

      <Show
        when={!confirmDelete()}
        fallback={
          <div class="d-card lg-stack" style={{ "border-color": "var(--d-neon)" }}>
            <div class="d-small">Delete this schedule?</div>
            <div class="d-row">
              <button
                type="button"
                class="d-btn sm danger"
                disabled={busy()}
                onClick={() => void handleDelete()}
              >
                Yes, delete
              </button>
              <button
                type="button"
                class="d-btn sm ghost"
                onClick={() => setConfirmDelete(false)}
              >
                Keep it
              </button>
            </div>
          </div>
        }
      >
        <div class="d-row">
          <button
            type="button"
            class="d-btn primary"
            disabled={busy()}
            onClick={() => void handleSave()}
          >
            Save
          </button>
          <Show when={!isNew()}>
            <button
              type="button"
              class="d-btn danger"
              disabled={busy()}
              onClick={() => setConfirmDelete(true)}
            >
              Delete
            </button>
          </Show>
        </div>
      </Show>
    </div>
  );
}
