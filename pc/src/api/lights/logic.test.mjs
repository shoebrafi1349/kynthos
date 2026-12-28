// Run with: node --test src/api/lights/logic.test.mjs
import assert from "node:assert/strict";
import { test } from "node:test";
import * as L from "./logic.ts";

const daylight = {
  city_id: "mumbai",
  city_name: "Mumbai",
  sunrise: "06:30",
  sunset: "18:15",
};

const fxStill = {
  has_speed: false,
  id: "still",
  name: "Still",
  slots_max: 1,
  slots_min: 1,
  styles: [],
};

const fxWave = {
  has_speed: true,
  id: "wave",
  name: "Wave",
  slots_max: 0,
  slots_min: 0,
  styles: ["Wave 1", "Wave 2", "Wave 3", "Wave 4"],
};

const fxGradient = {
  has_speed: true,
  id: "gradient",
  name: "Gradient",
  slots_max: 4,
  slots_min: 2,
  styles: [],
};

const parts = [
  {
    default_name: "Graphics card",
    hidden: false,
    id: "gpu:all",
    kind: "gpu",
    name: "Graphics card",
  },
];

test("effectSlots returns min and max bounds", () => {
  assert.deepEqual(L.effectSlots(fxStill), { max: 1, min: 1 });
  assert.deepEqual(L.effectSlots(fxWave), { max: 0, min: 0 });
  assert.deepEqual(L.effectSlots(fxGradient), { max: 4, min: 2 });
  assert.deepEqual(L.effectSlots(undefined), { max: 1, min: 1 });
});

test("normalizeColorsForEffect pads, trims, and clears colors", () => {
  assert.deepEqual(L.normalizeColorsForEffect(["#ff0000"], fxWave), []);
  assert.deepEqual(L.normalizeColorsForEffect(["#ff0000"], fxGradient), [
    "#FF0000",
    "#FF0000",
  ]);
  assert.deepEqual(
    L.normalizeColorsForEffect(
      ["#111111", "#222222", "#333333", "#444444", "#555555"],
      fxGradient,
    ),
    ["#111111", "#222222", "#333333", "#444444"],
  );
  assert.deepEqual(L.normalizeColorsForEffect(["not-a-hex"], fxStill), [
    "#3B82F6",
  ]);
});

test("normalizeLookForEffect updates wave_style and part color counts", () => {
  const startLook = {
    brightness: 120,
    effect: "still",
    parts: { "gpu:all": { colors: ["#3b82f6"], on: true } },
    speed: -5,
    wave_style: null,
  };
  const waveLook = L.normalizeLookForEffect(startLook, fxWave, parts);
  assert.equal(waveLook.brightness, 100);
  assert.equal(waveLook.speed, 0);
  assert.equal(waveLook.wave_style, "Wave 1");
  assert.deepEqual(waveLook.parts["gpu:all"].colors, []);

  const gradLook = L.normalizeLookForEffect(waveLook, fxGradient, parts);
  assert.equal(gradLook.wave_style, null);
  assert.equal(gradLook.parts["gpu:all"].colors.length, 2);
});

test("dayChipsText formats everyday, weekdays, weekends, and custom sets", () => {
  assert.equal(L.dayChipsText([0, 1, 2, 3, 4, 5, 6]), "Every day");
  assert.equal(L.dayChipsText([0, 1, 2, 3, 4]), "Weekdays");
  assert.equal(L.dayChipsText([5, 6]), "Weekends");
  assert.equal(L.dayChipsText([4, 0, 2]), "Mon, Wed, Fri");
  assert.equal(L.dayChipsText([]), "No days");
});

test("scheduleSummaryText formats daylight and fixed times", () => {
  const profiles = [
    {
      built_in: true,
      id: "sunset",
      look: {
        brightness: 80,
        effect: "gradient",
        parts: {},
        speed: 40,
        wave_style: null,
      },
      name: "Sunset",
    },
  ];
  assert.equal(
    L.scheduleSummaryText(
      {
        days: [0, 1],
        end: "23:00",
        id: "s1",
        name: "Evening",
        profile_id: "sunset",
        start: "sunset",
      },
      profiles,
      daylight,
    ),
    "At sunset (18:15) to 23:00, Sunset",
  );
  assert.equal(
    L.scheduleSummaryText(
      {
        days: [0, 1],
        end: "sunrise",
        id: "s2",
        name: "Night",
        profile_id: null,
        start: "23:00",
      },
      profiles,
      daylight,
    ),
    "23:00 to At sunrise (06:30), Lights off",
  );
});

test("buildTimelineSegments splits overnight schedules and activeScheduleAt picks later match", () => {
  const profiles = [
    {
      built_in: true,
      id: "chill",
      look: {
        brightness: 70,
        effect: "still",
        parts: { "gpu:all": { colors: ["#3B82F6"], on: true } },
        speed: 50,
        wave_style: null,
      },
      name: "Chill blue",
    },
  ];
  const schedules = [
    {
      days: [4],
      end: "02:00",
      id: "fri-late",
      name: "Friday late",
      profile_id: "chill",
      start: "22:00",
    },
    {
      days: [5],
      end: "03:00",
      id: "sat-override",
      name: "Saturday early",
      profile_id: null,
      start: "01:00",
    },
  ];

  const friSegs = L.buildTimelineSegments(schedules, 4, profiles, daylight);
  assert.equal(friSegs.length, 1);
  assert.equal(friSegs[0].startMin, 22 * 60);
  assert.equal(friSegs[0].endMin, 24 * 60);

  const satSegs = L.buildTimelineSegments(schedules, 5, profiles, daylight);
  assert.equal(satSegs.length, 2);
  assert.equal(satSegs[0].startMin, 0);
  assert.equal(satSegs[0].endMin, 2 * 60);

  assert.equal(
    L.activeScheduleAt(schedules, false, 5, 90, daylight)?.id,
    "sat-override",
  );
  assert.equal(
    L.activeScheduleAt(schedules, false, 5, 30, daylight)?.id,
    "fri-late",
  );
  assert.equal(L.activeScheduleAt(schedules, true, 5, 90, daylight), null);
});

function hhmm(ms) {
  const d = new Date(ms);
  return `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}`;
}

test("formatSignalBanner normalizes held signal colour and name", () => {
  assert.equal(L.formatSignalBanner(null), null);
  assert.equal(L.formatSignalBanner(undefined), null);
  assert.deepEqual(
    L.formatSignalBanner({
      color: "#4cd6a0",
      id: "download_done",
      name: "  Download finished  ",
      since_ms: 1765000000000,
    }),
    { color: "#4CD6A0", name: "Download finished", since: hhmm(1765000000000) },
  );
  assert.deepEqual(
    L.formatSignalBanner({
      color: "bad",
      id: "pc_hot",
      name: "   ",
      since_ms: 1765000000000,
    }),
    { color: L.DEFAULT_LIGHT_COLOR, name: "Light alert", since: hhmm(1765000000000) },
  );
});
