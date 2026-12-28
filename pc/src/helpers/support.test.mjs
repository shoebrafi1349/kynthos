// Run with: node --test src/helpers/support.test.mjs
import assert from "node:assert/strict";
import { test } from "node:test";
import { codePath, inIndia, UPI_CODE, UPI_LINK } from "./support.ts";

test("the UPI link names the ID and no amount", () => {
  assert.equal(UPI_LINK, "upi://pay?pa=rafi.2000@yescred&pn=Rafi&cu=INR");
});

test("India by language or time zone, anywhere else by neither", () => {
  assert.equal(inIndia("en-IN", "Europe/Paris"), true);
  assert.equal(inIndia("en-US", "Asia/Calcutta"), true);
  assert.equal(inIndia("en-US", "Asia/Kolkata"), true);
  assert.equal(inIndia("en-US", "Europe/Paris"), false);
});

test("the code is square and every dark run lands inside the light edge", () => {
  for (const row of UPI_CODE) assert.equal(row.length, UPI_CODE.length);
  assert.equal(codePath(["101", "011"], 1), "M1 1h1v1h-1zM3 1h1v1h-1zM2 2h2v1h-2z");
});
