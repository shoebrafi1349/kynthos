// Run with: node --test src/helpers/diskFloor.test.mjs
import assert from "node:assert/strict";
import { test } from "node:test";
import * as F from "./diskFloor.ts";

test("the floor moves in steps of 5 between 10 and 500", () => {
  assert.equal(F.stepFloorGb(50, 1), 55);
  assert.equal(F.stepFloorGb(50, -1), 45);
  assert.equal(F.stepFloorGb(10, -1), 10);
  assert.equal(F.stepFloorGb(500, 1), 500);
  assert.equal(F.stepFloorGb(495, 1), 500);
  assert.equal(F.stepFloorGb(15, -1), 10);
});

test("a saved value outside the range or off the steps is pulled in", () => {
  assert.equal(F.clampFloorGb(0), 10);
  assert.equal(F.clampFloorGb(4096), 500);
  assert.equal(F.clampFloorGb(52), 50);
  assert.equal(F.clampFloorGb(53), 55);
  assert.equal(F.clampFloorGb(Number.NaN), 10);
  assert.equal(F.stepFloorGb(7, 1), 15);
});

test("the buttons stop at the ends", () => {
  assert.equal(F.canStepFloor(10, -1), false);
  assert.equal(F.canStepFloor(10, 1), true);
  assert.equal(F.canStepFloor(500, 1), false);
  assert.equal(F.canStepFloor(500, -1), true);
});

test("the label says automatic until a value is saved", () => {
  assert.equal(F.floorLabel(50, false), "50 GB (automatic)");
  assert.equal(F.floorLabel(50, true), "50 GB");
  assert.equal(F.floorLabel(120, true), "120 GB");
});

test("a floor larger than the smallest drive is flagged", () => {
  const GB = 1024 * 1024 * 1024;
  const drives = [{ total_bytes: 500 * GB }, { total_bytes: 100 * GB }];
  assert.equal(F.smallestDriveBytes(drives), 100 * GB);
  assert.equal(F.floorExceedsSmallestDrive(150, drives), true);
  assert.equal(F.floorExceedsSmallestDrive(100, drives), false);
  assert.equal(F.floorExceedsSmallestDrive(50, drives), false);
  // No drive data means no warning.
  assert.equal(F.floorExceedsSmallestDrive(500, []), false);
  assert.equal(F.floorExceedsSmallestDrive(500, null), false);
  assert.equal(F.smallestDriveBytes([{ total_bytes: 0 }]), null);
});
