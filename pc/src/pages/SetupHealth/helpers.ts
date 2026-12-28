import type { Item, ItemStatus, Report } from "../../api/setupHealth/types";

export type FilterKey = "all" | "attention" | "optional";

export type SummaryStats = {
  attentionCount: number;
  needsItems: Item[];
  optionalCount: number;
  optionalItems: Item[];
  problemItems: Item[];
  ready: number;
  readyCount: number;
  tone: "ok" | "warn" | "bad";
  total: number;
};

export type RowFeedback = {
  kind: "done" | "waiting" | "error";
  message: string;
};

/** Formats an ISO/RFC 3339 timestamp or HH:MM string as 24-hour clock time (e.g. "18:42"). */
export function formatCheckedTime(checkedAt: string | null | undefined): string {
  const raw = (checkedAt ?? "").trim();
  if (!raw) return "";
  if (/^\d{2}:\d{2}$/.test(raw)) return raw;
  const isoMatch = /T(\d{2}:\d{2})/.exec(raw);
  if (isoMatch) return isoMatch[1];
  const parsed = new Date(raw);
  if (!Number.isNaN(parsed.getTime())) {
    const hh = String(parsed.getHours()).padStart(2, "0");
    const mm = String(parsed.getMinutes()).padStart(2, "0");
    return `${hh}:${mm}`;
  }
  return raw;
}

export function statusLabel(status: ItemStatus): string {
  switch (status) {
    case "ready":
      return "Ready";
    case "needs":
      return "Needs setup";
    case "problem":
      return "Problem";
    case "optional":
      return "Optional";
  }
}

export function computeSummary(report: Report): SummaryStats {
  const items = report.items ?? [];
  const readyItems = items.filter((item) => item.status === "ready");
  const needsItems = items.filter((item) => item.status === "needs");
  const problemItems = items.filter((item) => item.status === "problem");
  const optionalStatusItems = items.filter((item) => item.status === "optional");
  const tone: "ok" | "warn" | "bad" =
    problemItems.length > 0 ? "bad" : needsItems.length > 0 ? "warn" : "ok";

  return {
    attentionCount: problemItems.length + needsItems.length,
    needsItems,
    optionalCount: optionalStatusItems.length,
    optionalItems: items.filter((item) => item.optional),
    problemItems,
    ready: report.ready,
    readyCount: readyItems.length,
    tone,
    total: report.total,
  };
}

export function headlineForSummary(stats: SummaryStats): string {
  if (stats.problemItems.length > 0) {
    const count = stats.problemItems.length;
    const names = stats.problemItems.map((item) => item.title).join(", ");
    return count === 1
      ? `1 problem needs fixing (${names}).`
      : `${count} problems need fixing (${names}).`;
  }
  if (stats.needsItems.length > 0) {
    const count = stats.needsItems.length;
    return count === 1 ? "1 item needs setup." : `${count} items need setup.`;
  }
  return "Everything active is ready to stream.";
}

export function partitionFilteredItems(
  items: Item[],
  filter: FilterKey,
): { optional: Item[]; required: Item[] } {
  const filtered = items.filter((item) => {
    if (filter === "attention") {
      return item.status === "problem" || item.status === "needs";
    }
    if (filter === "optional") {
      return item.optional;
    }
    return true;
  });

  return {
    optional: filtered.filter((item) => item.optional),
    required: filtered.filter((item) => !item.optional),
  };
}
