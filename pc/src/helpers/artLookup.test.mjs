// Run with: node --test src/helpers/artLookup.test.mjs
import assert from "node:assert/strict";
import { test } from "node:test";
import { makeArtLookup } from "./artLookup.ts";

const tick = () => new Promise((resolve) => setTimeout(resolve, 5));

test("a title is fetched once however often it is asked for", async () => {
  let calls = 0;
  const lookup = makeArtLookup(async (t) => {
    calls += 1;
    return `art:${t}`;
  });
  const [a, b] = await Promise.all([lookup("Hades"), lookup("  hades ")]);
  assert.equal(a, "art:Hades");
  assert.equal(b, "art:Hades");
  assert.equal(calls, 1);
});

test("a failed fetch is no art, never an error", async () => {
  const lookup = makeArtLookup(async () => {
    throw new Error("offline");
  });
  assert.equal(await lookup("Hades"), null);
  assert.equal(await makeArtLookup(async () => null)("x"), null);
});

test("only a few lookups run at a time", async () => {
  let live = 0;
  let peak = 0;
  const lookup = makeArtLookup(async (t) => {
    live += 1;
    peak = Math.max(peak, live);
    await tick();
    live -= 1;
    return t;
  }, 2);
  const all = await Promise.all(["a", "b", "c", "d", "e"].map(lookup));
  assert.deepEqual(all, ["a", "b", "c", "d", "e"]);
  assert.equal(peak, 2);
});
