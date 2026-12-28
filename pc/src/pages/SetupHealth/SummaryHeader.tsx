import { createMemo, Show, type JSX } from "solid-js";
import type { Report } from "../../api/setupHealth/types";
import { computeSummary, formatCheckedTime, headlineForSummary } from "./helpers";

const RING_RADIUS = 32;
const RING_CIRCUMFERENCE = 2 * Math.PI * RING_RADIUS;

export default function SummaryHeader(props: {
  checkingAll: boolean;
  onCheckAll: () => void;
  report: Report;
}): JSX.Element {
  const stats = createMemo(() => computeSummary(props.report));
  const checkedTime = createMemo(() => formatCheckedTime(props.report.checked_at));

  const pct = () => {
    const { ready, total } = stats();
    if (total <= 0) return 0;
    return Math.min(1, Math.max(0, ready / total));
  };

  const dashOffset = () => RING_CIRCUMFERENCE * (1 - pct());

  const ringColor = () => {
    const tone = stats().tone;
    if (tone === "bad") return "var(--shl-bad)";
    if (tone === "warn") return "var(--d-warn)";
    return "var(--d-ok)";
  };

  return (
    <section class="shl-summary" aria-label="Setup and health summary">
      <div class="shl-ring-box" aria-label={`${stats().ready} of ${stats().total} ready`}>
        <svg viewBox="0 0 76 76" aria-hidden="true">
          <circle class="shl-ring-bg" cx="38" cy="38" r={RING_RADIUS} />
          <circle
            class="shl-ring-fg"
            cx="38"
            cy="38"
            r={RING_RADIUS}
            style={{
              stroke: ringColor(),
              "stroke-dasharray": RING_CIRCUMFERENCE.toFixed(1),
              "stroke-dashoffset": dashOffset().toFixed(1),
            }}
          />
        </svg>
        <div class="shl-ring-center">
          <b>
            {stats().ready}/{stats().total}
          </b>
          <span>ready</span>
        </div>
      </div>

      <div class="shl-summary-info">
        <div class="shl-summary-title">
          {stats().ready} of {stats().total} ready
        </div>
        <div class="shl-summary-desc">{headlineForSummary(stats())}</div>
        <Show when={checkedTime()}>
          {(t) => <div class="shl-checked">Checked at {t()}</div>}
        </Show>
        <div class="shl-summary-pills">
          <span class="shl-pill ready">{stats().readyCount} Ready</span>
          <Show when={stats().needsItems.length > 0}>
            <span class="shl-pill needs">{stats().needsItems.length} Needs setup</span>
          </Show>
          <Show when={stats().problemItems.length > 0}>
            <span class="shl-pill problem">{stats().problemItems.length} Problem</span>
          </Show>
          <Show when={stats().optionalCount > 0}>
            <span class="shl-pill optional">{stats().optionalCount} Optional</span>
          </Show>
        </div>
      </div>

      <button
        type="button"
        class="d-btn primary"
        disabled={props.checkingAll}
        onClick={props.onCheckAll}
      >
        <Show when={props.checkingAll} fallback="Check everything">
          <span class="shl-spinner" aria-hidden="true" />
          Checking...
        </Show>
      </button>
    </section>
  );
}
