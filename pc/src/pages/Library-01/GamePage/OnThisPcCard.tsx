import { createEffect, createSignal, For, Show } from "solid-js";
import { open as openShell } from "@tauri-apps/plugin-shell";
import { useToast } from "solid-notifications";
import { Toggle } from "../../../components/Kynthos/Parts";
import type { LibGame } from "../../../stores/kynthos";
import { splitCommandLine, type createGameActions } from "./useGameActions";
import { tapRow } from "../../../helpers/tapRow";

const LAUNCH_PRESETS = [
  { flag: "-skipintro", label: "-skipintro", title: "Skip intro videos" },
  { flag: "-fullscreen", label: "-fullscreen", title: "Start fullscreen" },
  { flag: "--mod-profile=coop", label: "--mod-profile=coop", title: "Use coop mod profile" },
];

/**
 * On this PC card: Program with file name, Save folder, Run as administrator switch,
 * and Location that opens the folder.
 */
export default function OnThisPcCard(props: {
  game: LibGame;
  actions: ReturnType<typeof createGameActions>;
}) {
  const { notify } = useToast();
  const a = () => props.actions;
  const r = () => a().row();
  const [launchOpen, setLaunchOpen] = createSignal(false);
  const [draftFlags, setDraftFlags] = createSignal("");
  const [savingFlags, setSavingFlags] = createSignal(false);

  createEffect(() => {
    setDraftFlags(a().launchArgs());
  });

  const programPath = () => {
    const cmd = r()?.cmd;
    if (cmd) return splitCommandLine(cmd).program;
    return props.game.installed?.executable_info?.executable_path ?? "";
  };

  function hasFlag(flag: string): boolean {
    return draftFlags().trim().split(/\s+/).filter(Boolean).includes(flag);
  }

  async function submitFlags(next = draftFlags()) {
    if (savingFlags()) return;
    setSavingFlags(true);
    await a().saveLaunchArgs(next);
    setSavingFlags(false);
  }

  async function togglePreset(flag: string) {
    const tokens = draftFlags().trim().split(/\s+/).filter(Boolean);
    const next = tokens.includes(flag)
      ? tokens.filter((t) => t !== flag).join(" ")
      : [...tokens, flag].join(" ");
    setDraftFlags(next);
    await submitFlags(next);
  }

  const programFileName = () => {
    const p = programPath();
    if (!p) return "Not set";
    const parts = p.split(/[/\\]/).filter(Boolean);
    return parts[parts.length - 1] || p;
  };

  const saveFolderDisplayName = () => {
    const f = r()?.save_backup_folder;
    if (!f) return "Not set";
    const parts = f.split(/[/\\]/).filter(Boolean);
    return parts[parts.length - 1] || f;
  };

  const folderPath = () => {
    const inst = props.game.installed;
    const installFolder = inst?.installation_info?.output_folder;
    if (installFolder) return installFolder;
    const exe = inst?.executable_info?.executable_path;
    if (exe) return exe.replace(/[/\\][^/\\]*$/, "");
    const workDir = r()?.working_dir;
    if (workDir) return workDir.replace(/^"|"$/g, "").trim();
    return props.game.folder || "";
  };

  async function openLocation() {
    const path = folderPath();
    if (!path) {
      notify("No folder location found for this game", { type: "info" });
      return;
    }
    try {
      await openShell(path);
    } catch (e) {
      notify(`Could not open folder: ${String(e)}`, { type: "error" });
    }
  }

  return (
    <div class="d-card gp-card">
      <div class="gp-card-head">
        <h3>On this PC</h3>
      </div>
      <div class="gp-row gp-row-tap" {...tapRow(() => void a().chooseExe())}>
        <div>Program</div>
        <span class="gp-row-v">{programFileName()} ›</span>
      </div>
      <div class="gp-row gp-row-tap" {...tapRow(() => void a().toggleBackup(true))}>
        <div>Save folder</div>
        <span class="gp-row-v">{saveFolderDisplayName()} ›</span>
      </div>
      <Show when={r()}>
        {(row) => (
          <div class="gp-row">
            <div>Run as administrator</div>
            <Toggle
              on={row().elevated}
              onChange={(v) => void a().saveRow({ elevated: v })}
              label="Run as administrator"
            />
          </div>
        )}
      </Show>
      <div class="gp-row gp-row-tap" {...tapRow(() => setLaunchOpen((open) => !open))}>
        <div>Launch options</div>
        <span class="gp-row-v">
          {a().launchArgs() || "No flags"} {launchOpen() ? "▾" : "›"}
        </span>
      </div>
      <Show when={launchOpen()}>
        <div class="gp-launch-panel">
          <label class="d-tiny" for={`launch-flags-${props.game.key}`}>
            Startup flags
          </label>
          <div class="d-row" style={{ gap: "6px" }}>
            <input
              id={`launch-flags-${props.game.key}`}
              class="d-input d-grow"
              type="text"
              placeholder="e.g. -skipintro -fullscreen"
              value={draftFlags()}
              onInput={(e) => setDraftFlags(e.currentTarget.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter") {
                  e.preventDefault();
                  void submitFlags();
                }
              }}
            />
            <button
              type="button"
              class="d-btn primary sm"
              disabled={savingFlags()}
              onClick={() => void submitFlags()}
            >
              Save
            </button>
          </div>
          <div class="gp-launch-chips">
            <For each={LAUNCH_PRESETS}>
              {(preset) => (
                <button
                  type="button"
                  class={`gp-preset-chip ${hasFlag(preset.flag) ? "on" : ""}`}
                  aria-pressed={hasFlag(preset.flag)}
                  title={preset.title}
                  disabled={savingFlags()}
                  onClick={() => void togglePreset(preset.flag)}
                >
                  {preset.label}
                </button>
              )}
            </For>
          </div>
        </div>
      </Show>
      <Show when={folderPath()}>
        {(loc) => (
          <div class="gp-row gp-row-tap" {...tapRow(() => void openLocation())}>
            <div>Location</div>
            <span class="gp-row-v">{loc()} ›</span>
          </div>
        )}
      </Show>
    </div>
  );
}
