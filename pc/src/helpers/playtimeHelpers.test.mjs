// Run with: node --test src/helpers/playtimeHelpers.test.mjs
import assert from "node:assert/strict";
import { test } from "node:test";
import * as P from "./playtimeHelpers.ts";

test("fmtHours formats whole and fractional hours like the mock-up", () => {
  assert.equal(P.fmtHours(0), "0");
  assert.equal(P.fmtHours(-2), "0");
  assert.equal(P.fmtHours(12.0), "12");
  assert.equal(P.fmtHours(12.04), "12");
  assert.equal(P.fmtHours(9.5), "9.5");
  assert.equal(P.fmtHours(P.minutesToHours(90)), "1.5");
  assert.equal(P.fmtHours(P.minutesToHours(150)), "2.5");
});

test("deskMinutesOf subtracts stream minutes safely", () => {
  assert.equal(P.deskMinutesOf({ minutes: 120, stream_minutes: 80 }), 40);
  assert.equal(P.deskMinutesOf({ minutes: 30, stream_minutes: 45 }), 0);
});

test("localDateKey, parseLocalDate, weekdayLabel, and monthLabel use local calendar fields", () => {
  const now = new Date(2026, 11, 17, 19, 12, 0); // Dec 17, 2026 (Thu)
  assert.equal(P.localDateKey(now), "2026-12-17");
  assert.equal(P.weekdayLabel("2026-12-17"), "Thu");
  assert.equal(P.weekdayLabel("2026-12-13"), "Sun");
  assert.equal(P.monthLabel(now, 0), "December 2026");
  assert.equal(P.monthLabel(now, -1), "November 2026");

  const jan = new Date(2027, 0, 5, 10, 0, 0); // Jan 5, 2027
  assert.equal(P.monthLabel(jan, -1), "December 2026");
  assert.equal(P.parseLocalDate("2026-02-30"), null);
  assert.equal(P.parseLocalDate("bad"), null);
});

test("buildWeekDays maps backend days and fills 7 local days when empty", () => {
  const now = new Date(2026, 11, 17, 19, 0, 0);
  const fallback = P.buildWeekDays([], now);
  assert.equal(fallback.length, 7);
  assert.equal(fallback[0].date, "2026-12-11");
  assert.equal(fallback[0].label, "Fri");
  assert.equal(fallback[6].date, "2026-12-17");
  assert.equal(fallback[6].label, "Thu");

  const fromApi = P.buildWeekDays(
    [{ date: "2026-12-16", minutes: 90 }, { date: "2026-12-17", minutes: 120 }],
    now,
  );
  assert.deepEqual(fromApi, [
    { date: "2026-12-16", label: "Wed", minutes: 90 },
    { date: "2026-12-17", label: "Thu", minutes: 120 },
  ]);
});

test("formatLastPlayedDate returns plain local labels", () => {
  const now = new Date(2026, 11, 17, 19, 0, 0);
  assert.equal(P.formatLastPlayedDate("2026-12-17", now), "Today");
  assert.equal(P.formatLastPlayedDate("2026-12-16", now), "Yesterday");
  assert.equal(P.formatLastPlayedDate("2026-12-14", now), "Monday");
  assert.equal(P.formatLastPlayedDate("2026-12-05", now), "Dec 5");
  assert.equal(P.formatLastPlayedDate("2025-11-20", now), "Nov 20, 2025");
  assert.equal(P.formatLastPlayedDate(null, now), "Not played yet");
});

test("filterPlaytimeGames and sortPlaytimeGames filter and sort accurately", () => {
  const games = [
    { game_key: "a", minutes: 120, name: "Apex", stream_minutes: 60 },
    { game_key: "b", minutes: 300, name: "Sekiro", stream_minutes: 200 },
    { game_key: "c", minutes: 0, name: "Zero Game", stream_minutes: 0 },
  ];
  const weekMap = new Map([
    ["a", 45],
    ["b", 0],
  ]);

  const all = P.filterPlaytimeGames(games, "all", weekMap);
  assert.deepEqual(
    all.map((g) => g.game_key),
    ["a", "b"],
  );

  const weekOnly = P.filterPlaytimeGames(games, "week", weekMap);
  assert.deepEqual(
    weekOnly.map((g) => g.game_key),
    ["a"],
  );

  const byHours = P.sortPlaytimeGames(all, "hours");
  assert.deepEqual(
    byHours.map((g) => g.game_key),
    ["b", "a"],
  );

  const byTitle = P.sortPlaytimeGames(all, "title");
  assert.deepEqual(
    byTitle.map((g) => g.game_key),
    ["a", "b"],
  );
});

test("withZeroGames appends unplayed library games after played ones", () => {
  const played = [{ game_key: "b", minutes: 300, name: "Sekiro", stream_minutes: 200 }];
  const lib = [
    { key: "z", title: "Zed" },
    { key: "b", title: "Sekiro" },
    { key: "a", title: "Alpha" },
  ];
  const sorted = P.sortPlaytimeGames(P.withZeroGames(played, lib), "hours");
  assert.deepEqual(sorted.map((g) => g.game_key), ["b", "a", "z"]);
  assert.equal(sorted[1].minutes, 0);
});

test("posterFilename formats current and previous month filenames", () => {
  const jan = new Date(2027, 0, 5);
  assert.equal(P.posterFilename("month", jan), "your-month-in-games-2027-01.png");
  assert.equal(P.posterFilename("last_month", jan), "your-month-in-games-2026-12.png");
});
