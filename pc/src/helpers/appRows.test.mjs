import assert from "node:assert/strict";
import { test } from "node:test";
import { appRowsWithoutGames } from "./appRows.ts";

test("games are left out, the desktop always stays", () => {
  const rows = [
    { desktop: true, game_key: "apollo:d", uuid: "d" },
    { desktop: false, game_key: "apollo:g", uuid: "g" },
    { desktop: false, game_key: null, uuid: "linked" },
    { desktop: false, game_key: null, uuid: "steam" },
  ];
  const shown = appRowsWithoutGames(rows, new Set(["d", "linked"]));
  assert.deepEqual(shown.map((r) => r.uuid), ["d", "steam"]);
});

test("the host's own Desktop hides behind Windows Desktop, and shows when alone", () => {
  const builtIn = { desktop: true, name: "Desktop", uuid: "b" };
  const own = { desktop: true, name: "Windows Desktop", uuid: "w" };
  assert.deepEqual(appRowsWithoutGames([builtIn, own], new Set()).map((r) => r.uuid), ["w"]);
  assert.deepEqual(appRowsWithoutGames([builtIn], new Set()).map((r) => r.uuid), ["b"]);
});
