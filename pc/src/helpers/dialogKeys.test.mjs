// Run with: node --test src/helpers/dialogKeys.test.mjs
import assert from "node:assert/strict";
import { test } from "node:test";
import * as D from "./dialogKeys.ts";

const esc = (over = {}) => ({ defaultPrevented: false, isComposing: false, key: "Escape", target: { tagName: "DIV" }, ...over });

test("only the topmost dialog answers Esc", () => {
  const stack = D.pushDialog(D.pushDialog([], "drawer"), "popup");
  assert.equal(D.shouldCloseOnEsc(esc(), stack, "popup"), true);
  assert.equal(D.shouldCloseOnEsc(esc(), stack, "drawer"), false);
  assert.equal(D.shouldCloseOnEsc(esc(), D.removeDialog(stack, "popup"), "drawer"), true);
});

test("Esc is ignored when handled, composing, or typing in a field", () => {
  const stack = ["a"];
  assert.equal(D.shouldCloseOnEsc(esc({ defaultPrevented: true }), stack, "a"), false);
  assert.equal(D.shouldCloseOnEsc(esc({ isComposing: true }), stack, "a"), false);
  for (const tagName of ["INPUT", "textarea", "SELECT"]) {
    assert.equal(D.shouldCloseOnEsc(esc({ target: { tagName } }), stack, "a"), false);
  }
  assert.equal(D.shouldCloseOnEsc(esc({ target: { isContentEditable: true, tagName: "DIV" } }), stack, "a"), false);
  assert.equal(D.shouldCloseOnEsc(esc({ target: null }), stack, "a"), true);
});

test("other keys never close, and an empty stack closes nothing", () => {
  assert.equal(D.shouldCloseOnEsc(esc({ key: "Enter" }), ["a"], "a"), false);
  assert.equal(D.shouldCloseOnEsc(esc(), [], "a"), false);
});

test("push is immutable and de-duplicates; open and close track the module stack", () => {
  const base = ["a"];
  const next = D.pushDialog(base, "b");
  assert.deepEqual(base, ["a"]);
  assert.deepEqual(D.pushDialog(next, "a"), ["b", "a"]);
  const one = D.openDialog();
  const two = D.openDialog();
  assert.equal(D.currentStack().at(-1), two);
  D.closeDialog(two);
  assert.equal(D.currentStack().at(-1), one);
  D.closeDialog(one);
  assert.equal(D.currentStack().includes(one), false);
});
