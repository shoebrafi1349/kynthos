// Run with: node --test src/stores/setupLogic.test.mjs  (Node 22.6+ strips the TypeScript types itself)
import assert from "node:assert/strict";
import { test } from "node:test";
import * as L from "./setupLogic.ts";

const status = (over = {}) => ({ existingInstall: false, failure: null, mode: "real", state: "welcome", step: 0, steps: [], ...over });

test("a plain string and an error object both normalise", () => {
  assert.equal(L.normalizeError("boom").message, "boom");
  assert.equal(L.normalizeError({ code: "notImplemented", message: "later" }).code, "notImplemented");
  assert.equal(L.isNotImplemented(L.normalizeError("not implemented yet")), true);
  assert.equal(L.isNotImplemented(L.normalizeError("disk full")), false);
  assert.equal(L.isUnknownCommand(L.normalizeError("Command setup_finish not found")), true);
});

test("every engine state maps to a wizard screen", () => {
  assert.equal(L.screenForState("notStarted"), "welcome");
  assert.equal(L.screenForState("checkResult"), "check");
  assert.equal(L.screenForState("installing"), "install");
  assert.equal(L.screenForState("restartNeeded"), "install");
  assert.equal(L.screenForState("failed"), "failure");
  assert.equal(L.screenForState("connectDevices"), "connect");
  assert.equal(L.screenForState("ready"), "ready");
  assert.equal(L.screenForState("done"), "done");
  assert.equal(L.stepperIndex("install"), 2);
});

test("the gate fails open and never shows the wizard for an existing install", () => {
  assert.equal(L.gateFor(null, false, false), "loading");
  assert.equal(L.gateFor(null, true, false), "app");
  assert.equal(L.gateFor(status({ existingInstall: true, state: "notStarted" }), true, false), "app");
  assert.equal(L.gateFor(status({ state: "done" }), true, false), "app");
  assert.equal(L.gateFor(status({ state: "welcome" }), true, false), "wizard");
  assert.equal(L.gateFor(status({ state: "done" }), true, true), "wizard");
});

test("progress events update one step without mutating the list", () => {
  const steps = [
    { id: "download", label: "d", percent: null, status: "active" },
    { id: "install", label: "i", percent: null, status: "todo" },
  ];
  const next = L.applyProgress(steps, { percent: 40, status: "active", stepId: "download" });
  assert.equal(next[0].percent, 40);
  assert.equal(steps[0].percent, null);
  assert.equal(next[1], steps[1]);
  assert.equal(L.etaMinutes(130), 3);
  assert.equal(L.etaMinutes(null), null);
});

test("check marks and result words", () => {
  assert.equal(L.markFor("ok").tone, "ok");
  assert.equal(L.markFor("warn").tone, "todo");
  assert.equal(L.markFor("bad").tone, "bad");
  assert.equal(L.markFor("later").tone, "wait");
  assert.equal(L.resultWord("todo", ""), "Will install");
  assert.equal(L.resultWord("ok", "Great"), "Great");
});

test("check screen helpers handle otherHost, low disk space, and stopped stepper", () => {
  const row = (id, status, result = "") => ({ detail: "", id, result, status, title: id });
  const sunItems = [row("windows", "ok"), row("gpu", "ok"), row("disk", "ok"), row("otherHost", "todo")];
  assert.equal(L.checkHasOtherHost(sunItems), true);
  assert.equal(L.checkDiskBad(sunItems), false);
  assert.equal(L.checkNeedsAttention(sunItems), true);
  assert.equal(L.checkEngineWillInstall(sunItems), false);
  assert.deepEqual(L.checkMarkFor(sunItems[3]), { symbol: "!", tone: "todo" });
  assert.equal(L.checkResultWord(sunItems[3]), "");
  assert.equal(L.checkHideStartButton(sunItems, false), false);

  const spaceItems = [row("windows", "ok"), row("disk", "bad", "Needs attention"), row("engine", "todo")];
  assert.equal(L.checkHasOtherHost(spaceItems), false);
  assert.equal(L.checkDiskBad(spaceItems), true);
  assert.equal(L.checkNeedsAttention(spaceItems), true);
  assert.equal(L.checkEngineWillInstall(spaceItems), true);
  assert.equal(L.checkHideStartButton(spaceItems, false), true);
  assert.equal(L.checkHideStartButton(spaceItems, true), false);

  assert.equal(L.stepperIndex("stopped"), 1);
});

test("a repair run is finished only when no step is waiting or working", () => {
  assert.equal(L.fixFinished([]), false);
  assert.equal(L.fixFinished([{ status: "done" }, { status: "active" }]), false);
  assert.equal(L.fixFinished([{ status: "done" }, { status: "skipped" }]), true);
  assert.equal(L.fixFailed([{ status: "done" }, { status: "failed" }]), true);
  const next = L.applyFixProgress([{ id: "a", status: "todo" }], "a", "done");
  assert.equal(next[0].status, "done");
});

test("pairing accepts camelCase and snake_case windows", () => {
  const now = Date.UTC(2026, 9, 9, 10, 0, 0);
  const a = L.normalizePairing({ code: "482917", expiresAt: "2026-10-09T10:10:00Z", link: "x", qrSvg: "<svg/>" }, now);
  const b = L.normalizePairing({ code: "111222", expires_at: "2026-10-09T10:05:00Z", qr_svg: "<svg/>" }, now);
  assert.equal(a.qrSvg, "<svg/>");
  assert.equal(L.secondsLeft(a.expiresAtMs, now), 600);
  assert.equal(L.secondsLeft(b.expiresAtMs, now), 300);
  assert.equal(L.secondsLeft(b.expiresAtMs, now + 999_000), 0);
  assert.equal(L.normalizePairing({}, now), null);
  assert.deepEqual(L.splitCode("48"), ["4", "8", "", "", "", ""]);
  assert.equal(L.cleanCode("12 34-56789"), "123456");
});

test("a device is added once and refreshed after", () => {
  const one = L.upsertDevice([], { id: "1", name: "Phone", role: "phone" });
  const two = L.upsertDevice(one, { id: "1", name: "Galaxy S24", role: "phone" });
  assert.equal(two.length, 1);
  assert.equal(two[0].name, "Galaxy S24");
  assert.equal(one[0].name, "Phone");
});

test("away steps follow the remote access state", () => {
  assert.equal(L.awayCurrentStep(null), 1);
  assert.equal(L.awayCurrentStep({ state: "notInstalled" }), 1);
  assert.equal(L.awayCurrentStep({ state: "needsLogin" }), 2);
  assert.equal(L.awayCurrentStep({ state: "waiting" }), 2);
  assert.equal(L.awayCurrentStep({ state: "running" }), 3);
});

test("dates read in local time without toISOString", () => {
  const now = new Date(2026, 9, 9, 12, 0, 0);
  const at = (d, h, m) => new Date(2026, 9, d, h, m, 0).toUTCString();
  assert.equal(L.whenLabel(at(9, 9, 12), now), "Today, 9:12 AM");
  assert.equal(L.whenLabel(at(8, 21, 41), now), "Yesterday, 9:41 PM");
  assert.equal(L.whenLabel(at(6, 8, 0), now), "Tuesday");
  assert.equal(L.whenLabel(at(1, 8, 0), now), "1/10/2026");
  assert.equal(L.whenLabel("nonsense", now), "");
});

test("a picked folder gives its drive", () => {
  assert.equal(L.drivePrefix("d:\\Games"), "D:");
  assert.equal(L.drivePrefix("\\\\server\\share"), null);
  assert.equal(L.formatGb(39 * 1024 ** 3), "39 GB");
});

test("an install that is already set up is asked to be kept, a started wizard is left alone", () => {
  assert.equal(L.needsExistingCheck(null), false);
  assert.equal(L.needsExistingCheck(status({ state: "notStarted" })), true);
  assert.equal(L.needsExistingCheck(status({ state: "welcome" })), true);
  assert.equal(L.needsExistingCheck(status({ existingInstall: true, state: "welcome" })), true);
  assert.equal(L.needsExistingCheck(status({ existingInstall: true, state: "done" })), false);
  assert.equal(L.needsExistingCheck(status({ state: "checkResult" })), false);
  assert.equal(L.needsExistingCheck(status({ state: "installing" })), false);
  assert.equal(L.isNoExistingInstall({ code: "noExistingInstall", details: null, message: "" }), true);
  assert.equal(L.isNoExistingInstall({ code: "unknown", details: null, message: "" }), false);
});

test("the gate shows the normal app when the engine could not say whether this PC is set up", () => {
  assert.equal(L.gateFor(status({ state: "welcome" }), true, false, true), "app");
  assert.equal(L.gateFor(status({ state: "welcome" }), true, false, false), "wizard");
  assert.equal(L.gateFor(status({ state: "welcome" }), false, false, true), "loading");
});

test("after Cancel the engine's own screen stays when it is mid-install or failed", () => {
  assert.equal(L.viewAfterCancel("restartNeeded"), null);
  assert.equal(L.viewAfterCancel("downloading"), null);
  assert.equal(L.viewAfterCancel("failed"), null);
  assert.equal(L.viewAfterCancel("readyToInstall"), "welcome");
  assert.equal(L.viewAfterCancel("welcome"), "welcome");
});

test("the matching number is read from any spelling and shown in two pairs", () => {
  assert.equal(L.readMatchNumber({ matchNumber: "473128" }), "473128");
  assert.equal(L.readMatchNumber({ matchNumber: 473128 }), "473128");
  assert.equal(L.readMatchNumber({ match_number: "473 128" }), "473128");
  assert.equal(L.readMatchNumber({ matchNumber: "473" }), null);
  assert.equal(L.readMatchNumber({ matchNumber: "47311" }), null);
  assert.equal(L.readMatchNumber({}), null);
  assert.equal(L.readMatchNumber(null), null);
  assert.deepEqual(L.matchPairs("4731"), ["47", "31"]);
  assert.deepEqual(L.matchPairs(null), ["", ""]);
});

test("a request-flow number has 6 digits, grouped as 293 680; a code-flow number keeps 4", () => {
  assert.equal(L.readMatchNumber({ number: "293680", source: "request" }), "293680");
  assert.equal(L.readMatchNumber({ number: "293 680", source: "request" }), "293680");
  assert.equal(L.readMatchNumber({ number: "045728", source: "request" }), "045728");
  assert.equal(L.readMatchNumber({ number: "4731", source: "request" }), null);
  assert.equal(L.readMatchNumber({ number: "293680", source: "code" }), "293680");
  assert.equal(L.readMatchNumber({ number: "4731", source: "code" }), null);
  assert.equal(L.readMatchNumber({ number: "29368", source: "request" }), null);
  assert.equal(L.readMatchNumber({ number: "2936801", source: "request" }), null);
  assert.equal(L.readMatchNumber({ number: "293680" }), "293680");
  assert.deepEqual(L.matchPairs("293680"), ["293", "680"]);
  assert.equal(L.formatMatchNumber("293680"), "293 680");
  assert.equal(L.formatMatchNumber("045728"), "045 728");
  assert.equal(L.formatMatchNumber("4731"), "47 31");
  assert.equal(L.formatMatchNumber(null), "");
});

test("a number typed from a device screen keeps only its six digits", () => {
  assert.equal(L.typedNumberDigits("293 680"), "293680");
  assert.equal(L.typedNumberDigits(" 29-36 80 "), "293680");
  assert.equal(L.typedNumberDigits("29368012"), "293680");
  assert.equal(L.typedNumberDigits("abc"), "");
});

test("the 'did not finish' notice needs an address and drops control characters", () => {
  assert.deepEqual(L.readAbandoned({ address: "192.168.1.77", at: "2026-10-14T16:00:00+05:30" }), {
    address: "192.168.1.77",
    at: "2026-10-14T16:00:00+05:30",
  });
  assert.equal(L.readAbandoned({ address: "  192.168.1.5\u0007\n " }).address, "192.168.1.5");
  assert.equal(L.readAbandoned({ address: "" }), null);
  assert.equal(L.readAbandoned({ address: 5 }), null);
  assert.equal(L.readAbandoned(null), null);
  assert.equal(L.readAbandoned({ address: "x".repeat(200) }).address.length, 64);
  assert.equal(L.readAbandoned({ address: "10.0.0.1" }).at, "");
});

test("pairing requests: expired ones drop, repeats collapse, lookalike names are flagged", () => {
  const now = Date.UTC(2026, 9, 9, 10, 0, 0);
  const req = (id, name, at) => ({ deviceKind: "tv", deviceName: name, expiresAt: at, fromIp: "192.168.1.101", requestId: id });
  const live = req("a", "Living room TV", "2026-10-09T10:02:00Z");
  const dead = req("b", "Old TV", "2026-10-09T09:59:00Z");
  const newer = { ...live, fromIp: "192.168.1.10" };
  const open = L.openRequests([live, dead, newer], now);
  assert.equal(open.length, 1);
  assert.equal(open[0].fromIp, "192.168.1.10");
  assert.equal(L.hasLookalikes([live, req("c", " living room tv ", "2026-10-09T10:02:00Z")]), true);
  assert.equal(L.hasLookalikes([live, req("c", "Kitchen TV", "2026-10-09T10:02:00Z")]), false);
  assert.equal(L.requestExpiryMs(dead, now), Date.parse("2026-10-09T09:59:00Z"));
  assert.equal(L.requestExpiryMs(req("z", "x", "nonsense"), now), now + 120_000);
  assert.equal(L.kindWord("tv"), "TV");
  assert.equal(L.kindWord("phone"), "Phone");
});

const item = (id, status, fixable, over = {}) => ({ detail: `${id} detail`, fixable, id, status, title: `${id} title`, ...over });

test("the fix button needs a fixable item that is not ok", () => {
  assert.equal(L.canFixIt(null), false);
  assert.equal(L.canFixIt([]), false);
  assert.equal(L.canFixIt([item("engine", "ok", true)]), false);
  assert.equal(L.canFixIt([item("lan", "warn", false)]), false);
  assert.equal(L.canFixIt([item("lan", "warn", false), item("engine", "bad", true)]), true);
});

test("the first problem is the worst one, and null when all is well", () => {
  assert.equal(L.firstProblem([item("a", "ok", false)]), null);
  assert.equal(L.firstProblem(null), null);
  assert.equal(L.firstProblem([item("a", "warn", false), item("b", "bad", false)]).id, "b");
  assert.equal(L.firstProblem([item("a", "ok", false), item("b", "warn", false), item("c", "warn", false)]).id, "b");
});

test("a repair run where every step was skipped says nothing needed fixing", () => {
  assert.equal(L.fixOutcome([], true, false), "running");
  assert.equal(L.fixOutcome([], false, true), "nothing");
  assert.equal(L.fixOutcome([{ status: "active" }], false, true), "running");
  assert.equal(L.fixOutcome([{ status: "skipped" }, { status: "skipped" }], false, true), "nothing");
  assert.equal(L.fixOutcome([{ status: "skipped" }, { status: "done" }], false, true), "fixed");
  assert.equal(L.fixOutcome([{ status: "done" }, { status: "failed" }], false, true), "failed");
  assert.equal(L.fixOutcome([{ status: "done" }], true, true), "running");
  assert.equal(L.fixRunIsEmpty([]), true);
  assert.equal(L.fixRunIsEmpty([{ status: "done" }]), false);
});

test("a repair call that errored is a failure, never 'nothing needed fixing'", () => {
  // startFix: call errors -> steps stay [], running goes false, completed never set.
  assert.equal(L.fixOutcome([], false, false), "failed");
  // startFix: call answers with no steps -> completed, nothing to do.
  assert.equal(L.fixOutcome([], false, true), "nothing");
  // startFix: call answers, steps still working, then finish through progress events.
  assert.equal(L.fixOutcome([{ status: "active" }], false, true), "running");
  assert.equal(L.fixOutcome([{ status: "done" }], false, true), "fixed");
});

test("only a device paired in this session says connected just now", () => {
  const now = new Date(2026, 9, 14, 12, 0, 0);
  const old = { id: "a", lastSeen: "2026-10-13T21:41:00+05:30", name: "S24", role: "phone" };
  assert.deepEqual(L.deviceSeen({ ...old, fresh: true }, now), { kind: "justNow" });
  assert.deepEqual(L.deviceSeen(old, now), { kind: "seen", when: "yesterday, 9:41 PM" });
  assert.deepEqual(L.deviceSeen({ id: "b", lastSeen: null, name: "TV", role: "tv" }, now), { kind: "never" });
});

test("a refreshed device list keeps the fresh mark", () => {
  const merged = L.mergePeers(
    [{ fresh: true, id: "a", name: "S24", role: "phone" }, { id: "b", name: "TV", role: "tv" }],
    [{ id: "a", name: "S24", role: "phone" }, { id: "b", name: "TV", role: "tv" }, { id: "c", name: "New", role: "phone" }],
  );
  assert.deepEqual(merged.map((p) => !!p.fresh), [true, false, false]);
});

test("the LAN failure toast shows only when the status still disagrees", () => {
  assert.equal(L.lanFailureStillApplies(true, true), false);
  assert.equal(L.lanFailureStillApplies(true, false), true);
  assert.equal(L.lanFailureStillApplies(false, false), false);
  assert.equal(L.lanFailureStillApplies(true, null), true);
});

test("the About card says what is true about home Wi-Fi", () => {
  assert.equal(L.remoteApiReach(true), "Away connection, home Wi-Fi and this PC");
  assert.equal(L.remoteApiReach(false), "Away connection and this PC only");
  assert.equal(L.remoteApiReach(null), "Away connection and this PC");
  assert.equal(L.homeNetworkLine("192.168.1.5", false), "192.168.1.5 (not exposed)");
  assert.match(L.homeNetworkLine("192.168.1.5", true), /home Wi-Fi/);
  assert.equal(L.homeNetworkLine("192.168.1.5", null), "192.168.1.5");
  assert.equal(L.homeNetworkLine(null, true), "unknown");
});

test("last seen reads like the mock-up: today, yesterday, then day and month", () => {
  const now = new Date(2026, 9, 14, 20, 0, 0);
  const at = (d, h, m) => new Date(2026, 9, d, h, m, 0).toISOString();
  assert.equal(L.seenWhen(at(14, 16, 40), now), "today, 4:40 PM");
  assert.equal(L.seenWhen(at(13, 21, 41), now), "yesterday, 9:41 PM");
  assert.equal(L.seenWhen(at(9, 18, 12), now), "9 Oct, 6:12 PM");
  assert.equal(L.seenWhen(new Date(2025, 11, 31, 0, 5, 0).toISOString(), now), "31 Dec 2025, 12:05 AM");
  assert.equal(L.seenWhen(at(15, 9, 0), now), "today, 9:00 AM");
  assert.equal(L.seenWhen(null, now), "");
  assert.equal(L.seenWhen("nonsense", now), "");
});

test("the Allow dialog starts with a friendly name", () => {
  assert.equal(L.friendlyDeviceName("Galaxy S24", "phone"), "Galaxy S24");
  assert.equal(L.friendlyDeviceName("Note 20 Ultra", "phone"), "Note 20 Ultra");
  assert.equal(L.friendlyDeviceName("SCG06", "phone"), "New phone");
  assert.equal(L.friendlyDeviceName("SCG06", "tv"), "New TV");
  assert.equal(L.friendlyDeviceName("SM-S921B", "phone"), "New phone");
  assert.equal(L.friendlyDeviceName("Galaxy S24 SM-S921B", "phone"), "Galaxy S24");
  assert.equal(L.friendlyDeviceName("Galaxy S24 (SM-S921B)", "phone"), "Galaxy S24");
  assert.equal(L.friendlyDeviceName("Living room TV", "tv"), "Living room TV");
  assert.equal(L.friendlyDeviceName("Pixel 8 Pro", "phone"), "Pixel 8 Pro");
  assert.equal(L.friendlyDeviceName("", "tv"), "New TV");
  assert.equal(L.friendlyDeviceName(null, "phone"), "New phone");
  assert.equal(L.friendlyDeviceName("Pho\nne\u0007 A", "phone"), "Pho ne A");
  assert.equal(L.friendlyDeviceName("x".repeat(80), "phone").length, 40);
});

test("a typed device name is trimmed, 1 to 40 characters, with no control characters", () => {
  assert.equal(L.validDeviceName("  Galaxy S24 "), "Galaxy S24");
  assert.equal(L.validDeviceName("a".repeat(40)).length, 40);
  assert.equal(L.validDeviceName("a".repeat(41)), null);
  assert.equal(L.validDeviceName("   "), null);
  assert.equal(L.validDeviceName(""), null);
  assert.equal(L.validDeviceName("Pho\tne"), null);
  assert.equal(L.validDeviceName("Pho\u0007ne"), null);
  assert.equal(L.validDeviceName("é".repeat(40)).length, 40);
  assert.equal(L.renameTarget("Galaxy S24", "SCG06"), "Galaxy S24");
  assert.equal(L.renameTarget("SCG06", "SCG06"), null);
  assert.equal(L.renameTarget("", "SCG06"), null);
});

test("the device that was just allowed is found in the refreshed list", () => {
  const after = [
    { id: "a", name: "S24" },
    { id: "b", name: "SCG06" },
  ];
  assert.equal(L.findNewDeviceId(["a"], after, "SCG06"), "b");
  assert.equal(L.findNewDeviceId(["a", "b"], after, "SCG06"), null);
  const two = [...after, { id: "c", name: "SCG06" }, { id: "d", name: "Other" }];
  assert.equal(L.findNewDeviceId(["a"], two, "Other"), "d");
  assert.equal(L.findNewDeviceId(["a"], two, "SCG06"), null);
  assert.equal(L.findNewDeviceId(["a"], [{ id: "a", name: "S24" }, { id: "x", name: "y" }], "  y "), "x");
});

test("a found game is added through the add-game request, keyed by its exe path", () => {
  const game = { exe: "D:/Games/Hades/Hades.exe", folder: "D:\\Games\\Hades", title: "Hades" };
  assert.equal(L.foundGameKey(game.exe), "local:d:\\games\\hades\\hades.exe");
  assert.equal(L.foundGameKey("  D:\\Games\\Hades\\Hades.exe "), L.foundGameKey(game.exe));
  assert.deepEqual(L.foundGameRequest(game, "https://art/x.png"), {
    cover_url: "https://art/x.png",
    exe: game.exe,
    game_key: "local:d:\\games\\hades\\hades.exe",
    title: "Hades",
    working_dir: null,
  });
  assert.equal(L.foundGameRequest(game, null).cover_url, null);
});

test("the health banner has a button only for a problem Kynthos can fix", () => {
  const item = (status, fixable) => ({ detail: "d", fixable, id: "x", status, title: "t" });
  assert.equal(L.bannerKind([item("ok", false)]), "none");
  assert.equal(L.bannerKind(null), "none");
  assert.equal(L.bannerKind([item("bad", true)]), "fix");
  assert.equal(L.bannerKind([item("warn", false)]), "note");
  assert.equal(L.bannerKind([item("warn", false), item("bad", true)]), "fix");
  assert.equal(L.bannerKind([item("ok", true)]), "none");
});

test("a name with hidden direction or zero-width characters is refused", () => {
  const hidden = [0x200b, 0x200c, 0x200d, 0x200e, 0x200f, 0x202a, 0x202b, 0x202c, 0x202d, 0x202e, 0x2060, 0x2066, 0x2067, 0x2068, 0x2069, 0xfeff, 0x061c, 0x00ad];
  for (const cp of hidden) {
    assert.equal(L.validDeviceName(`Pho${String.fromCodePoint(cp)}ne`), null, cp.toString(16));
  }
  assert.equal(L.validDeviceName("Galaxy S24"), "Galaxy S24");
});

test("hidden characters are stripped from the name the Allow dialog starts with", () => {
  assert.equal(L.friendlyDeviceName("Gal\u200baxy\u202e S24", "phone"), "Galaxy S24");
});

test("a Deny for a request that is no longer waiting counts as done", () => {
  assert.equal(L.isRequestGone(L.normalizeError("That request is no longer waiting.")), true);
  assert.equal(L.isRequestGone(L.normalizeError("No device is waiting for that.")), true);
  assert.equal(L.isRequestGone(L.normalizeError("The PC is busy.")), false);
  assert.equal(L.isRequestGone(null), false);
});

test("PlayNow later ids parse safely, stay in fixed order, and yield to done state", () => {
  assert.deepEqual(L.parseLaterIds(null), []);
  assert.deepEqual(L.parseLaterIds("not json"), []);
  assert.deepEqual(L.parseLaterIds('{"a":1}'), []);
  assert.deepEqual(L.parseLaterIds('["lights","bogus","art","lights"]'), ["art", "lights"]);

  const added = L.addLaterId(["lights"], "art");
  assert.deepEqual(added, ["art", "lights"]);
  assert.deepEqual(L.addLaterId(added, "art"), ["art", "lights"]);
  assert.deepEqual(L.removeLaterId(added, "art"), ["lights"]);

  const parts = L.partitionNiceItems({ art: true, away: true }, ["art", "wake"]);
  assert.deepEqual(parts.active, [
    { id: "art", status: "done" },
    { id: "away", status: "done" },
    { id: "unlock", status: "idle" },
    { id: "lights", status: "idle" },
  ]);
  assert.deepEqual(parts.later, ["wake"]);
});

test("only a device that says it is a TV is let in as one", () => {
  assert.equal(L.roleForKind("tv"), "tv");
  for (const kind of ["phone", "", null, undefined, "TV box"]) assert.equal(L.roleForKind(kind), "phone");
});

test("a device has to ask again after 90 days, counted from its last use or its pairing", () => {
  const now = Date.parse("2026-12-24T12:00:00Z");
  const ago = (days) => new Date(now - days * 86_400_000).toISOString();
  assert.equal(L.isDeviceExpired({ last_seen: ago(94), paired_at: ago(200) }, now), true);
  assert.equal(L.isDeviceExpired({ last_seen: ago(90), paired_at: ago(200) }, now), false);
  assert.equal(L.isDeviceExpired({ last_seen: null, paired_at: ago(91) }, now), true);
  assert.equal(L.isDeviceExpired({ last_seen: ago(94), paired_at: ago(1) }, now), false);
  assert.equal(L.isDeviceExpired({ last_seen: null, paired_at: "broken" }, now), false);
});

test("a device counts as online for three minutes, and Tailscale addresses are away from home", () => {
  const now = Date.parse("2026-12-24T12:00:00Z");
  const seen = (ms) => ({ last_seen: new Date(now - ms).toISOString(), paired_at: "" });
  assert.equal(L.isDeviceOnline(seen(60_000), now), true);
  assert.equal(L.isDeviceOnline(seen(240_000), now), false);
  assert.equal(L.isDeviceOnline({ last_seen: null, paired_at: "" }, now), false);
  for (const ip of ["100.64.0.20", "100.127.1.1", "::ffff:100.90.1.2"]) assert.equal(L.isAwayAddress(ip), true);
  for (const ip of ["100.63.0.1", "100.128.0.1", "192.168.1.12", "", null]) assert.equal(L.isAwayAddress(ip), false);
});

test("any trace of a guest pass makes a guest", () => {
  const plain = { expires_at: null, guest: false, paired_at: "2026-12-25T10:00:00Z" };
  assert.equal(L.isGuest(plain), false);
  assert.equal(L.isGuest({}), false);
  assert.equal(L.isGuest({ ...plain, guest: true }), true);
  assert.equal(L.isGuest({ ...plain, expires_at: "soon" }), true);
  assert.equal(L.isGuest({ ...plain, created_via: "guest" }), true);
});

test("time left on a guest pass, and over when the end cannot be read", () => {
  const now = Date.parse("2026-12-25T16:10:00Z");
  assert.equal(L.guestLeftWords(L.guestLeftMs("2026-12-25T18:30:00Z", now)), "2h 20m left");
  assert.equal(L.guestLeftWords(60 * 60_000), "1h left");
  assert.equal(L.guestLeftWords(9 * 60_000 + 1), "10 min left");
  assert.equal(L.guestLeftWords(1), "1 min left");
  assert.equal(L.guestLeftMs("2026-12-25T16:10:00Z", now), 0);
  assert.equal(L.guestLeftMs("soon", now), 0);
  assert.equal(L.guestLeftMs(null, now), 0);
});

test("the end is shown on this PC's clock, and a pass made after 23:00 is called out", () => {
  const midnight = new Date(2026, 11, 26, 0, 0);
  const at = (h, m) => new Date(2026, 11, 25, h, m).getTime();
  assert.equal(L.clock24(midnight.toISOString()), "00:00");
  assert.equal(L.clock24("soon"), "");
  assert.equal(L.isShortPass(midnight.toISOString(), at(21, 0)), false);
  assert.equal(L.isShortPass(midnight.toISOString(), at(23, 0)), false);
  assert.equal(L.isShortPass(new Date(2026, 11, 26, 0, 40).toISOString(), at(23, 40)), true);
});

test("a pairing window says when it is for a guest", () => {
  const until = "2026-12-25T18:30:00+00:00";
  assert.equal(L.normalizePairing({ code: "123456", guestUntil: until }, 0).guestUntil, until);
  assert.equal(L.normalizePairing({ code: "123456" }, 0).guestUntil, null);
});
