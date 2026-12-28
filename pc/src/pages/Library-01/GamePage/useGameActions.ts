import { createEffect, createSignal, onCleanup } from "solid-js";
import { listen } from "@tauri-apps/api/event";
import { open as openDialog } from "@tauri-apps/plugin-dialog";
import { useToast } from "solid-notifications";
import { commands } from "../../../bindings";
import { KynthosStore, patch, type LibGame } from "../../../stores/kynthos";
import { AppsStore } from "../../../stores/apps";
import { StreamingStore } from "../../../stores/streaming";
import { Apollo } from "../../../api/apollo/api";
import { SavesApi } from "../../../api/saves";

/** Splits a host command line into program path and trailing startup flags. */
export function splitCommandLine(raw: string | null | undefined): { program: string; args: string } {
  const s = (raw ?? "").trim();
  if (!s) return { args: "", program: "" };
  if (s.startsWith('"')) {
    const close = s.indexOf('"', 1);
    if (close !== -1) {
      return { args: s.slice(close + 1).trim(), program: s.slice(1, close) };
    }
    return { args: "", program: s.slice(1) };
  }
  const m = /\s/.exec(s);
  if (!m) return { args: "", program: s };
  return { args: s.slice(m.index).trim(), program: s.slice(0, m.index) };
}

function quoteProgram(program: string): string {
  const p = program.trim();
  if (!p) return "";
  return /\s/.test(p) ? `"${p}"` : p;
}
import { formatBytes } from "../../../helpers/format";
import { escapeHtml } from "../../../helpers/html";
import createBasicChoicePopup from "../../../Pop-Ups/Basic-Choice-PopUp/Basic-Choice-PopUp";
import createChoiceCheckboxPopup from "../../../Pop-Ups/Choice-Checkbox-PopUp/Choice-Checkbox-PopUp";
import { LibraryApi } from "../../../api/library/api";

const library = new LibraryApi();

/** Everything a game's page can do. leave goes back to the Play route after hide or uninstall. */
export function createGameActions(g: () => LibGame, leave: () => void) {
  const { notify } = useToast();
  const [qr, setQr] = createSignal<string | null>(null);
  const [streamProfile, setStreamProfileState] = createSignal<string | null>(null);
  const [launchArgs, setLaunchArgs] = createSignal("");
  const row = () => AppsStore.rows().find((r) => r.uuid === g().uuid);

  async function refreshMeta(key = g().key) {
    const res = await commands.gameLibraryMeta(key);
    if (res.status !== "ok" || g().key !== key) return;
    setStreamProfileState(res.data.stream_profile);
    setLaunchArgs(res.data.arguments);
  }

  createEffect(() => {
    void refreshMeta(g().key);
  });

  const unlisten = listen("library::changed", () => {
    void refreshMeta(g().key);
  });
  onCleanup(() => {
    void unlisten.then((fn) => fn());
  });

  async function setStreamProfile(next: string | null) {
    const res = await commands.gameSetStreamProfile(g().key, next);
    if (res.status === "error") {
      notify(res.error, { type: "error" });
      return;
    }
    setStreamProfileState(res.data);
    notify("Saved", { type: "success" });
  }

  async function saveLaunchArgs(flags: string) {
    const trimmed = flags.trim();
    const r = row();
    const { program } = splitCommandLine(r?.cmd);
    if (r && program) {
      const cmd = trimmed ? `${quoteProgram(program)} ${trimmed}` : quoteProgram(program);
      await saveRow({ cmd });
      setLaunchArgs(trimmed);
      return true;
    }
    const res = await commands.gameSetArguments(g().key, trimmed);
    if (res.status === "error") {
      notify(res.error, { type: "error" });
      return false;
    }
    setLaunchArgs(res.data);
    notify("Saved", { type: "success" });
    return true;
  }

  async function saveRow(fields: Parameters<typeof patch>[0]) {
    const r = row();
    if (!r) return;
    const res = await commands.apolloAppSave(r.uuid, patch(fields));
    if (res.status === "error") return void notify(res.error.message, { type: "error" });
    notify(res.data === "queued" ? "Saved. The host gets it when the stream ends." : "Saved", { type: "success" });
    void AppsStore.refresh();
  }

  async function streamTo() {
    if (qr()) return setQr(null);
    if (!g().uuid) return void notify("Add the game to your streaming host first.", { type: "info" });
    const r = await commands.kynthosPlayQr(g().uuid!);
    if (r.status === "error") return void notify(r.error, { type: "error" });
    setQr(r.data);
  }

  async function toggleBackup(on: boolean) {
    if (!on) {
      const r = await commands.apolloSetSaveBackup(g().key, "", "");
      if (r.status === "error") return void notify(r.error.message, { type: "error" });
      void AppsStore.refresh();
      return;
    }
    const source = await openDialog({ directory: true, multiple: false, title: "Choose the game's save folder" });
    if (typeof source !== "string") return;
    // Kynthos keeps every copy in its own folder, so the place asked for here is not used (it may not be empty).
    const r = await commands.apolloSetSaveBackup(g().key, source, source);
    if (r.status === "error") return void notify(r.error.message, { type: "error" });
    notify("Saves are copied before the game starts and after it closes", { type: "success" });
    void AppsStore.refresh();
  }

  /** The switch: keeps a folder chosen before, and asks for one only when there is none. */
  async function switchBackup(on: boolean, hasFolder: boolean) {
    if (on && !hasFolder) return toggleBackup(true);
    try {
      await SavesApi.setOn(g().key, on);
    } catch (e) {
      notify(String(e), { type: "error" });
    }
    void AppsStore.refresh();
  }

  async function chooseExe() {
    const picked = await openDialog({
      filters: [{ extensions: ["exe", "bat"], name: "Programs" }],
      multiple: false,
      title: "Choose the game program",
    });
    if (typeof picked !== "string") return;
    const r = row();
    if (r) {
      await saveRow({ cmd: `"${picked}"` });
    }
    if (g().installed) {
      const execInfo = g().installed?.executable_info ?? {
        executable_disk_size: 0,
        executable_installed_date: null,
        executable_last_opened_date: null,
        executable_path: picked,
        executable_play_time: 0,
      };
      execInfo.executable_path = picked;
      await library.updateGameExecutableInfo(g().title, execInfo);
      await KynthosStore.refreshDownloaded();
    }
    notify("Program updated", { type: "success" });
  }

  async function shortcut() {
    const r = await commands.apolloCreateShortcut(g().key);
    if (r.status === "error") return void notify(r.error.message, { type: "error" });
    notify("Shortcut added to the games shortcuts folder", { type: "success" });
  }

  async function addToApollo() {
    const exe = g().installed?.executable_info?.executable_path;
    const picked = exe || (await openDialog({ filters: [{ extensions: ["exe", "bat"], name: "Programs" }], multiple: false }));
    if (typeof picked !== "string") return;
    const r = await Apollo.addGame({ exe: picked, game_key: g().key, profile: "full", title: g().title });
    if (r.status === "error") return void notify(r.error, { type: "error" });
    notify(`${g().title} added to the streaming host`, { type: "success" });
    void StreamingStore.refresh();
    void AppsStore.refresh();
  }

  function hide() {
    createBasicChoicePopup({
      action: async () => {
        const r = await commands.apolloUnlink(g().key);
        if (r.status === "error") return void notify(r.error.message, { type: "error" });
        await StreamingStore.refresh();
        leave();
      },
      cancelLabel: "Keep it",
      confirmLabel: "Hide",
      infoMessage: `<strong>${escapeHtml(g().title)}</strong> stays on the streaming host; Kynthos just stops listing it.`,
      infoTitle: "Hide from Kynthos?",
    });
  }

  async function uninstall() {
    const plan = await commands.kynthosUninstallPlan(g().key);
    if (plan.status === "error") return void notify(plan.error, { type: "error" });
    const p = plan.data;
    if (p.refused || !p.folder) return void notify(p.refused ?? "No install folder was found for this game.", { type: "info" });
    const folder = p.folder;
    const run = async (deleteSaves: boolean) => {
      const r = await commands.kynthosUninstall(g().key, folder, deleteSaves);
      if (r.status === "error") return void notify(r.error, { type: "error" });
      notify(`${g().title} uninstalled`, { type: "success" });
      void KynthosStore.refreshDownloaded();
      void StreamingStore.refresh();
      leave();
    };
    const message = `This deletes <strong>${escapeHtml(folder)}</strong> (${formatBytes(p.size_bytes)}) and removes the game from the streaming host.`;
    if (p.save_backup_folder) {
      createChoiceCheckboxPopup({
        action: (deleteSaves) => run(deleteSaves),
        checkboxLabel: "Delete the save backups too",
        confirmLabel: "Uninstall",
        infoMessage: message,
        infoTitle: `Uninstall ${g().title}?`,
      });
    } else {
      createBasicChoicePopup({
        action: () => run(false),
        confirmLabel: "Uninstall",
        infoMessage: message,
        infoTitle: `Uninstall ${g().title}?`,
      });
    }
  }

  return {
    addToApollo,
    chooseExe,
    hide,
    launchArgs,
    qr,
    row,
    saveLaunchArgs,
    saveRow,
    setQr,
    setStreamProfile,
    shortcut,
    streamProfile,
    streamTo,
    switchBackup,
    toggleBackup,
    uninstall,
  };
}
