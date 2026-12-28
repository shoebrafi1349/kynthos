// Kynthos + Kynthos smoke test. Run after every build:
//   node tools/smoke/smoke.mjs            API + Kynthos UI checks (about a minute)
//   node tools/smoke/smoke.mjs --download also queue, auto-resolve and cancel a small download
//
// Needs: Kynthos running on this PC, and the Android emulator (emulator-5554)
// with Kynthos installed and paired. The emulator's own pairing token is used,
// so nothing secret is stored here. Exit code 0 = all checks passed.

import { execFileSync } from "node:child_process";
import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";

const ADB = join(process.env.LOCALAPPDATA, "Android", "Sdk", "platform-tools", "adb.exe");
const DEVICE = process.env.SMOKE_DEVICE || "emulator-5554";
const PKG = "app.kynthos.android";
const API = "http://127.0.0.1:47110/api/v1";
const withDownload = process.argv.includes("--download");

let failures = 0;
const results = [];
function record(name, ok, detail = "") {
  results.push({ name, ok, detail });
  if (!ok) failures++;
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}${detail ? "  (" + detail + ")" : ""}`);
}
async function check(name, fn) {
  try {
    const detail = await fn();
    record(name, true, typeof detail === "string" ? detail : "");
  } catch (e) {
    record(name, false, e.message);
  }
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
function adb(...args) {
  return execFileSync(ADB, ["-s", DEVICE, ...args], { encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] });
}

// ---- Pairing token from the emulator's Kynthos ----
let token = "";
await check("Kynthos is paired on the emulator", () => {
  const xml = adb("shell", "run-as", PKG, "cat", "shared_prefs/kynthos_remote.xml");
  const m = xml.match(/name="token">([0-9a-f]{64})</);
  if (!m) throw new Error("no token in fit_remote.xml");
  token = m[1];
  return "token found";
});

async function api(path, init = {}) {
  const res = await fetch(API + path, { ...init, headers: { Authorization: `Bearer ${token}`, ...(init.headers || {}) } });
  if (!res.ok) throw new Error(`${path} answered ${res.status}: ${(await res.text()).slice(0, 120)}`);
  return res;
}
const json = async (path, init) => (await api(path, init)).json();

// ---- PC API ----
let home, discover;
await check("API /status", async () => {
  const s = await json("/status");
  if (!s.apollo_reachable) throw new Error("Apollo not reachable");
  return `${s.host_name}, Kynthos ${s.app_version}`;
});
await check("API /home has all three rows", async () => {
  home = await json("/home");
  const sizes = [home.popular.length, home.newly_added.length, home.recently_updated.length];
  if (sizes.some((n) => n === 0)) throw new Error(`row sizes ${sizes}`);
  return `popular ${sizes[0]}, new ${sizes[1]}, updated ${sizes[2]}`;
});
await check("API /discover has cards with banners", async () => {
  discover = await json("/discover");
  if (discover.length === 0 || !discover[0].banner) throw new Error("empty");
  return `${discover.length} cards`;
});
await check("API /library", async () => `${(await json("/library")).length} games`);
await check("API /game returns details", async () => {
  const g = await json("/game?href=" + encodeURIComponent(discover[0].href));
  if (!g.title || !g.description) throw new Error("missing title or description");
  return g.title.slice(0, 40);
});
await check("API /img returns a shrunk JPEG", async () => {
  const res = await api(`/img?w=300&url=${encodeURIComponent(home.popular[0].img)}`);
  const bytes = Buffer.from(await res.arrayBuffer());
  if (bytes[0] !== 0xff || bytes[1] !== 0xd8) throw new Error("not a JPEG");
  if (bytes.length > 400_000) throw new Error(`too big: ${bytes.length} bytes`);
  return `${Math.round(bytes.length / 1024)} KB`;
});
await check("API refuses requests without a token", async () => {
  const res = await fetch(API + "/library");
  if (res.status !== 401) throw new Error(`answered ${res.status}`);
});

// ---- Phase 2a routes (read-only, plus pause/resume which is harmless) ----
const library = await json("/library").catch(() => []);
for (const path of ["/session", "/history?limit=5", "/pc/health", "/pc/display", "/pc/volume", "/inbox"]) {
  await check(`API ${path}`, async () => `${JSON.stringify(await json(path)).slice(0, 60)}`);
}
await check("API /kynthos/latest", async () => {
  const d = await json("/kynthos/latest?abi=arm64-v8a");
  if (!d.version_code) throw new Error("no version_code");
  return d.version_name || String(d.version_code);
});
await check("API pause all then resume all", async () => {
  await api("/downloads/pause-all", { method: "POST" });
  await api("/downloads/resume-all", { method: "POST" });
});
const linked = library.find((g) => g.game_key || g.key);
if (linked) {
  const key = encodeURIComponent(linked.game_key || linked.key);
  await check("API /library/options", async () => {
    const o = await json(`/library/options?key=${key}`);
    return `boost ${o.resolution_boost}, shape ${o.default_shape}`;
  });
  await check("API /library/uninstall-plan (plan only)", async () => {
    const p = await json(`/library/uninstall-plan?key=${key}`);
    return p.refused ? `refused: ${p.refused.slice(0, 40)}` : `${p.folder}`;
  });
  await check("API /art/candidates", async () => `${(await json(`/art/candidates?key=${key}&shape=portrait`)).length} options`);
}

// ---- Kynthos UI ----
function screenText() {
  adb("shell", "uiautomator", "dump", "/sdcard/ui.xml");
  return adb("exec-out", "cat", "/sdcard/ui.xml");
}
function tapText(xml, text) {
  const node = xml.split(">").find((n) => n.includes(`text="${text}"`));
  const m = node && node.match(/bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/);
  if (!m) throw new Error(`"${text}" not on screen`);
  adb("shell", "input", "tap", String((+m[1] + +m[3]) >> 1), String((+m[2] + +m[4]) >> 1));
}
async function waitFor(text, ms = 20000) {
  const end = Date.now() + ms;
  while (Date.now() < end) {
    const xml = screenText();
    if (xml.includes(`text="${text}"`)) return xml;
    await sleep(1500);
  }
  throw new Error(`"${text}" never appeared`);
}

await check("Kynthos opens straight on Home", async () => {
  adb("shell", "am", "force-stop", PKG);
  adb("shell", "monkey", "-p", PKG, "-c", "android.intent.category.LAUNCHER", "1");
  await waitFor("Popular this week");
  const xml = screenText();
  if (!xml.includes('text="Apollo online"')) throw new Error("no Apollo chip");
  return "Home with the PC card";
});
await check("Kynthos Discover shows cards", async () => {
  tapText(screenText(), "Discover");
  await waitFor("Search repack repacks");
  await sleep(4000);
  const xml = screenText();
  // Kynthos shows titles without the version ("Nocturne v1.2" is "Nocturne").
  const first = discover[0].title.split(/[–:-]|\s+v\d/)[0].trim().slice(0, 12);
  if (!xml.includes(first)) throw new Error(`no card for "${first}"`);
  return first;
});
await check("Kynthos did not crash", () => {
  const log = adb("logcat", "-d", "-t", "2000");
  if (/FATAL EXCEPTION[\s\S]{0,400}app\.kynthos\.android/.test(log)) throw new Error("crash in logcat");
});

// ---- Optional: a real download, resolved automatically, then cancelled ----
if (withDownload) {
  const config = JSON.parse(readFileSync(join(process.env.APPDATA, "app.kynthos.pc", "config.json"), "utf8"));
  const downloadDir = config.general?.download_dir || config.download_dir;
  const small = discover
    .map((c) => ({ c, gb: parseFloat((c.repack_size || "").replace(",", ".")) }))
    .filter((x) => x.gb > 0 && x.gb < 3 && /GB/i.test(x.c.repack_size || ""))
    .sort((a, b) => a.gb - b.gb)[0];
  let jobId = "";
  await check("Download: queue a small FuckingFast game", async () => {
    if (!small) throw new Error("no game under 3 GB in Discover");
    const r = await json("/downloads", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ href: small.c.href, source: "fuckingfast" }),
    });
    jobId = r.job_id;
    return `${small.c.title.slice(0, 30)} (${small.c.repack_size})`;
  });
  await check("Download: links resolved without a click, data flowing", async () => {
    const end = Date.now() + 90000;
    while (Date.now() < end) {
      const job = (await json("/downloads")).find((j) => j.id === jobId);
      if (job && job.state === "active" && job.progress > 0) return `${job.progress.toFixed(1)}%`;
      await sleep(3000);
    }
    throw new Error("never became active");
  });
  await check("Download: cancel deletes the folder", async () => {
    await json(`/downloads/${jobId}/cancel`, { method: "POST" });
    await sleep(8000);
    const folder = join(downloadDir, jobId);
    if (existsSync(folder)) throw new Error(`${folder} still exists`);
    if ((await json("/downloads")).some((j) => j.id === jobId)) throw new Error("job still listed");
  });
}

console.log(`\n${results.length - failures}/${results.length} checks passed`);
process.exit(failures ? 1 : 0);
