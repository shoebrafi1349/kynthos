import PageHead from "../../components/Kynthos/PageHead";
import { createMemo, createSignal, For, onCleanup, onMount, Show, type JSX } from "solid-js";
import { useNavigate } from "@solidjs/router";
import { listen, type UnlistenFn } from "@tauri-apps/api/event";
import { useToast } from "solid-notifications";
import { Apollo } from "../../api/apollo/api";
import { playtimeGame, playtimeSummary } from "../../api/playtime/api";
import type { GamePlaytime, PlaytimeGameInfo, PlaytimeSummary, SummaryRange } from "../../api/playtime/types";
import { Seg } from "../../components/Kynthos/Parts";
import { storeLabel } from "../../helpers/discoveryLogic";
import {
  buildWeekDays,
  deskMinutesOf,
  filterPlaytimeGames,
  fmtHours,
  formatLastPlayedDate,
  minutesToHours,
  monthLabel,
  posterFilename,
  sortPlaytimeGames,
  withZeroGames,
  type PlaytimeFilter,
  type PlaytimeSort,
} from "../../helpers/playtimeHelpers";
import { KynthosStore } from "../../stores/kynthos";
import { openGamePage } from "../Library-01/libraryView";
import "../../styles/playtime.css";

function titleInitials(name: string): string {
  const trimmed = name.trim();
  return trimmed ? trimmed.charAt(0).toUpperCase() : "?";
}

function titleGradient(title: string): string {
  let h = 0;
  for (let i = 0; i < title.length; i += 1) {
    h = (h * 31 + title.charCodeAt(i)) % 360;
  }
  return `linear-gradient(135deg, hsl(${h}, 42%, 24%), hsl(${(h + 45) % 360}, 36%, 12%))`;
}

export default function PlaytimePage(): JSX.Element {
  const navigate = useNavigate();
  const { notify } = useToast();

  const [monthRange, setMonthRange] = createSignal<"month" | "last_month">("month");
  const [selectedWeekDay, setSelectedWeekDay] = createSignal(6);
  const [filter, setFilter] = createSignal<PlaytimeFilter>("all");
  const [sort, setSort] = createSignal<PlaytimeSort>("hours");
  const [pcName, setPcName] = createSignal("this PC");
  const [weekSummary, setWeekSummary] = createSignal<PlaytimeSummary | null>(null);
  const [monthSummary, setMonthSummary] = createSignal<PlaytimeSummary | null>(null);
  const [gameMeta, setGameMeta] = createSignal<Record<string, PlaytimeGameInfo>>({});
  const [error, setError] = createSignal<string | null>(null);
  const [loading, setLoading] = createSignal(true);

  async function loadAll() {
    const range: SummaryRange = monthRange();
    const [wkRes, moRes] = await Promise.all([
      playtimeSummary("week"),
      playtimeSummary(range),
    ]);
    setLoading(false);

    if (wkRes.status === "ok") {
      setWeekSummary(wkRes.data);
    } else {
      setError(wkRes.error.message);
    }

    if (moRes.status === "ok") {
      setMonthSummary(moRes.data);
      setError(null);
      const keys = [
        ...new Set([
          ...moRes.data.per_game.map((g) => g.game_key),
          ...KynthosStore.games().map((g) => g.key),
        ]),
      ];
      if (keys.length > 0) {
        const infos = await Promise.all(keys.map((k) => playtimeGame(k)));
        const nextMeta: Record<string, PlaytimeGameInfo> = {};
        for (const res of infos) {
          if (res.status === "ok") {
            nextMeta[res.data.game_key] = res.data;
          }
        }
        setGameMeta(nextMeta);
      }
    } else {
      setError(moRes.error.message);
    }
  }

  onMount(() => {
    void loadAll();
    void Apollo.status().then((res) => {
      if (res.status === "ok" && res.data.host_name.trim()) {
        setPcName(res.data.host_name.trim());
      }
    }).catch(() => undefined);

    let unlisten: UnlistenFn | null = null;
    void listen("playtime::changed", () => {
      void loadAll();
    }).then((fn) => {
      unlisten = fn;
    });
    onCleanup(() => {
      unlisten?.();
    });
  });

  function switchMonth(next: "month" | "last_month") {
    if (next === monthRange()) return;
    setMonthRange(next);
    void loadAll();
  }

  const now = () => new Date();
  const currentMonthTitle = () => monthLabel(now(), 0);
  const prevMonthTitle = () => monthLabel(now(), -1);
  const activeMonthTitle = () =>
    monthRange() === "month" ? currentMonthTitle() : prevMonthTitle();

  const weekDays = createMemo(() => buildWeekDays(weekSummary()?.per_day ?? [], now()));
  const maxWeekMinutes = createMemo(() =>
    Math.max(...weekDays().map((d) => d.minutes), 1),
  );
  const selectedDay = createMemo(() => {
    const days = weekDays();
    const idx = Math.min(Math.max(selectedWeekDay(), 0), Math.max(days.length - 1, 0));
    return days[idx] ?? { date: "", label: "", minutes: 0 };
  });

  const weekMinutesByKey = createMemo(() => {
    const map = new Map<string, number>();
    for (const g of weekSummary()?.per_game ?? []) {
      map.set(g.game_key, g.minutes);
    }
    return map;
  });

  const libGameByKey = createMemo(() => {
    const map = new Map(KynthosStore.games().map((g) => [g.key, g]));
    return map;
  });

  const top3 = createMemo(() => (monthSummary()?.per_game ?? []).slice(0, 3));

  const listedGames = createMemo(() => {
    const perGame = monthSummary()?.per_game ?? [];
    const showZero = filter() === "all" && monthRange() === "month";
    const base = showZero
      ? withZeroGames(perGame, KynthosStore.games())
      : filterPlaytimeGames(perGame, filter(), weekMinutesByKey());
    const filtered = base;
    return sortPlaytimeGames(filtered, sort());
  });

  const maxGameMinutes = createMemo(() =>
    Math.max(...(monthSummary()?.per_game ?? []).map((g) => g.minutes), 1),
  );

  function gameSourceLabel(g: GamePlaytime): string {
    const lib = libGameByKey().get(g.game_key);
    if (lib?.store) return storeLabel(lib.store);
    if (lib?.installed) return "Found on this PC";
    if (g.game_key.startsWith("apollo:")) return "Streaming host";
    return "Library";
  }

  function gameLastPlayedLabel(g: GamePlaytime): string {
    const ymd = gameMeta()[g.game_key]?.last_played ?? null;
    return formatLastPlayedDate(ymd, now());
  }

  function openGame(gameKey: string) {
    if (libGameByKey().has(gameKey)) {
      openGamePage(navigate, gameKey);
    }
  }

  function savePosterImage() {
    try {
      const summary = monthSummary();
      const canvas = document.createElement("canvas");
      canvas.width = 960;
      canvas.height = 540;
      const ctx = canvas.getContext("2d");
      if (!ctx) return;

      // The colours in use, with the mountain line along the foot.
      const vars = getComputedStyle(document.documentElement);
      const colour = (name: string) => vars.getPropertyValue(name).trim();
      ctx.fillStyle = colour("--d-surface");
      ctx.fillRect(0, 0, 960, 540);
      const hills: [string, string][] = [
        ["--day-3", "M0 30C14 29 22 10 34 10C46 10 48 27 62 27C78 27 82 36 100 30V60H0Z"],
        ["--night-3", "M0 38C14 37 22 20 34 20C46 20 48 36 62 36C78 36 82 45 100 39V60H0Z"],
        ["--d-page", "M0 46C14 45 22 30 34 30C46 30 48 44 62 44C78 44 82 53 100 47V60H0Z"],
      ];
      ctx.save();
      ctx.translate(0, 456);
      ctx.scale(9.6, 1.45);
      for (const [name, d] of hills) {
        ctx.fillStyle = colour(name);
        ctx.fill(new Path2D(d));
      }
      ctx.restore();

      const totalMin = summary?.total_minutes ?? 0;
      const streamMin = summary?.total_stream_minutes ?? 0;
      const deskMin = Math.max(0, totalMin - streamMin);

      ctx.fillStyle = colour("--day-2");
      ctx.font = 'bold 22px "Bai Jamjuree", sans-serif';
      ctx.fillText(`Kynthos, ${activeMonthTitle()} in games`, 48, 74);

      ctx.fillStyle = "#F4F4F7";
      ctx.font = 'bold 52px "Bai Jamjuree", sans-serif';
      ctx.fillText(`${fmtHours(minutesToHours(totalMin))} hours played`, 48, 148);

      ctx.fillStyle = "#B3B2C0";
      ctx.font = '24px "Bai Jamjuree", sans-serif';
      ctx.fillText(
        `${pcName()}: ${fmtHours(minutesToHours(streamMin))} h streamed, ${fmtHours(minutesToHours(deskMin))} h at desk`,
        48,
        194,
      );

      top3().forEach((g, idx) => {
        ctx.fillStyle = "#F4F4F7";
        ctx.font = 'bold 26px "Bai Jamjuree", sans-serif';
        ctx.fillText(
          `#${idx + 1}  ${g.name}  (${fmtHours(minutesToHours(g.minutes))} h)`,
          48,
          280 + idx * 54,
        );
      });

      const filename = posterFilename(monthRange(), now());
      const url = canvas.toDataURL("image/png");
      const a = document.createElement("a");
      a.href = url;
      a.download = filename;
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      notify(`Saved ${filename}`, { type: "success" });
    } catch {
      notify("Could not save the image.", { type: "error" });
    }
  }

  const emptyMessage = () => {
    if (filter() === "week") return "No games played this week";
    return monthRange() === "month"
      ? "No games played yet this month"
      : "No games played last month";
  };

  return (
    <div class="d-body pt-page">
      <PageHead title="Playtime" sub={<>Hours played across streams and desk play on {pcName()}</>} time="dusk">
        <Seg
          value={monthRange()}
          options={[
            { label: currentMonthTitle(), value: "month" },
            { label: prevMonthTitle(), value: "last_month" },
          ]}
          onChange={switchMonth}
        />
      </PageHead>

      <Show when={error()}>
        {(msg) => <div class="d-banner">{msg()}</div>}
      </Show>

      <div class="pt-top-grid">
        <div class="pt-card">
          <div class="pt-card-head">
            <span>
              This week ({fmtHours(minutesToHours(weekSummary()?.total_minutes ?? 0))} h)
            </span>
            <span class="pt-card-sel">
              {selectedDay().label}: {fmtHours(minutesToHours(selectedDay().minutes))} h
            </span>
          </div>
          <div class="wk-chart">
            <For each={weekDays()}>
              {(day, idx) => {
                const pct = () =>
                  day.minutes <= 0
                    ? 6
                    : Math.max(10, Math.round((day.minutes / maxWeekMinutes()) * 100));
                return (
                  <button
                    type="button"
                    class={`wk-col ${idx() === selectedWeekDay() ? "on" : ""}`}
                    onClick={() => setSelectedWeekDay(idx())}
                  >
                    <span class="wk-val">{fmtHours(minutesToHours(day.minutes))} h</span>
                    <div class="wk-bar-wrap">
                      <div class="wk-bar" style={{ height: `${pct()}%` }} />
                    </div>
                    <span class="wk-day">{day.label}</span>
                  </button>
                );
              }}
            </For>
          </div>
          <div class="wk-foot">
            <b>{selectedDay().label}:</b>{" "}
            {selectedDay().minutes > 0
              ? `${fmtHours(minutesToHours(selectedDay().minutes))} h played`
              : "no games played"}
          </div>
        </div>

        <div class="month-poster">
          <div class="poster-collage">
            <For each={top3()}>
              {(g) => {
                const hero = KynthosStore.artFor(g.game_key, "hero");
                const portrait = KynthosStore.artFor(g.game_key, "portrait");
                const src = () =>
                  hero() || portrait() || libGameByKey().get(g.game_key)?.fallback || "";
                return (
                  <div
                    class="poster-collage-slot"
                    style={{ background: titleGradient(g.name) }}
                  >
                    <Show when={src()}>
                      {(url) => <img src={url()} alt={g.name} />}
                    </Show>
                  </div>
                );
              }}
            </For>
            <div class="poster-collage-fade" />
            <span class="poster-tag">{activeMonthTitle()} · Your month in games</span>
          </div>

          <div class="poster-body">
            <div class="poster-headline">
              <b>
                {monthSummary()
                  ? `${fmtHours(minutesToHours(monthSummary()!.total_minutes))} hours played`
                  : "Adding up your hours"}
              </b>
              <span class="d-tiny" style={{ visibility: monthSummary() ? "visible" : "hidden" }}>
                {monthSummary()?.per_game.length ?? 0}{" "}
                {(monthSummary()?.per_game.length ?? 0) === 1 ? "game" : "games"} ·{" "}
                {fmtHours(minutesToHours(monthSummary()?.total_stream_minutes ?? 0))} h streamed
              </span>
            </div>

            <Show
              when={top3().length > 0}
              fallback={
                <div class="d-tiny" style={{ "margin-top": "12px" }}>
                  {!monthSummary() ? "" : monthRange() === "month" ? "No games played yet this month" : "No games played last month"}
                </div>
              }
            >
              <div class="poster-ranks">
                <For each={top3()}>
                  {(g, i) => {
                    const portrait = KynthosStore.artFor(g.game_key, "portrait");
                    const src = () =>
                      portrait() || libGameByKey().get(g.game_key)?.fallback || "";
                    return (
                      <button
                        type="button"
                        class="poster-rank"
                        onClick={() => openGame(g.game_key)}
                      >
                        <Show
                          when={src()}
                          fallback={<div class="poster-rank-ph" />}
                        >
                          {(url) => <img src={url()} alt={g.name} />}
                        </Show>
                        <div style={{ "min-width": "0" }}>
                          <div class="poster-rank-num">#{i() + 1}</div>
                          <div class="poster-rank-name">{g.name}</div>
                          <div class="poster-rank-hrs">
                            {fmtHours(minutesToHours(g.minutes))} h
                          </div>
                        </div>
                      </button>
                    );
                  }}
                </For>
              </div>
            </Show>
          </div>

          <div class="poster-foot">
            <span class="d-tiny">{pcName()} · Streams and desk play</span>
            <button
              type="button"
              class="d-btn sm"
              onClick={savePosterImage}
            >
              Save image
            </button>
          </div>
        </div>
      </div>

      <div class="pt-card">
        <div class="pt-list-head">
          <div class="pt-list-left">
            <b style={{ "font-size": "15px" }}>Top games</b>
            <Seg
              value={filter()}
              options={[
                { label: "All", value: "all" },
                { label: "This week", value: "week" },
              ]}
              onChange={setFilter}
            />
          </div>
          <Seg
            value={sort()}
            options={[
              { label: "Most hours", value: "hours" },
              { label: "A to Z", value: "title" },
            ]}
            onChange={setSort}
          />
        </div>

        <Show
          when={!loading() || monthSummary() !== null}
          fallback={<div class="d-empty">Loading playtime...</div>}
        >
          <Show
            when={listedGames().length > 0}
            fallback={<div class="d-empty">{emptyMessage()}</div>}
          >
            <div class="pt-game-list">
              <For each={listedGames()}>
                {(g) => {
                  const portrait = KynthosStore.artFor(g.game_key, "portrait");
                  const coverSrc = () =>
                    portrait() || libGameByKey().get(g.game_key)?.fallback || "";
                  const pct = () =>
                    Math.max(3, Math.round((g.minutes / maxGameMinutes()) * 100));
                  const deskMins = () => deskMinutesOf(g);
                  const wkMins = () => weekMinutesByKey().get(g.game_key) ?? 0;

                  return (
                    <button
                      type="button"
                      class="pt-game-row"
                      onClick={() => openGame(g.game_key)}
                    >
                      <Show
                        when={coverSrc()}
                        fallback={
                          <div
                            class="pt-game-cover"
                            style={{ background: titleGradient(g.name) }}
                          >
                            {titleInitials(g.name)}
                          </div>
                        }
                      >
                        {(url) => (
                          <img class="pt-game-cover" src={url()} alt={g.name} />
                        )}
                      </Show>

                      <div style={{ "min-width": "0" }}>
                        <div class="pt-game-title">{g.name}</div>
                        <div class="pt-game-meta">
                          {gameSourceLabel(g)} · Last played {gameLastPlayedLabel(g)}
                        </div>
                        <div class="pt-bar">
                          <i style={{ width: `${pct()}%` }} />
                        </div>
                      </div>

                      <span class="pt-row-split">
                        {fmtHours(minutesToHours(g.stream_minutes))} h stream,{" "}
                        {fmtHours(minutesToHours(deskMins()))} h desk
                      </span>
                      <span class="pt-row-wk">
                        {fmtHours(minutesToHours(wkMins()))} h wk
                      </span>
                      <span class="pt-row-total">
                        {fmtHours(minutesToHours(g.minutes))} h
                      </span>
                    </button>
                  );
                }}
              </For>
            </div>
          </Show>
        </Show>
      </div>
    </div>
  );
}
