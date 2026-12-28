import type { Job } from "../bindings";
import { formatBytes, formatSpeed } from "./format";

/** States in which a job still has work to do (downloading, waiting or installing). */
export const ACTIVE_STATES = ["active", "waiting", "queued", "paused", "retrying", "attention", "installing"];
/** Done with, one way or another: what Clear removes (files stay). */
export const FINISHED_STATES = ["complete", "failed", "error", "removed"];

export const isActive = (j: Job) => ACTIVE_STATES.includes(j.state);
export const isFinished = (j: Job) => FINISHED_STATES.includes(j.state);
export const byQueue = (a: Job, b: Job) => (a.queue_position ?? 0) - (b.queue_position ?? 0);

/** Total bytes: the host's listed sizes, else what aria2 reports. */
export function totalBytes(j: Job): number {
  const listed = j.ddl ? j.ddl.files.reduce((n, f) => n + f.size, 0) : 0;
  return listed > 0 ? listed : (j.status?.total_length ?? 0);
}

export function doneBytes(j: Job): number {
  return j.status?.completed_length ?? 0;
}

/** 0-100. */
export function percent(j: Job): number {
  if (j.state === "complete") return 100;
  const total = totalBytes(j);
  return total > 0 ? Math.min(100, (doneBytes(j) / total) * 100) : 0;
}

export function speed(j: Job): string {
  return formatSpeed(j.status?.download_speed ?? 0);
}

/** "part 9 of 21" for direct downloads split into parts. */
export function partLabel(j: Job): string | null {
  const parts = j.ddl?.files.length ?? 0;
  if (parts < 2) return null;
  const files = Object.values(j.status?.per_file ?? {}).flatMap((fs) => fs?.files ?? []);
  const done = files.filter((f) => f.length > 0 && f.completedLength >= f.length).length;
  return `part ${Math.min(parts, done + 1)} of ${parts}`;
}

export function sizeLabel(j: Job): string {
  const total = totalBytes(j);
  const gib = (b: number) => (b / 1024 ** 3).toFixed(1);
  return total > 0 ? `${gib(doneBytes(j))} / ${gib(total)} GB` : formatBytes(doneBytes(j));
}

/** "about 32 min left", or "" when unknown. */
export function etaLabel(j: Job): string {
  const rate = j.status?.download_speed ?? 0;
  const left = totalBytes(j) - doneBytes(j);
  if (rate <= 0 || left <= 0) return "";
  const minutes = Math.round(left / rate / 60);
  if (minutes < 1) return "under a minute left";
  if (minutes < 90) return `about ${minutes} min left`;
  return `about ${Math.round(minutes / 60)} h left`;
}

export function sourceLabel(j: Job): string {
  if (j.source === "Torrent") return "Torrent";
  const host = j.ddl?.files[0]?.url ?? "";
  if (host.includes("fuckingfast")) return "Direct (FuckingFast)";
  if (host.includes("datanodes")) return "Direct (DataNodes)";
  return "Direct";
}

/** What a waiting or failed job is doing, in words. */
export function stateLabel(j: Job): string {
  switch (j.state) {
    case "active":
      return "downloading";
    case "waiting":
      return "starting";
    case "queued":
      return "waiting its turn";
    case "paused":
      return "paused";
    case "installing":
      return "installing";
    case "retrying":
      return "retrying soon";
    case "attention":
      return "needs attention";
    case "failed":
      return "failed after 24 hours";
    case "complete":
      return "done";
    case "error":
      return "stopped with an error";
    default:
      return "removed";
  }
}
