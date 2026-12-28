import type { DirectLink } from "../bindings";

const GB = 1024 ** 3;
/** File types a patch link can point at directly, so the download manager can fetch it. */
const DIRECT_FILE = /\.(exe|zip|rar|7z|bin|msi)$/i;

export type PatchQueuePlan =
  | { kind: "queue"; file: DirectLink }
  | { kind: "browser"; reason: string };

/**
 * Decides how "Download patch" goes. Only a plain https link to a file can be queued through the
 * download manager; a hoster page or a missing link opens in the browser instead.
 */
export function planPatchQueue(
  url: string | null | undefined,
  sizeGb: number | null | undefined,
): PatchQueuePlan {
  if (!url) return { kind: "browser", reason: "no link" };
  let parsed: URL;
  try {
    parsed = new URL(url);
  } catch {
    return { kind: "browser", reason: "not a web link" };
  }
  if (parsed.protocol !== "https:") return { kind: "browser", reason: "not an https link" };
  const filename = decodeURIComponent(parsed.pathname.split("/").pop() ?? "");
  if (!DIRECT_FILE.test(filename)) return { kind: "browser", reason: "a page, not a file" };
  const size = sizeGb && sizeGb > 0 ? Math.round(sizeGb * GB) : 0;
  return { file: { filename, size, url }, kind: "queue" };
}
