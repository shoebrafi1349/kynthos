// Run with: node --test src/helpers/addAttention.test.mjs
import assert from "node:assert/strict";
import { test } from "node:test";
import { addAttentionMessage } from "./plainWords.ts";

test("not configured tells the user to set up the streaming engine", () => {
  assert.equal(
    addAttentionMessage({ reason: "notConfigured", title: "Sekiro" }),
    "Finished installing Sekiro. Set up the streaming engine to add it to your phone and TV.",
  );
});

test("no executable tells the user to add it from the game page", () => {
  assert.equal(
    addAttentionMessage({ reason: "noExecutable", title: "Sekiro" }),
    "Finished installing Sekiro, but Kynthos could not find the game's program. Add it from the game page.",
  );
});

test("unknown or missing reason shows nothing; blank title falls back", () => {
  assert.equal(addAttentionMessage({ reason: "other", title: "X" }), null);
  assert.equal(addAttentionMessage(null), null);
  assert.match(addAttentionMessage({ reason: "noExecutable", title: "  " }), /^Finished installing your game,/);
});
