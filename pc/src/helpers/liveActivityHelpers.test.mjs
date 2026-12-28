// Run with: node --test src/helpers/liveActivityHelpers.test.mjs
import assert from "node:assert/strict";
import { test } from "node:test";
import * as H from "./liveActivityHelpers.ts";

function localIso(year, month, day, hour, min, sec = 0) {
  const pad = (n) => String(n).padStart(2, "0");
  const dt = new Date(year, month - 1, day, hour, min, sec);
  const offsetMin = -dt.getTimezoneOffset();
  const sign = offsetMin >= 0 ? "+" : "-";
  const absMin = Math.abs(offsetMin);
  const offH = pad(Math.floor(absMin / 60));
  const offM = pad(absMin % 60);
  return `${year}-${pad(month)}-${pad(day)}T${pad(hour)}:${pad(min)}:${pad(sec)}${sign}${offH}:${offM}`;
}

test("formatLiveRoute, formatBitrateMbps, and formatFps match the contract", () => {
  assert.equal(H.formatLiveRoute("home"), "Home Wi-Fi");
  assert.equal(H.formatLiveRoute("away"), "Away");
  assert.equal(H.formatLiveRoute("unknown"), "-");
  assert.equal(H.formatLiveRoute(null), "-");

  assert.equal(H.formatBitrateMbps(42600), "42.6 Mbps");
  assert.equal(H.formatBitrateMbps(null), "-");
  assert.equal(H.formatBitrateMbps(0), "-");

  assert.equal(H.formatFps(120), "120 fps");
  assert.equal(H.formatFps(59.6), "60 fps");
  assert.equal(H.formatFps(undefined), "-");
});

test("formatLiveDuration and elapsedLiveSeconds compute durations cleanly", () => {
  assert.equal(H.formatLiveDuration(45), "45s");
  assert.equal(H.formatLiveDuration(60), "1m");
  assert.equal(H.formatLiveDuration(2520), "42m");
  assert.equal(H.formatLiveDuration(3900), "1h 05m");

  const start = localIso(2026, 12, 17, 18, 0, 0);
  const nowMs = new Date(2026, 11, 17, 18, 12, 30).getTime();
  assert.equal(H.elapsedLiveSeconds(start, 10, nowMs), 750);
  assert.equal(H.elapsedLiveSeconds("invalid", 42, nowMs), 42);
});

test("formatActivityTime formats today as HH:MM, yesterday as Yesterday, and older dates locally", () => {
  const now = new Date(2026, 11, 17, 20, 0, 0);
  assert.equal(H.formatActivityTime(localIso(2026, 12, 17, 18, 24), now), "18:24");
  assert.equal(H.formatActivityTime(localIso(2026, 12, 16, 23, 55), now), "Yesterday");
  assert.equal(H.formatActivityTime(localIso(2026, 12, 10, 14, 5), now), "Dec 10");
  assert.equal(H.formatActivityTime(localIso(2025, 11, 20, 9, 0), now), "Nov 20, 2025");
});
