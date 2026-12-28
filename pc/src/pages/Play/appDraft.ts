import { patch } from "../../stores/kynthos";
import type { AppPatch, AppRow, Orientation } from "../../bindings";

export type Draft = {
  name: string;
  cmd: string;
  workingDir: string;
  shape: Orientation;
  boost: number;
  elevated: boolean;
  quit: boolean;
  backupOn: boolean;
  backupSource: string;
  backupDest: string;
  coverUrl: string | null;
  /** Desktop entries only: the Kynthos name and the SteamGridDB game id, as typed. */
  displayName: string;
  sgdbId: string;
};

export const BLANK_DRAFT: Draft = {
  backupDest: "",
  backupOn: false,
  backupSource: "",
  boost: 100,
  cmd: "",
  coverUrl: null,
  displayName: "",
  elevated: false,
  name: "",
  quit: false,
  sgdbId: "",
  shape: "landscape",
  workingDir: "",
};

export const shownName = (r: AppRow): string => r.desktop?.display_name ?? r.name;

export function toDraft(r: AppRow): Draft {
  return {
    backupDest: r.save_backup_folder ?? "",
    backupOn: Boolean(r.save_backup_folder),
    backupSource: "",
    boost: r.resolution_boost,
    cmd: r.cmd,
    coverUrl: null,
    displayName: r.desktop?.display_name ?? "",
    elevated: r.elevated,
    name: r.name,
    quit: r.quit_on_disconnect,
    sgdbId: String(r.desktop?.sgdb_game_id ?? ""),
    shape: r.shape,
    workingDir: r.working_dir,
  };
}

export function buildPatch(draft: Draft, row: AppRow | null): AppPatch {
  if (!row) {
    return patch({
      backup:
        draft.backupOn && draft.backupSource && draft.backupDest
          ? { dest: draft.backupDest, source: draft.backupSource }
          : null,
      cmd: draft.cmd,
      cover_url: draft.coverUrl,
      elevated: draft.elevated,
      name: draft.name,
      quit_on_disconnect: draft.quit,
      resolution_boost: draft.boost,
      shape: draft.shape,
      working_dir: draft.workingDir,
    });
  }
  const changed = <T,>(now: T, before: T) => (now !== before ? now : null);
  const p = patch({
    cmd: changed(draft.cmd, row.cmd),
    cover_url: draft.coverUrl,
    // A desktop entry keeps its host name; only the Kynthos name and art id change (0 clears the id).
    display_name: row.desktop ? changed(draft.displayName, row.desktop.display_name ?? "") : null,
    elevated: changed(draft.elevated, row.elevated),
    name: row.desktop ? null : changed(draft.name, row.name),
    quit_on_disconnect: changed(draft.quit, row.quit_on_disconnect),
    resolution_boost: changed(draft.boost, row.resolution_boost),
    sgdb_game_id: row.desktop ? changed(Number(draft.sgdbId), row.desktop.sgdb_game_id ?? 0) : null,
    shape: changed(draft.shape, row.shape),
    working_dir: changed(draft.workingDir, row.working_dir),
  });
  if (draft.backupOn && draft.backupSource && draft.backupDest) {
    p.backup = { dest: draft.backupDest, source: draft.backupSource };
  }
  if (!draft.backupOn && row.save_backup_folder) {
    p.backup_off = true;
  }
  return p;
}

export function glyphFor(r: AppRow): string {
  const n = r.name.toLowerCase();
  if (r.kind === "desktop" || n.includes("desktop")) return "▣";
  if (n.includes("wallpaper")) return "◐";
  if (r.kind === "tool" || n.includes("tool") || n.includes("service") || n.includes("restart")) return "⚙";
  if (n.includes("terminal") || n.includes("cmd") || n.includes("powershell") || n.includes("bash")) return "⌨";
  if (n.includes("browser") || n.includes("chrome") || n.includes("firefox") || n.includes("edge")) return "🌐";
  return "◩";
}

export function subtitleFor(r: AppRow): string {
  if (r.kind === "desktop") return "stream the whole screen";
  if (r.kind === "tool") return "tool";
  return "program";
}
