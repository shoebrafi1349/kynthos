// Run with: node --test src/helpers/screenGuard.test.mjs
import assert from "node:assert/strict";
import { test } from "node:test";
import * as G from "./screenGuard.ts";

const now = (extra) => ({ game_key: null, session: { app_name: "Palworld", ...extra } });

test("the banner shows only when the session says the screen is lost", () => {
  assert.equal(G.isScreenLost(now({ paused: true, screen_lost: true })), true);
  assert.equal(G.isScreenLost(now({ screenLost: true })), true);
  assert.equal(G.isScreenLost(now({ screen_lost: false })), false);
  assert.equal(G.isScreenLost(now({})), false);
  assert.equal(G.isScreenLost(now({ screen_lost: "true" })), false);
  assert.equal(G.isScreenLost(null), false);
  assert.equal(G.isScreenLost(undefined), false);
  assert.equal(G.isScreenLost({}), false);
});

test("a long game title is shortened, a short one is left alone", () => {
  assert.equal(G.shortTitle("Palworld"), "Palworld");
  assert.equal(G.shortTitle("  Palworld  "), "Palworld");
  const long = "The Elder Scrolls V: Skyrim Special Edition Anniversary Upgrade";
  const short = G.shortTitle(long);
  assert.ok(short.length <= G.MAX_TITLE);
  assert.ok(short.endsWith("…"));
  assert.equal(G.shortTitle(long, 10).length, 10);
});

test("a missing title falls back to a plain word", () => {
  assert.equal(G.shortTitle(""), "The game");
  assert.equal(G.shortTitle(null), "The game");
  assert.equal(G.shortTitle("   "), "The game");
});

test("the wording carries the game name exactly as designed", () => {
  assert.equal(G.bannerTitle("Palworld"), "Palworld lost its TV screen");
  assert.equal(G.closeTitle("Palworld"), "Close Palworld?");
  assert.equal(G.closedMessage("Palworld"), "Closed Palworld.");
  assert.equal(G.bannerTitle(undefined), "The game lost its TV screen");
  assert.equal(G.closeTitle(undefined), "Close the game?");
  assert.equal(G.closedMessage(undefined), "Closed the game.");
});

test("no wording contains an em dash", () => {
  const all = [G.bannerTitle("A"), G.closeTitle("A"), G.closedMessage("A"), G.shortTitle("x".repeat(80))];
  for (const s of all) assert.equal(s.includes("—"), false);
});

test("polling runs only while the window is visible", () => {
  assert.equal(G.shouldPoll("visible"), true);
  assert.equal(G.shouldPoll("hidden"), false);
  assert.equal(G.shouldPoll(undefined), true);
});

test("the game title comes from the session", () => {
  assert.equal(G.gameTitleOf(now({})), "Palworld");
  assert.equal(G.gameTitleOf(null), "");
});
