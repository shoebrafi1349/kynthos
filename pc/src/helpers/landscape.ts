/**
 * The Kynthos landscape: the mountain between day and night, drawn with the colours in use. Fixed text only, no input
 * from anywhere, so it is safe to put into the page as HTML. Same drawing as the approved mock-up (round 133).
 */
export type TimeOfDay = "day" | "dusk" | "night";
type Stop = [at: number, colour: string];

let drawn = 0;
const mix = (a: string, b: string, percent: number) => `color-mix(in srgb, var(${a}) ${percent}%, var(${b}))`;

function sky(time: TimeOfDay): Stop[] {
  if (time === "night") return [[0, "var(--d-side)"], [0.55, mix("--night-4", "--d-side", 70)], [1, mix("--night-3", "--night-4", 28)]];
  if (time === "day") return [[0, mix("--night-2", "--day-1", 55)], [0.6, "var(--day-1)"], [1, "var(--day-2)"]];
  return [[0, "var(--night-4)"], [0.5, mix("--day-3", "--night-4", 38)], [0.8, "var(--day-3)"], [1, "var(--day-2)"]];
}

function farHills(time: TimeOfDay): string {
  if (time === "night") return mix("--night-3", "--night-4", 30);
  return time === "day" ? mix("--night-2", "--day-2", 40) : mix("--day-3", "--night-4", 58);
}

function nearHills(time: TimeOfDay): string {
  if (time === "night") return mix("--night-3", "--night-4", 14);
  return time === "day" ? mix("--night-3", "--day-2", 55) : mix("--day-3", "--night-4", 26);
}

function gradient(id: string, stops: Stop[], line = 'x2="0" y2="1"'): string {
  return `<linearGradient id="${id}" ${line}>${stops.map(([at, c]) => `<stop offset="${at}" style="stop-color:${c}"/>`).join("")}</linearGradient>`;
}

const along = (y1: number, y2: number) => `gradientUnits="userSpaceOnUse" x1="0" y1="${y1}" x2="0" y2="${y2}"`;

/** The sun, or the moon at night. */
function orb(time: TimeOfDay, x: number, y: number, r: number): string {
  if (time !== "night") return `<circle cx="${x}" cy="${y}" r="${r}" fill="${time === "day" ? "#fff" : "var(--day-1)"}"/>`;
  const tip = `${(x + r * 0.12).toFixed(2)} ${(y - r * 0.99).toFixed(2)}`;
  const foot = `${(x + r * 0.95).toFixed(2)} ${(y + r * 0.31).toFixed(2)}`;
  return `<path d="M${tip}A${r} ${r} 0 1 0 ${foot}A${r * 0.8} ${r * 0.8} 0 0 1 ${tip}Z" fill="var(--night-1)"/>`;
}

function stars(time: TimeOfDay, at: [number, number, number][]): string {
  if (time !== "night") return "";
  return at.map(([x, y, r]) => `<circle cx="${x}" cy="${y}" r="${r}" fill="var(--night-1)" opacity=".8"/>`).join("");
}

/** The strip at the top of a page: the mountain stands at the right, the hills run left as far as the window is wide. */
export function landscapeStrip(time: TimeOfDay): string {
  const u = `kn${++drawn}`;
  const far = "M-3000 40H60L110 30 150 38 190 26 230 36 400 30V80H-3000Z";
  const line = "M-3000 45H200C228 44 244 34 258 23L268 15 273 18 283 6 293 18 298 15 309 26C324 40 338 46 372 47H460";
  const ground = `${line}V101H-3000Z`;
  const fall: Stop[] = [[0, mix("--night-3", "--night-4", 40)], [0.42, "var(--night-4)"], [0.95, "var(--d-page)"]];
  return `<svg viewBox="0 0 400 100" preserveAspectRatio="xMaxYMax meet" style="overflow:visible"><defs>${gradient(`${u}s`, sky(time), along(0, 62))}${gradient(`${u}m`, fall, along(4, 100))}<clipPath id="${u}c"><path d="${ground}"/></clipPath></defs>
<rect x="-3000" y="-60" width="3500" height="122" fill="url(#${u}s)"/>${stars(time, [[40, 14, 0.7], [96, 8, 0.5], [150, 17, 0.7], [-80, 12, 0.6], [-190, 20, 0.7]])}${orb(time, 348, 18, 8)}
<path d="${far}" fill="${nearHills(time)}"/><path d="${line}" transform="translate(0 -1.9)" fill="none" stroke="var(--day-2)" stroke-width="1.5"/><path d="${ground}" fill="url(#${u}m)"/>
<g clip-path="url(#${u}c)"><path d="M283 4L293 18 298 15 309 26C324 40 338 46 372 47V101H292L280 60 288 40Z" fill="var(--d-side)" opacity=".35"/><path d="M250 32L268 13 273 18 283 4 284 24 279 31 275 26 270 34 265 29 258 37Z" fill="#fff"/><path d="M283 4L293 18 298 15 310 28 303 26 299 32 293 24 288 31 284 24Z" fill="var(--night-2)"/></g>
<path d="${line}" fill="none" stroke="var(--night-3)" stroke-width="1.5"/></svg>`;
}

/** The whole landscape, for the big moments: the setup steps, waiting, done. */
export function landscapeBig(time: TimeOfDay): string {
  const u = `kn${++drawn}`;
  const far = "M-10 700L170 590 300 640 470 520 600 610 760 480 900 590 1060 500 1230 600 1400 510 1560 610 1720 530 1930 640V1090H-10Z";
  const near = "M-10 760L140 700 320 750 520 640 640 700 1500 700 1660 640 1790 700 1930 660V1090H-10Z";
  const mountain = "M330 860C520 800 640 690 760 560L846 452 884 478 960 356 1040 470 1078 446 1170 560C1290 690 1420 800 1600 860V1090H330Z";
  const line = "M-10 868H250C500 850 640 690 760 560L846 452 884 478 960 356 1040 470 1078 446 1170 560C1290 690 1430 850 1680 868H1930";
  const side: Stop[] = [[0, mix("--night-3", "--night-4", 42)], [0.55, "var(--night-4)"], [1, "var(--d-side)"]];
  return `<svg viewBox="0 0 1920 1080" preserveAspectRatio="xMidYMid slice"><defs>${gradient(`${u}s`, sky(time))}${gradient(`${u}m`, side)}${gradient(`${u}v`, [[0, mix("--night-4", "--d-side", 65)], [1, "var(--d-side)"]])}<clipPath id="${u}c"><path d="${mountain}"/></clipPath></defs>
<rect width="1920" height="1080" fill="url(#${u}s)"/>${stars(time, [[210, 330, 3], [420, 240, 2], [610, 360, 2.5], [1290, 300, 2], [1450, 420, 3], [1730, 470, 2]])}${orb(time, 1370, 430, 62)}
<path d="${far}" fill="${farHills(time)}"/><path d="${near}" fill="${nearHills(time)}"/><path d="${line}" transform="translate(0 -13)" fill="none" stroke="var(--day-2)" stroke-width="7"/><path d="${mountain}" fill="url(#${u}m)"/>
<g clip-path="url(#${u}c)"><path d="M960 340L1040 470 1078 446 1170 560C1290 690 1420 800 1600 860V1090H1010L940 760 1000 620Z" fill="var(--d-side)" opacity=".42"/><path d="M700 640L846 440 884 478 960 340 966 520 930 600 896 560 860 640 820 590 770 668Z" fill="#fff"/><path d="M960 340L1040 470 1078 446 1180 575 1128 560 1096 612 1050 540 1010 606 966 520Z" fill="var(--night-2)"/></g>
<path d="${line}" fill="none" stroke="var(--night-3)" stroke-width="7"/><path d="M-10 872C300 850 520 800 800 812C1100 826 1300 880 1930 842V1090H-10Z" fill="url(#${u}v)"/></svg>`;
}
