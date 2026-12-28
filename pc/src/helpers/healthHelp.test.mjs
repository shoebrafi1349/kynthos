// Run with: node --test src/helpers/healthHelp.test.mjs
import assert from "node:assert/strict";
import { test } from "node:test";
import * as H from "./healthHelp.ts";

test("only Windows Settings pages are allowed", () => {
  assert.equal(H.isSettingsUri("ms-settings:network-wifi"), true);
  assert.equal(H.isSettingsUri("ms-settings:"), false);
  assert.equal(H.isSettingsUri("https://example.com"), false);
  assert.equal(H.isSettingsUri("ms-settings:network-wifi&calc.exe"), false);
  assert.equal(H.isSettingsUri("MS-SETTINGS:network"), false);
  assert.equal(H.isSettingsUri(null), false);
});

test("a help action needs a label and a Settings address", () => {
  const ok = { helpAction: { label: " Open Windows settings ", uri: "ms-settings:network-wifi" } };
  assert.deepEqual(H.helpActionOf(ok), { label: "Open Windows settings", uri: "ms-settings:network-wifi" });
  assert.equal(H.helpActionOf({}), null);
  assert.equal(H.helpActionOf(null), null);
  assert.equal(H.helpActionOf({ helpAction: { label: "Go", uri: "file:///C:/x.exe" } }), null);
  assert.equal(H.helpActionOf({ helpAction: { label: "  ", uri: "ms-settings:network-wifi" } }), null);
});

test("the since time is read as written, in 12-hour form", () => {
  assert.equal(H.formatSinceTime("2026-10-24T18:40:00+05:30"), "6:40 PM");
  assert.equal(H.formatSinceTime("2026-10-24T09:05:00+05:30"), "9:05 AM");
  assert.equal(H.formatSinceTime("2026-10-24T00:10:00+05:30"), "12:10 AM");
  assert.equal(H.formatSinceTime("2026-10-24T12:00:00+05:30"), "12:00 PM");
  assert.equal(H.formatSinceTime("garbage"), null);
  assert.equal(H.formatSinceTime(null), null);
});

test("only the plain Travel mode sentences are shown, never a raw error", () => {
  const fallback = "Could not change Travel mode. Try again.";
  assert.equal(H.plainTravelError("Could not reach the streaming host.", fallback), "Could not reach the streaming host.");
  assert.equal(
    H.plainTravelError("Could not change the Windows power plan. Could not reach the streaming host.", fallback),
    "Could not change the Windows power plan. Could not reach the streaming host.",
  );
  assert.equal(H.plainTravelError("powercfg /setactive failed", fallback), fallback);
  assert.equal(H.plainTravelError("", fallback), fallback);
  assert.equal(H.plainTravelError(undefined, fallback), fallback);
});
