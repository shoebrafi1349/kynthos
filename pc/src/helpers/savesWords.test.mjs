import assert from "node:assert/strict";
import { test } from "node:test";
import { savedPlace, savedSize, savedWhen, whyNotBringBack } from "./savesWords.ts";

const now = new Date(2026, 11, 25, 0, 30);
const copy = { on_pc: true, on_server: false };
const view = { folder: "C:\\s", running: false, server: null };

test("days are calendar days in this PC's time", () => {
  assert.equal(savedWhen("2026-12-25T00:05:00", now), "Today, 00:05");
  assert.equal(savedWhen("2026-12-24T23:59:00", now), "Yesterday, 23:59");
  assert.equal(savedWhen("2026-12-20T09:07:00", now), "5 days ago, 09:07");
});

test("sizes stay readable", () => {
  assert.equal(savedSize(12), "under 1 KB");
  assert.equal(savedSize(2048), "2 KB");
  assert.equal(savedSize(14.2 * 1024 * 1024), "14.2 MB");
});

test("a copy can only be brought back when it can work", () => {
  assert.equal(whyNotBringBack(view, copy), null);
  assert.match(whyNotBringBack({ ...view, running: true }, copy), /Quit/);
  assert.match(whyNotBringBack({ ...view, folder: null }, copy), /folder/);
  const away = { on_pc: false, on_server: true };
  assert.match(whyNotBringBack({ ...view, server: "offline" }, away), /server/);
  assert.equal(whyNotBringBack({ ...view, server: "ok" }, away), null);
  assert.equal(savedPlace(away), "Home server");
});
