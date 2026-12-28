import { createRoot, createSignal } from "solid-js";
import { listen, type UnlistenFn } from "@tauri-apps/api/event";
import * as Api from "../api/lights/api";
import type {
  City,
  GameLightMode,
  GameLightPref,
  LightsResult,
  LightsState,
  Look,
  ScheduleInput,
} from "../api/lights/types";

const createLightsStore = () => {
  const [state, setState] = createSignal<LightsState | null>(null);
  const [loading, setLoading] = createSignal(true);
  const [error, setError] = createSignal<string | null>(null);
  const [gamePrefs, setGamePrefs] = createSignal<Record<string, GameLightPref>>(
    {},
  );

  let subscribers = 0;
  let unlisten: UnlistenFn | null = null;
  let listeningPromise: Promise<void> | null = null;

  function applyResult(res: LightsResult<LightsState>): boolean {
    if (res.status === "ok") {
      setState(res.data);
      setError(null);
      return true;
    }
    setError(res.error.message);
    return false;
  }

  async function refresh(): Promise<boolean> {
    const res = await Api.lights_state();
    setLoading(false);
    return applyResult(res);
  }

  async function ensureListening() {
    if (unlisten || listeningPromise) return;
    listeningPromise = listen<LightsState>("lights::changed", (ev) => {
      if (ev.payload) {
        setState(ev.payload);
        setLoading(false);
      }
    })
      .then((fn) => {
        if (subscribers > 0) {
          unlisten = fn;
        } else {
          fn();
        }
      })
      .catch(() => undefined)
      .finally(() => {
        listeningPromise = null;
      });
    await listeningPromise;
  }

  function init(): void {
    subscribers += 1;
    void refresh();
    void ensureListening();
  }

  function dispose(): void {
    subscribers = Math.max(0, subscribers - 1);
    if (subscribers === 0 && unlisten) {
      unlisten();
      unlisten = null;
    }
  }

  function clearError(): void {
    setError(null);
  }

  async function sendSet(params: { look?: Look; on?: boolean }): Promise<boolean> {
    return applyResult(await Api.lights_set(params.look, params.on));
  }

  async function sendResume(): Promise<boolean> {
    return applyResult(await Api.lights_resume());
  }

  // Live preview: shows a look on the real lights while a picker is open, and puts the lights
  // back exactly as they were when it closes. Only the newest look is sent while one is in flight.
  type PreviewBase = {
    manual: Look | null;
    masterOn: boolean;
    wasLit: boolean;
  };
  let previewBase: PreviewBase | null = null;
  let restoringBase: PreviewBase | null = null;
  let previewNext: Look | null = null;
  let previewBusy: Promise<void> | null = null;
  let previewGen = 0;
  let previewStartGen = 0;

  function isMasterOn(s: LightsState | null): boolean {
    if (!s) return true;
    if (s.source === "off") return false;
    if (s.source === "schedule" || s.source === "default") return true;
    return s.on;
  }

  function cancelPreview(): void {
    previewGen += 1;
    previewNext = null;
    previewBase = null;
    restoringBase = null;
  }

  async function set(params: { look?: Look; on?: boolean }): Promise<boolean> {
    cancelPreview();
    return sendSet(params);
  }

  async function resume(): Promise<boolean> {
    cancelPreview();
    return sendResume();
  }

  async function drainPreview(): Promise<void> {
    while (previewNext) {
      const look = previewNext;
      const turnOn = previewBase?.wasLit === false ? true : undefined;
      previewNext = null;
      try {
        await sendSet({ look, on: turnOn });
      } catch (err) {
        console.error("Lights live preview send failed:", err);
      }
    }
  }

  function previewLook(look: Look): void {
    if (!previewBase) {
      const s = state();
      const fromScheduleOrDefault =
        s !== null && (s.source === "schedule" || s.source === "default");
      previewBase = restoringBase ?? {
        manual: fromScheduleOrDefault ? null : (s?.manual ?? null),
        masterOn: isMasterOn(s),
        wasLit: s?.on ?? true,
      };
      restoringBase = null;
      previewGen += 1;
      previewStartGen = previewGen;
    }
    previewNext = look;
    if (!previewBusy) {
      previewBusy = drainPreview().finally(() => {
        previewBusy = null;
      });
    }
  }

  /** Keeps what the preview showed: awaits the in-flight send before committing. */
  async function previewCommit(): Promise<void> {
    const commitGen = (previewGen += 1);
    previewNext = null;
    restoringBase = null;
    try {
      if (previewBusy) {
        await previewBusy;
      }
    } catch (err) {
      console.error("Lights live preview send failed before commit:", err);
    } finally {
      if (commitGen === previewGen) {
        previewBase = null;
      }
    }
  }

  async function previewEnd(): Promise<void> {
    const base = previewBase;
    const startGen = previewStartGen;
    if (!base || startGen !== previewGen) return;
    previewNext = null;
    previewBase = null;
    restoringBase = base;
    try {
      if (previewBusy) {
        await previewBusy;
      }
      if (startGen !== previewGen) return;
      if (base.manual) {
        await sendSet({ look: base.manual, on: base.masterOn });
      } else {
        await sendResume();
        if (!base.masterOn && startGen === previewGen) {
          await sendSet({ on: false });
        }
      }
    } catch (err) {
      console.error("Failed to restore lights after preview:", err);
    } finally {
      if (startGen === previewGen) {
        previewBase = null;
        previewNext = null;
        restoringBase = null;
      }
    }
  }

  async function createProfile(name: string, look: Look): Promise<boolean> {
    return applyResult(await Api.lights_profile_create(name, look));
  }

  async function updateProfile(
    id: string,
    patch: { name?: string; look?: Look },
  ): Promise<boolean> {
    return applyResult(await Api.lights_profile_update(id, patch));
  }

  async function deleteProfile(id: string): Promise<boolean> {
    return applyResult(await Api.lights_profile_delete(id));
  }

  async function duplicateProfile(id: string): Promise<boolean> {
    return applyResult(await Api.lights_profile_duplicate(id));
  }

  async function applyProfile(id: string): Promise<boolean> {
    cancelPreview();
    return applyResult(await Api.lights_profile_apply(id));
  }

  async function setDefaultProfile(profile_id: string): Promise<boolean> {
    return applyResult(await Api.lights_default_set(profile_id));
  }

  async function createSchedule(schedule: ScheduleInput): Promise<boolean> {
    return applyResult(await Api.lights_schedule_create(schedule));
  }

  async function updateSchedule(
    id: string,
    schedule: ScheduleInput,
  ): Promise<boolean> {
    return applyResult(await Api.lights_schedule_update(id, schedule));
  }

  async function deleteSchedule(id: string): Promise<boolean> {
    return applyResult(await Api.lights_schedule_delete(id));
  }

  async function orderSchedules(ids: string[]): Promise<boolean> {
    return applyResult(await Api.lights_schedule_order(ids));
  }

  async function pauseSchedules(paused: boolean): Promise<boolean> {
    cancelPreview();
    return applyResult(await Api.lights_schedules_pause(paused));
  }

  async function searchCities(q: string): Promise<City[]> {
    const res = await Api.lights_cities(q);
    if (res.status === "ok") return res.data;
    setError(res.error.message);
    return [];
  }

  async function setDaylight(city_id: string): Promise<boolean> {
    return applyResult(await Api.lights_daylight_set(city_id));
  }

  async function setGamesAuto(enabled: boolean): Promise<boolean> {
    cancelPreview();
    return applyResult(await Api.lights_games_auto(enabled));
  }

  async function setGameLight(
    game_key: string,
    params: {
      mode: GameLightMode;
      color?: string | null;
      profile_id?: string | null;
    },
  ): Promise<boolean> {
    cancelPreview();
    const ok = applyResult(await Api.lights_game_set(game_key, params));
    if (ok) {
      setGamePrefs((prev) => ({
        ...prev,
        [game_key]: {
          color: params.color ?? prev[game_key]?.color ?? null,
          mode: params.mode,
          profile_id: params.profile_id ?? prev[game_key]?.profile_id ?? null,
        },
      }));
    }
    return ok;
  }

  async function setSignal(id: string, enabled: boolean): Promise<boolean> {
    return applyResult(await Api.lights_signal_set(id, enabled));
  }

  async function previewSignal(id: string): Promise<boolean> {
    cancelPreview();
    return applyResult(await Api.lights_signal_preview(id));
  }

  async function dismissSignal(): Promise<boolean> {
    cancelPreview();
    return applyResult(await Api.lights_dismiss_signal());
  }

  async function setScreenMatch(on: boolean): Promise<boolean> {
    cancelPreview();
    return applyResult(await Api.lights_screen_match(on));
  }

  async function setPart(
    id: string,
    patch: { name?: string; hidden?: boolean },
  ): Promise<boolean> {
    return applyResult(await Api.lights_part_set(id, patch));
  }

  async function findPart(id: string): Promise<boolean> {
    return applyResult(await Api.lights_part_find(id));
  }

  // Load initial state at startup.
  void refresh();

  return {
    applyProfile,
    clearError,
    createProfile,
    createSchedule,
    deleteProfile,
    deleteSchedule,
    dismissSignal,
    dispose,
    duplicateProfile,
    error,
    findPart,
    gamePrefs,
    init,
    loading,
    orderSchedules,
    pauseSchedules,
    previewCommit,
    previewEnd,
    previewLook,
    previewSignal,
    refresh,
    resume,
    searchCities,
    set,
    setDaylight,
    setDefaultProfile,
    setGameLight,
    setGamesAuto,
    setPart,
    setScreenMatch,
    setSignal,
    state,
    updateProfile,
    updateSchedule,
  };
};

export const LightsStore = createRoot(createLightsStore);
