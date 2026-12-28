// Run with: node --test src/helpers/discoveryLogic.test.mjs
import assert from "node:assert/strict";
import { test } from "node:test";
import * as D from "./discoveryLogic.ts";

const makeFind = (id, title = `Game ${id}`, store = "steam") => ({
  cover: null,
  folder: `Games/${id}`,
  id,
  store,
  title,
});

const makeState = (over = {}) => ({
  adding: [],
  finds: [],
  host_ready: true,
  last_scan: null,
  scanning: false,
  ...over,
});

test("storeLabel maps every store id to a plain-word name", () => {
  assert.equal(D.storeLabel("steam"), "Steam");
  assert.equal(D.storeLabel("epic"), "Epic Games");
  assert.equal(D.storeLabel("xbox"), "Xbox app");
  assert.equal(D.storeLabel("ea"), "EA app");
  assert.equal(D.storeLabel("gog"), "GOG Galaxy");
  assert.equal(D.storeLabel("hoyoplay"), "HoYoPlay");
  assert.equal(D.storeLabel("folder"), "Custom folder");
  assert.equal(D.storeLabel(null), "Other");
});

test("sortStores always orders the six stores per the contract", () => {
  const input = [
    { enabled: true, id: "hoyoplay", installed: true, name: "HoYoPlay", path: null },
    { enabled: false, id: "ea", installed: false, name: "EA app", path: null },
    { enabled: true, id: "steam", installed: true, name: "Steam", path: null },
    { enabled: true, id: "gog", installed: false, name: "GOG Galaxy", path: null },
    { enabled: true, id: "xbox", installed: true, name: "Xbox app", path: null },
    { enabled: true, id: "epic", installed: true, name: "Epic Games", path: null },
  ];
  assert.deepEqual(
    D.sortStores(input).map((s) => s.id),
    ["steam", "epic", "xbox", "ea", "gog", "hoyoplay"],
  );
});

test("visibleFinds excludes finds already in adding and splitVisibleFinds respects expand", () => {
  const f1 = makeFind("steam:1", "Hades");
  const f2 = makeFind("steam:2", "Celeste");
  const f3 = makeFind("epic:3", "Control", "epic");
  const state = makeState({
    adding: [{ game_key: null, id: "steam:2", message: "Working", step: "host", title: "Celeste" }],
    finds: [f1, f2, f3],
  });

  const visible = D.visibleFinds(state);
  assert.deepEqual(
    visible.map((f) => f.id),
    ["steam:1", "epic:3"],
  );

  const collapsed = D.splitVisibleFinds(visible, false);
  assert.equal(collapsed.primary?.id, "steam:1");
  assert.equal(collapsed.extra.length, 0);
  assert.equal(collapsed.hiddenCount, 1);

  const expanded = D.splitVisibleFinds(visible, true);
  assert.equal(expanded.primary?.id, "steam:1");
  assert.deepEqual(
    expanded.extra.map((f) => f.id),
    ["epic:3"],
  );
  assert.equal(expanded.hiddenCount, 0);

  const empty = D.splitVisibleFinds([], false);
  assert.equal(empty.primary, null);
  assert.equal(empty.hiddenCount, 0);
});

test("applyAddProgress upserts progress and clears non-failed find without mutating", () => {
  const f1 = makeFind("steam:10", "Hollow Knight");
  const initial = makeState({ finds: [f1] });

  const s1 = D.applyAddProgress(initial, {
    game_key: null,
    id: "steam:10",
    message: "Adding to host",
    step: "host",
    title: "Hollow Knight",
  });
  assert.equal(initial.adding.length, 0);
  assert.equal(initial.finds.length, 1);
  assert.equal(s1.adding.length, 1);
  assert.equal(s1.finds.length, 0);

  const s2 = D.applyAddProgress(s1, {
    game_key: "steam:10",
    id: "steam:10",
    message: "Ready",
    step: "ready",
    title: "Hollow Knight",
  });
  assert.equal(s2.adding.length, 1);
  assert.equal(s2.adding[0].step, "ready");
  assert.equal(s2.adding[0].game_key, "steam:10");
});

test("progressStepState and addProgressHeadline reflect each add stage", () => {
  assert.equal(D.progressStepState("host", "host"), "active");
  assert.equal(D.progressStepState("host", "art"), "pending");
  assert.equal(D.progressStepState("art", "host"), "done");
  assert.equal(D.progressStepState("art", "art"), "active");
  assert.equal(D.progressStepState("art", "ready"), "pending");
  assert.equal(D.progressStepState("ready", "ready"), "done");
  assert.equal(D.progressStepState("failed", "host"), "failed");
  assert.equal(D.addProgressHeadline("ready"), "Ready to play");
  assert.equal(D.addProgressHeadline("failed"), "Could not add this game");
});

test("missing game message, prompt visibility, and no_host detection", () => {
  assert.equal(
    D.missingGameMessage("Cyberpunk 2077"),
    "Cyberpunk 2077 is not on this PC. Reinstall it or remove it from Kynthos.",
  );
  assert.equal(
    D.missingGameMessage("  "),
    "This game is not on this PC. Reinstall it or remove it from Kynthos.",
  );
  assert.equal(D.isMissingPromptVisible({ exeExists: false, kept: false }), true);
  assert.equal(D.isMissingPromptVisible({ exeExists: false, kept: true }), false);
  assert.equal(D.isMissingPromptVisible({ exeExists: true, kept: false }), false);
  assert.equal(D.isMissingPromptVisible(null), false);

  assert.equal(D.isNoHostError({ code: "no_host", message: "No host" }), true);
  assert.equal(D.isNoHostError({ code: "unknown", message: "No streaming host set up" }), true);
  assert.equal(D.isNoHostError({ code: "not_found", message: "Missing" }), false);
});

test("checkedTimeLabel and settings summary labels", () => {
  assert.equal(D.checkedTimeLabel("18:42", true), "Checking for games...");
  assert.equal(D.checkedTimeLabel("18:42", false), "Checked at 18:42");
  assert.equal(D.checkedTimeLabel(null, false), "Not checked yet");

  assert.equal(D.storesSummary([]), "None found");
  assert.equal(
    D.storesSummary([
      { enabled: true, id: "steam", installed: true, name: "Steam", path: null },
      { enabled: false, id: "epic", installed: true, name: "Epic Games", path: null },
      { enabled: false, id: "gog", installed: false, name: "GOG Galaxy", path: null },
    ]),
    "1 of 2 on",
  );

  assert.equal(D.foldersSummary([]), "None");
  assert.equal(D.foldersSummary(["Games"]), "1 folder");
  assert.equal(D.foldersSummary(["Games", "More"]), "2 folders");

  assert.equal(D.hiddenSummary([]), "None");
  assert.equal(D.hiddenSummary([{ id: "a", store: "steam", title: "A" }]), "1 hidden");

  assert.equal(D.isValidFolderPath("D:\\Games"), true);
  assert.equal(D.isValidFolderPath("   "), false);
  assert.equal(D.isValidFolderPath("bad\u0007path"), false);
});

test("normalizeFoundState and normalizeGamesSettings handle partial or invalid inputs", () => {
  assert.equal(D.normalizeFoundState(null), null);
  const state = D.normalizeFoundState({
    adding: [{ id: "steam:1", message: "m", step: "bad_step", title: "One" }],
    finds: [{ cover: "  ", folder: "f", id: "epic:2", store: "unknown", title: "Two" }, { id: "" }],
    host_ready: 1,
    last_scan: " 09:15 ",
    scanning: false,
  });
  assert.equal(state?.host_ready, true);
  assert.equal(state?.last_scan, "09:15");
  assert.equal(state?.finds.length, 1);
  assert.equal(state?.finds[0].cover, null);
  assert.equal(state?.finds[0].store, "folder");
  assert.equal(state?.adding[0].step, "host");

  assert.equal(D.normalizeGamesSettings("nope"), null);
  const settings = D.normalizeGamesSettings({
    folders: ["Games", ""],
    hidden: [{ id: "h1", store: "gog", title: "Witcher" }],
    stores: [
      { enabled: true, id: "hoyoplay", installed: true, name: "HoYoPlay", path: null },
      { enabled: true, id: "steam", installed: true, name: "Steam", path: null },
      { enabled: true, id: "invalid", installed: true, name: "Bad", path: null },
    ],
  });
  assert.deepEqual(
    settings?.stores.map((s) => s.id),
    ["steam", "hoyoplay"],
  );
  assert.deepEqual(settings?.folders, ["Games"]);
  assert.equal(settings?.hidden.length, 1);
});
