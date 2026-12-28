import { createSignal, onCleanup, onMount, Show, type JSX } from "solid-js";
import { useNavigate } from "@solidjs/router";
import { listen, type UnlistenFn } from "@tauri-apps/api/event";
import { playtimeSummary } from "../api/playtime/api";
import type { PlaytimeSummary } from "../api/playtime/types";
import { fmtHours, minutesToHours } from "../helpers/playtimeHelpers";
import "../styles/playtime.css";

/** Compact "This month" summary card shown on the This PC page. */
export default function ThisPcMonthCard(): JSX.Element {
  const navigate = useNavigate();
  const [summary, setSummary] = createSignal<PlaytimeSummary | null>(null);

  async function refresh() {
    const res = await playtimeSummary("month");
    if (res.status === "ok") {
      setSummary(res.data);
    }
  }

  onMount(() => {
    void refresh();
    let unlisten: UnlistenFn | null = null;
    void listen("playtime::changed", () => {
      void refresh();
    }).then((fn) => {
      unlisten = fn;
    });
    onCleanup(() => {
      unlisten?.();
    });
  });

  const totalHoursText = () => fmtHours(minutesToHours(summary()?.total_minutes ?? 0));
  const topGame = () => summary()?.per_game[0] ?? null;

  return (
    <div class="tpc-month-card">
      <div>
        <div class="tpc-month-title">This month</div>
        <div class="tpc-month-sub">
          <b class="d-mono">{totalHoursText()} h</b> played across streams and desk play
          <Show when={topGame()}>
            {(top) => (
              <>
                {" · "}Top: <b>{top().name}</b> ({fmtHours(minutesToHours(top().minutes))} h)
              </>
            )}
          </Show>
        </div>
      </div>
      <button
        type="button"
        class="d-btn primary"
        onClick={() => navigate("/playtime")}
      >
        Open Playtime ›
      </button>
    </div>
  );
}
