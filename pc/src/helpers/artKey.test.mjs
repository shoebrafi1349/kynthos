// Run with: node --test src/helpers/artKey.test.mjs
import assert from "node:assert/strict";
import { test } from "node:test";
import { CLIPBOARD_WATCH_MS, isKeyShaped, isWatching, missingCount, tileInitial } from "./artKey.ts";

test("a key is exactly 32 letters and digits", () => {
  assert.equal(isKeyShaped("0123456789abcdef0123456789ABCDEF"), true);
  assert.equal(isKeyShaped("0123456789abcdef0123456789ABCDE"), false);
  assert.equal(isKeyShaped("0123456789abcdef0123456789ABCDE-"), false);
  assert.equal(isKeyShaped(" 0123456789abcdef0123456789ABCDEF"), false);
  assert.equal(isKeyShaped(""), false);
});

test("the clipboard is only watched for five minutes after the page was opened", () => {
  assert.equal(isWatching(null, 1000, false), false);
  assert.equal(isWatching(1000, 1000 + CLIPBOARD_WATCH_MS, false), true);
  assert.equal(isWatching(1000, 1001 + CLIPBOARD_WATCH_MS, false), false);
  assert.equal(isWatching(1000, 2000, true), false);
});

test("a blank tile shows the first letter of the title", () => {
  assert.equal(tileInitial("  genshin Impact"), "G");
  assert.equal(tileInitial(""), "?");
});

test("the missing count waits until every game was looked up", () => {
  assert.equal(missingCount({ a: "has" }, 3), null);
  assert.equal(missingCount({ a: "has", b: "none", c: "none" }, 3), 2);
  assert.equal(missingCount({}, 0), 0);
});
