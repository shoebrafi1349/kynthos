import { invoke } from "@tauri-apps/api/core";

// Mirrors of the Rust types behind the game page's two cards (kynthos-launch routines.rs and steps.rs).

export type Screen = "tv" | "phone" | "desk";
export type Phase = "before" | "after";

export const SCREEN_NAMES: Record<Screen, string> = { desk: "Desk", phone: "Phone", tv: "TV" };

export type App = { name: string; path: string };
/** One app in the picker (kynthos-launch installed.rs). */
export type AppChoice = App & { icon: string | null; open: boolean; near_clock: boolean };

export type StepAction =
  | { kind: "close" | "open"; app: App }
  | { kind: "backup" }
  | { kind: "command"; program: string; args: string; wait: boolean; limit_s: number };

export type StepView = {
  id: number;
  on: boolean;
  paired: boolean;
  name: string;
  detail: string;
  failed: boolean;
  icon: string | null;
};

export type PlayView = {
  game_id: string;
  file: string | null;
  chosen: boolean;
  missing: boolean;
  copies: { screen: Screen; saved: string | null; old: boolean }[];
  put_back: boolean;
  running: boolean;
  changed_by_update: boolean;
  cloud: boolean;
  ask: Screen | null;
  backup_first: boolean;
  has_save_folder: boolean;
  before: StepView[];
  after: StepView[];
};

export type PlayQuestion = { game_key: string; game_id: string; title: string; screen: Screen };

export type PlayNotice =
  | {
      kind: "step";
      game_id: string;
      title: string;
      phase: Phase;
      step: number | null;
      state: "now" | "done" | "bad";
      label: string;
      message: string | null;
    }
  | { kind: "done"; game_id: string; title: string; phase: Phase; failed: string[] }
  | { kind: "ask"; game_id: string; title: string; screen: Screen };

export const PlayApi = {
  addStep: (gameKey: string, phase: Phase, action: StepAction, reopen: boolean) =>
    invoke<PlayView>("play_add_step", { action, gameKey, phase, reopen }),
  afterUpdate: (gameKey: string, useNew: boolean) => invoke<PlayView>("play_after_update", { gameKey, useNew }),
  answer: (gameId: string, keep: boolean) => invoke<null>("play_answer", { gameId, keep }),
  apps: () => invoke<AppChoice[]>("play_apps"),
  chooseFile: (gameKey: string, path: string) => invoke<PlayView>("play_choose_file", { gameKey, path }),
  forgetCopy: (gameKey: string, screen: Screen) => invoke<PlayView>("play_forget_copy", { gameKey, screen }),
  moveStep: (gameKey: string, step: number, up: boolean) => invoke<PlayView>("play_move_step", { gameKey, step, up }),
  pickedApp: (path: string) => invoke<AppChoice>("play_picked_app", { path }),
  questions: () => invoke<PlayQuestion[]>("play_questions"),
  removeStep: (gameKey: string, step: number) => invoke<PlayView>("play_remove_step", { gameKey, step }),
  saveCopy: (gameKey: string, screen: Screen) => invoke<PlayView>("play_save_copy", { gameKey, screen }),
  setPutBack: (gameKey: string, on: boolean) => invoke<PlayView>("play_set_put_back", { gameKey, on }),
  setStepOn: (gameKey: string, step: number, on: boolean) => invoke<PlayView>("play_set_step_on", { gameKey, on, step }),
  testCommand: (program: string, args: string, limitS: number) =>
    invoke<string>("play_test_command", { args, limitS, program }),
  undoCopy: (gameKey: string) => invoke<PlayView>("play_undo_copy", { gameKey }),
  useCopy: (gameKey: string, screen: Screen) => invoke<PlayView>("play_use_copy", { gameKey, screen }),
  view: (gameKey: string) => invoke<PlayView>("play_view", { gameKey }),
};
