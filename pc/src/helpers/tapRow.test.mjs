import assert from "node:assert/strict";
import test from "node:test";
import { tapRow } from "./tapRow.ts";

const key = (k, inside = false) => {
  const row = {};
  let stopped = false;
  return { currentTarget: row, key: k, preventDefault: () => (stopped = true), stopped: () => stopped, target: inside ? {} : row };
};

test("Enter and Space press the row, other keys do not", () => {
  let n = 0;
  const p = tapRow(() => n++);
  const enter = key("Enter");
  p.onKeyDown(enter);
  p.onKeyDown(key(" "));
  p.onKeyDown(key("a"));
  assert.equal(n, 2);
  assert.equal(enter.stopped(), true);
  assert.equal(p.role, "button");
});

test("a key pressed on something inside the row is left alone", () => {
  let n = 0;
  tapRow(() => n++).onKeyDown(key("Enter", true));
  assert.equal(n, 0);
});
