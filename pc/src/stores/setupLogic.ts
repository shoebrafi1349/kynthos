// Pure logic of the setup assistant, health page and away screens: no Solid, no Tauri, no
// runtime imports, so it is unit tested with `node --test` (see setupLogic.test.mjs).
import type { AwayStatus, HealthItem } from "../api/health/types";
import type { AddGameRequest } from "../api/apollo/api";
import type { ApiError, CheckItem, FoundGame, PairingView, PairRequestEvent, SetupProgressEvent, SetupStatus, SetupStep } from "../api/setup/types";

// ---------------------------------------------------------------- errors

const NOT_IMPLEMENTED = "notImplemented";

/** Tauri rejects with the command's error value: an object, a plain string, or an Error. */
export function normalizeError(e: unknown): ApiError {
  if (e && typeof e === "object") {
    const o = e as { code?: unknown; message?: unknown; details?: unknown };
    return {
      code: typeof o.code === "string" ? o.code : "unknown",
      details: typeof o.details === "string" ? o.details : null,
      message: typeof o.message === "string" ? o.message : String(e),
    };
  }
  const text = String(e);
  return { code: /not (yet )?implemented/i.test(text) ? NOT_IMPLEMENTED : "unknown", details: null, message: text };
}

export function isNotImplemented(e: ApiError | null | undefined): boolean {
  if (!e) return false;
  return e.code === NOT_IMPLEMENTED || /not (yet )?implemented/i.test(e.message);
}

/**
 * A Deny the PC answered with "no longer waiting" or "nobody is waiting for that": the request
 * expired or was already answered, so the device is not waiting any more and the Deny counts as done.
 */
export function isRequestGone(e: ApiError | null | undefined): boolean {
  if (!e) return false;
  return /no longer waiting|no device is waiting for that|notpending|notfound/i.test(`${e.code} ${e.message}`);
}

/** The command is not registered at all (an older backend). */
export function isUnknownCommand(e: ApiError | null | undefined): boolean {
  return !!e && /command .* not found|unknown command/i.test(e.message);
}

// ---------------------------------------------------------------- screens

export type Screen =
  | "welcome"
  | "check"
  | "stopped"
  | "install"
  | "failure"
  | "connect"
  | "ready"
  | "done";

const CHECK_STATES = ["checking", "checkResult", "readyToInstall", "needsAttention"];
const INSTALL_STATES = [
  "downloading",
  "verifying",
  "installing",
  "restartNeeded",
  "waitingForHost",
  "creatingLogin",
  "configuring",
  "verifyingHost",
];

/** Which wizard screen the engine's state belongs to. */
export function screenForState(state: string): Screen {
  if (CHECK_STATES.includes(state)) return "check";
  if (INSTALL_STATES.includes(state)) return "install";
  if (state === "failed") return "failure";
  if (state === "connectDevices") return "connect";
  if (state === "ready") return "ready";
  if (state === "done") return "done";
  return "welcome";
}

/** Highlighted step of the five-step bar (0 to 4). */
export function stepperIndex(screen: Screen): number {
  const order: Record<Screen, number> = {
    check: 1,
    connect: 3,
    done: 4,
    failure: 2,
    install: 2,
    ready: 4,
    stopped: 1,
    welcome: 0,
  };
  return order[screen];
}

export type Gate = "loading" | "wizard" | "app";

/**
 * Whether to show the setup assistant. Fails open: if the status cannot be read, or the check for an
 * install that is already set up could not finish (`uncertain`), the normal app shows. An existing
 * install never sees the assistant.
 */
export function gateFor(status: SetupStatus | null, loaded: boolean, awayOpen: boolean, uncertain = false): Gate {
  if (!loaded) return "loading";
  if (awayOpen) return "wizard";
  if (!status || uncertain) return "app";
  if (status.existingInstall) return "app";
  return status.state === "done" ? "app" : "wizard";
}

const FRESH_STATES = ["notStarted", "welcome"];

/**
 * True when the engine has not started yet (or says it is an existing install that is not marked
 * done): the moment to ask it to keep an install that is already set up. A started wizard is left alone.
 */
export function needsExistingCheck(status: SetupStatus | null): boolean {
  if (!status) return false;
  if (status.existingInstall) return status.state !== "done";
  return FRESH_STATES.includes(status.state);
}

/** "No finished install here" is a real answer (a family PC); any other error may be a hiccup worth retrying. */
export function isNoExistingInstall(e: ApiError | null | undefined): boolean {
  return !!e && e.code === "noExistingInstall";
}

/** Where the screen goes after Cancel: the engine's own screen, except that a calm start state shows Welcome. */
export function viewAfterCancel(state: string): Screen | null {
  const own = screenForState(state);
  return own === "install" || own === "failure" ? null : "welcome";
}

// ---------------------------------------------------------------- progress

/** Applies a `setup::progress` event to the step list without changing the original. */
export function applyProgress(steps: SetupStep[], ev: SetupProgressEvent): SetupStep[] {
  return steps.map((s) =>
    s.id === ev.stepId ? { ...s, percent: ev.percent ?? s.percent, status: ev.status || s.status } : s,
  );
}

export function etaMinutes(seconds: number | null | undefined): number | null {
  if (seconds == null || !Number.isFinite(seconds) || seconds < 0) return null;
  return Math.max(1, Math.ceil(seconds / 60));
}

// ---------------------------------------------------------------- check rows

export type Mark = { symbol: string; tone: "ok" | "todo" | "wait" | "bad" };

/** The round mark of a check row: ok, warn, bad, todo (will install), later. */
export function markFor(status: string): Mark {
  switch (status) {
    case "ok":
      return { symbol: "\u2713", tone: "ok" };
    case "warn":
      return { symbol: "!", tone: "todo" };
    case "bad":
      return { symbol: "\u2715", tone: "bad" };
    case "todo":
      return { symbol: "\u2193", tone: "todo" };
    default:
      return { symbol: "\u25CB", tone: "wait" };
  }
}

const RESULT_WORDS: Record<string, string> = {
  bad: "Needs attention",
  later: "Later",
  ok: "Ready",
  todo: "Will install",
  warn: "Works, limited",
};

export function resultWord(status: string, given: string | null | undefined): string {
  return given && given.trim() ? given : (RESULT_WORDS[status] ?? "");
}

export function checkHasOtherHost(items: readonly CheckItem[] | null | undefined): boolean {
  return !!items && items.some((i) => i.id === "otherHost");
}

export function checkDiskBad(items: readonly CheckItem[] | null | undefined): boolean {
  return !!items && items.some((i) => i.id === "disk" && i.status === "bad");
}

export function checkNeedsAttention(items: readonly CheckItem[] | null | undefined): boolean {
  return !!items && items.some((i) => i.status === "bad" || i.status === "warn" || i.id === "otherHost");
}

export function checkEngineWillInstall(items: readonly CheckItem[] | null | undefined): boolean {
  return !!items && items.some((i) => i.id === "engine" && i.status === "todo");
}

export function checkMarkFor(item: Pick<CheckItem, "id" | "status">): Mark {
  if (item.id === "otherHost") return markFor("warn");
  return markFor(item.status);
}

export function checkResultWord(item: Pick<CheckItem, "id" | "status" | "result">): string {
  if (item.id === "otherHost") return "";
  return resultWord(item.status, item.result);
}

/** Hides the disabled Continue/Set-it-up button only when low disk space alone blocks setup, so Choose another drive is the primary action. */
export function checkHideStartButton(items: readonly CheckItem[] | null | undefined, canContinue: boolean): boolean {
  return checkDiskBad(items) && !canContinue && !checkHasOtherHost(items);
}

/** Row mark of an install step. */
export function stepMark(status: string): Mark {
  if (status === "done") return { symbol: "\u2713", tone: "ok" };
  if (status === "failed") return { symbol: "\u2715", tone: "bad" };
  if (status === "skipped") return { symbol: "\u25CB", tone: "wait" };
  return { symbol: "\u25CB", tone: "wait" };
}

// ---------------------------------------------------------------- health

export type Tone = "ok" | "warn" | "bad";

export function healthTone(overall: string | null | undefined): Tone {
  if (overall === "broken") return "bad";
  if (overall === "attention") return "warn";
  return "ok";
}

export function itemMark(item: HealthItem): Mark {
  if (item.status === "ok") return { symbol: "\u2713", tone: "ok" };
  if (item.status === "bad") return { symbol: "\u2715", tone: "bad" };
  return { symbol: "!", tone: "todo" };
}

/** Same rule as the Rust `needs_fix`: something is not ok and the engine knows a repair for it. */
export function canFixIt(items: HealthItem[] | null | undefined): boolean {
  return !!items && items.some((i) => i.fixable && i.status !== "ok");
}

/** The most serious problem in a report (bad before warn), or null when everything is ok. */
export function firstProblem(items: HealthItem[] | null | undefined): HealthItem | null {
  const open = (items ?? []).filter((i) => i.status !== "ok");
  return open.find((i) => i.status === "bad") ?? open[0] ?? null;
}

export type FixOutcome = "running" | "nothing" | "fixed" | "failed";

/**
 * How a repair run ended. "nothing" when every step was skipped (no step ran), so the screen does
 * not claim something was fixed. `completed` is true only once the repair call answered: with no
 * steps and no answer the call itself failed, so the result is "failed", never "nothing".
 */
export function fixOutcome(steps: { status: string }[], running: boolean, completed: boolean): FixOutcome {
  if (running) return "running";
  if (steps.length === 0) return completed ? "nothing" : "failed";
  if (!fixFinished(steps)) return "running";
  if (steps.some((s) => s.status === "failed")) return "failed";
  return steps.some((s) => s.status === "done") ? "fixed" : "nothing";
}

/** True when a run came back with no steps at all: there is nothing to wait for. */
export function fixRunIsEmpty(steps: { status: string }[]): boolean {
  return steps.length === 0;
}

/** True once no step of a repair run is still waiting or working. */
export function fixFinished(steps: { status: string }[]): boolean {
  return steps.length > 0 && steps.every((s) => s.status !== "active" && s.status !== "todo");
}

/** True when the first-aid steps ended with a step that did not work. */
export function fixFailed(steps: { status: string }[]): boolean {
  return fixFinished(steps) && steps.some((s) => s.status === "failed");
}

export function applyFixProgress<T extends { id: string; status: string }>(
  steps: T[],
  stepId: string,
  status: string,
): T[] {
  return steps.map((s) => (s.id === stepId ? { ...s, status } : s));
}

// ---------------------------------------------------------------- pairing

/** "482917" into six boxes; shorter or empty input keeps six empty boxes. */
export function splitCode(code: string | null | undefined): string[] {
  const chars = (code ?? "").replace(/\D/g, "").split("").slice(0, 6);
  return [...chars, ...Array(Math.max(0, 6 - chars.length)).fill("")];
}

export function secondsLeft(expiresAtMs: number, nowMs: number): number {
  return Math.max(0, Math.round((expiresAtMs - nowMs) / 1000));
}

/** Reads a pairing window whether the backend names fields in camelCase or snake_case. */
export function normalizePairing(raw: unknown, nowMs: number): PairingView | null {
  if (!raw || typeof raw !== "object") return null;
  const o = raw as Record<string, unknown>;
  const code = typeof o.code === "string" ? o.code : "";
  if (!code) return null;
  const at = o.expiresAt ?? o.expires_at;
  const parsed = typeof at === "string" ? Date.parse(at) : NaN;
  const inSeconds = typeof o.expiresInSeconds === "number" ? o.expiresInSeconds : null;
  const expiresAtMs = !Number.isNaN(parsed) ? parsed : nowMs + (inSeconds ?? 600) * 1000;
  const svg = o.qrSvg ?? o.qr_svg;
  const guest = o.guestUntil;
  return {
    code,
    expiresAtMs,
    guestUntil: typeof guest === "string" ? guest : null,
    hostName: typeof o.name === "string" ? o.name : null,
    link: typeof o.link === "string" ? o.link : "",
    qrSvg: typeof svg === "string" ? svg : "",
  };
}

/** Accepts only digits, at most six. */
export function cleanCode(text: string): string {
  return text.replace(/\D/g, "").slice(0, 6);
}

const MATCH_KEYS = ["matchNumber", "match_number", "number", "shortCode", "short_code", "verifyNumber", "confirmNumber"];
/** Every pairing shows 6 digits, also with the PC's code: the PC refuses apps that only know 4. */
const NUMBER_LENGTH = 6;
const REQUEST_FALLBACK_MS = 120_000;

/** The number a pairing request carries, whatever the backend calls it; null when it is not 6 digits. */
export function readMatchNumber(ev: unknown): string | null {
  if (!ev || typeof ev !== "object") return null;
  const o = ev as Record<string, unknown>;
  for (const key of MATCH_KEYS) {
    const v = o[key];
    const text = typeof v === "number" ? String(v) : typeof v === "string" ? v : "";
    const digits = text.replace(/\D/g, "");
    if (digits.length === NUMBER_LENGTH) return digits;
  }
  return null;
}

/** "293680" into two groups of three ("293", "680"); "4731" into two pairs ("47", "31"). */
export function matchPairs(num: string | null): [string, string] {
  const d = (num ?? "").replace(/\D/g, "");
  const cut = Math.ceil(d.length / 2);
  return [d.slice(0, cut), d.slice(cut)];
}

/** The number as the screens show it: "293 680" (6 digits) or "47 31" (4 digits). */
export function formatMatchNumber(num: string | null): string {
  const [a, b] = matchPairs(num);
  return b ? `${a} ${b}` : a;
}

/** The six digits a person typed from a device's screen: digits only (spaces and dashes dropped). */
export function typedNumberDigits(text: string): string {
  return text.replace(/\D/g, "").slice(0, NUMBER_LENGTH);
}

/** `remote::pairAbandoned`: a device at `address` started pairing and did not finish. */
export type AbandonedNotice = { address: string; at: string };

const MAX_ADDRESS_CHARS = 64;

/** Reads the event payload; null when it has no usable address. Control characters are dropped. */
export function readAbandoned(raw: unknown): AbandonedNotice | null {
  if (!raw || typeof raw !== "object") return null;
  const o = raw as Record<string, unknown>;
  const address = typeof o.address === "string" ? tidyName(o.address).slice(0, MAX_ADDRESS_CHARS) : "";
  if (!address) return null;
  return { address, at: typeof o.at === "string" ? o.at : "" };
}

export function requestExpiryMs(ev: PairRequestEvent, nowMs: number): number {
  const t = Date.parse(ev.expiresAt);
  return Number.isNaN(t) ? nowMs + REQUEST_FALLBACK_MS : t;
}

/** Requests still waiting for an answer, oldest first. The same id arriving twice shows once, the newest copy. */
export function openRequests(list: PairRequestEvent[], nowMs: number): PairRequestEvent[] {
  const seen = new Map<string, PairRequestEvent>();
  for (const q of list) seen.set(q.requestId, q);
  return [...seen.values()].filter((q) => Number.isNaN(Date.parse(q.expiresAt)) || Date.parse(q.expiresAt) > nowMs);
}

/** More than one open request with the same device name: the person must compare the numbers with care. */
export function hasLookalikes(list: PairRequestEvent[]): boolean {
  const names = list.map((q) => q.deviceName.trim().toLowerCase());
  return new Set(names).size < names.length;
}

export function kindWord(kind: string | null | undefined): string {
  return kind === "tv" ? "TV" : "Phone";
}

/** `lastSeen` is RFC 3339 from the paired-devices list; `fresh` marks a device paired in this dialog session. */
export type Peer = { id: string; name: string; role: string; lastSeen?: string | null; fresh?: boolean };

export type DeviceSeen = { kind: "justNow" } | { kind: "seen"; when: string } | { kind: "never" };

/** What a connected-device row says: "just now" only for a device paired during this session. */
export function deviceSeen(peer: Peer, now: Date): DeviceSeen {
  if (peer.fresh) return { kind: "justNow" };
  const when = seenWhen(peer.lastSeen, now);
  return when ? { kind: "seen", when } : { kind: "never" };
}

// ---------------------------------------------------------------- what a paired device may do

/** A device that says it is a TV is let in as one (browse and play); everything else is a phone. */
export function roleForKind(kind: string | null | undefined): "phone" | "tv" {
  return kind === "tv" ? "tv" : "phone";
}

/** Same number as `IDLE_DAYS_UNTIL_EXPIRED` on the PC side: after this a device has to ask again. */
const IDLE_DAYS_UNTIL_EXPIRED = 90;
const DAY_IN_MS = 24 * 60 * 60 * 1000;
const ONLINE_WINDOW_MS = 3 * 60 * 1000;

type SeenDevice = { last_seen?: string | null; paired_at: string; last_ip?: string | null };

export function isDeviceExpired(device: SeenDevice, nowMs: number): boolean {
  const times = [device.last_seen, device.paired_at].map((t) => Date.parse(t ?? "")).filter((t) => !Number.isNaN(t));
  return times.length > 0 && nowMs - Math.max(...times) > IDLE_DAYS_UNTIL_EXPIRED * DAY_IN_MS;
}

type MaybeGuest = { guest?: boolean; expires_at?: string | null; created_via?: string | null };

/** Any trace of a guest pass makes a guest, like on the PC side, so a damaged one never looks like a device that stays. */
export function isGuest(device: MaybeGuest): boolean {
  return device.guest === true || Boolean(device.expires_at) || device.created_via === "guest";
}

/** Milliseconds left on a guest pass; 0 when it is over or its end cannot be read. */
export function guestLeftMs(until: string | null | undefined, nowMs: number): number {
  const end = Date.parse(until ?? "");
  return Number.isNaN(end) ? 0 : Math.max(0, end - nowMs);
}

/** "2h 20m left", "1h left", "12 min left"; the last minute counts as one. */
export function guestLeftWords(leftMs: number): string {
  const mins = Math.max(1, Math.ceil(leftMs / 60_000));
  if (mins < 60) return `${mins} min left`;
  const m = mins % 60;
  return m === 0 ? `${mins / 60}h left` : `${Math.floor(mins / 60)}h ${m}m left`;
}

/** "00:00": the time on this PC's clock. */
export function clock24(iso: string | null | undefined): string {
  const d = new Date(Date.parse(iso ?? ""));
  if (Number.isNaN(d.getTime())) return "";
  return `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}`;
}

/** A pass made after 23:00 lasts one hour instead of ending at midnight; the dialog says so. */
export function isShortPass(until: string | null | undefined, nowMs: number): boolean {
  const left = guestLeftMs(until, nowMs);
  return left > 0 && left <= 61 * 60_000 && clock24(until) !== "00:00";
}

export function isDeviceOnline(device: SeenDevice, nowMs: number): boolean {
  const seen = Date.parse(device.last_seen ?? "");
  return !Number.isNaN(seen) && nowMs - seen < ONLINE_WINDOW_MS;
}

/** Tailscale hands out 100.64.0.0/10: a device calling from there uses the away connection. */
export function isAwayAddress(ip: string | null | undefined): boolean {
  const m = /^(?:::ffff:)?100\.(\d{1,3})\./.exec(ip ?? "");
  return m !== null && Number(m[1]) >= 64 && Number(m[1]) <= 127;
}

// ---------------------------------------------------------------- device names (Allow this device)

const MAX_NAME_CHARS = 40;
const SENT_NAME_CHARS = 60;
/** A model code on its own, like SCG06 or SM-S921B. */
const MODEL_CODE = /^(?:[A-Z]{2,4}[0-9]{2,3}[A-Z]?|[A-Z]{2,4}-[A-Z]?[0-9]{2,4}[A-Z]?)$/;
/** Hidden format characters (same set as the PC's is_hidden_format_char): direction marks and
 * overrides, isolates, zero-width characters, the Arabic letter mark, the soft hyphen, the BOM. */
const HIDDEN_FORMAT =
  "\\u00ad\\u061c\\u200b-\\u200f\\u202a-\\u202e\\u2060\\u2066-\\u2069\\ufeff";
const CONTROL_CHARS = new RegExp(`[\\u0000-\\u001f\\u007f-\\u009f${HIDDEN_FORMAT}]`);
const HIDDEN_FORMAT_ALL = new RegExp(`[${HIDDEN_FORMAT}]`, "g");

const chars = (text: string): string[] => Array.from(text);

function tidyName(raw: string): string {
  return raw
    .replace(HIDDEN_FORMAT_ALL, "")
    .replace(/[\u0000-\u001f\u007f-\u009f]/g, " ")
    .replace(/\s+/g, " ")
    .trim();
}

function looksLikeModelCode(token: string): boolean {
  return MODEL_CODE.test(token.replace(/^\(|\)$/g, ""));
}

/**
 * The name the Allow dialog starts with. A model code on its own (SCG06) becomes "New phone" or
 * "New TV"; a code after real words ("Galaxy S24 SCG06") is dropped; "Galaxy S24" stays as it is.
 */
export function friendlyDeviceName(sent: string | null | undefined, kind: string | null | undefined): string {
  const fallback = kind === "tv" ? "New TV" : "New phone";
  const clean = tidyName(sent ?? "");
  if (!clean || looksLikeModelCode(clean)) return fallback;
  const words = clean.split(" ");
  const kept = words.length > 1 && looksLikeModelCode(words[words.length - 1]) ? words.slice(0, -1).join(" ") : clean;
  const short = chars(kept).slice(0, MAX_NAME_CHARS).join("").trim();
  return short || fallback;
}

/** The name a person typed when it is allowed: trimmed, 1 to 40 characters, no control characters; else null. */
export function validDeviceName(text: string | null | undefined): string | null {
  const name = (text ?? "").trim();
  if (!name || chars(name).length > MAX_NAME_CHARS || CONTROL_CHARS.test(name)) return null;
  return name;
}

/** The name to save after Allow, or null when the typed name is unusable or the same as the one the device sent. */
export function renameTarget(typed: string, sent: string): string | null {
  const name = validDeviceName(typed);
  return name && name !== sent.trim() ? name : null;
}

/**
 * The id of the device that was just allowed. The paired-device list is read right after Allow: the one
 * device that was not there before is the one (or, with several new ones, the only one with the sent name).
 */
export function findNewDeviceId(beforeIds: string[], after: { id: string; name: string }[], sentName: string): string | null {
  const known = new Set(beforeIds);
  const added = after.filter((d) => !known.has(d.id));
  if (added.length === 1) return added[0].id;
  const sent = chars(sentName.trim()).slice(0, SENT_NAME_CHARS).join("");
  const same = added.filter((d) => d.name === sent);
  return same.length === 1 ? same[0].id : null;
}

// ---------------------------------------------------------------- found games (Ready screen)

/** Games added from the Ready screen have no repack page, so they are keyed by their exe path. */
export function foundGameKey(exe: string): string {
  return `local:${exe.trim().replace(/\//g, "\\").toLowerCase()}`;
}

/** The existing add-game command's request for a found game; `coverUrl` is the art already looked up, if any. */
export function foundGameRequest(game: FoundGame, coverUrl: string | null): AddGameRequest {
  return { cover_url: coverUrl, exe: game.exe, game_key: foundGameKey(game.exe), title: game.title, working_dir: null };
}

// ---------------------------------------------------------------- health banner

export type BannerKind = "none" | "fix" | "note";

/** A problem with a repair gets the Fix button; a problem only the person can change gets a plain note. */
export function bannerKind(items: HealthItem[] | null | undefined): BannerKind {
  if (!firstProblem(items)) return "none";
  return canFixIt(items) ? "fix" : "note";
}

/** A refreshed device list keeps the "paired just now" mark of devices already shown as fresh. */
export function mergePeers(current: Peer[], loaded: Peer[]): Peer[] {
  const fresh = new Set(current.filter((p) => p.fresh).map((p) => p.id));
  return loaded.map((p) => (fresh.has(p.id) ? { ...p, fresh: true } : p));
}

/** Who can reach the remote API, in plain words. `lanOn` is null while the home Wi-Fi status is unknown. */
export function remoteApiReach(lanOn: boolean | null | undefined): string {
  if (lanOn === true) return "Away connection, home Wi-Fi and this PC";
  if (lanOn === false) return "Away connection and this PC only";
  return "Away connection and this PC";
}

/** The home network line of the About card. */
export function homeNetworkLine(lanIp: string | null | undefined, lanOn: boolean | null | undefined): string {
  if (!lanIp) return "unknown";
  if (lanOn === true) return `${lanIp} (open to your phone and TV on home Wi-Fi)`;
  if (lanOn === false) return `${lanIp} (not exposed)`;
  return lanIp;
}

/** The failure toast for a home Wi-Fi switch shows only when the re-read status still disagrees with the request. */
export function lanFailureStillApplies(asked: boolean, actual: boolean | null | undefined): boolean {
  return actual == null || actual !== asked;
}

/** Adds a connected device, or refreshes it when the same id is already listed. */
export function upsertDevice(list: Peer[], dev: Peer): Peer[] {
  const idx = list.findIndex((d) => d.id === dev.id);
  if (idx === -1) return [...list, dev];
  return list.map((d, i) => (i === idx ? dev : d));
}

// ---------------------------------------------------------------- away

export type AwayStep = 1 | 2 | 3;

/** Which of the three away-from-home steps is the current one. */
export function awayCurrentStep(a: AwayStatus | null): AwayStep {
  if (!a) return 1;
  if (a.state === "notInstalled" || a.state === "error") return 1;
  if (a.state === "installed" || a.state === "needsLogin" || a.state === "waiting") return 2;
  return 3;
}

// ---------------------------------------------------------------- dates (IST, local getters)

const DAYS = ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"];
const DAY_MS = 86_400_000;
const WEEK_DAYS = 6;

function dayNumber(d: Date): number {
  return Math.floor(Date.UTC(d.getFullYear(), d.getMonth(), d.getDate()) / DAY_MS);
}

function clock(d: Date): string {
  const h = d.getHours();
  const m = String(d.getMinutes()).padStart(2, "0");
  return `${h % 12 === 0 ? 12 : h % 12}:${m} ${h < 12 ? "AM" : "PM"}`;
}

/** "Today, 9:12 AM", "Yesterday, 9:41 PM", "Tuesday", or "7/10/2026". Never uses toISOString. */
export function whenLabel(iso: string | null | undefined, now: Date): string {
  if (!iso) return "";
  const t = Date.parse(iso);
  if (Number.isNaN(t)) return "";
  const d = new Date(t);
  const diff = dayNumber(now) - dayNumber(d);
  if (diff === 0) return `Today, ${clock(d)}`;
  if (diff === 1) return `Yesterday, ${clock(d)}`;
  if (diff > 1 && diff <= WEEK_DAYS) return DAYS[d.getDay()];
  return `${d.getDate()}/${d.getMonth() + 1}/${d.getFullYear()}`;
}

const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];

/** "today, 4:40 PM", "yesterday, 9:41 PM" or "14 Oct, 6:12 PM" (the year too when it is not this year). Local getters only. */
export function seenWhen(iso: string | null | undefined, now: Date): string {
  if (!iso) return "";
  const t = Date.parse(iso);
  if (Number.isNaN(t)) return "";
  const d = new Date(t);
  const diff = dayNumber(now) - dayNumber(d);
  if (diff <= 0) return `today, ${clock(d)}`;
  if (diff === 1) return `yesterday, ${clock(d)}`;
  const year = d.getFullYear() === now.getFullYear() ? "" : ` ${d.getFullYear()}`;
  return `${d.getDate()} ${MONTHS[d.getMonth()]}${year}, ${clock(d)}`;
}

// ---------------------------------------------------------------- misc

/** The drive of a folder picked with the folder dialog ("E:\\Music" gives "E:"), or null. */
export function drivePrefix(path: string | null | undefined): string | null {
  const m = /^([A-Za-z]):/.exec(path ?? "");
  return m ? `${m[1].toUpperCase()}:` : null;
}

export function formatGb(bytes: number | null | undefined): string {
  if (bytes == null || bytes < 0) return "";
  return `${(bytes / 1024 ** 3).toFixed(bytes >= 10 * 1024 ** 3 ? 0 : 1)} GB`;
}

// ---------------------------------------------------------------- play now (last wizard screen)

export type NiceItemId = "art" | "away" | "wake" | "unlock" | "lights";

export const NICE_ITEM_IDS: readonly NiceItemId[] = ["art", "away", "wake", "unlock", "lights"];
export const SETUP_LATER_STORAGE_KEY = "kynthos.setup.later";

export type NiceRowStatus = "idle" | "later" | "done";

const NICE_ID_SET = new Set<string>(NICE_ITEM_IDS);

function isNiceItemId(value: unknown): value is NiceItemId {
  return typeof value === "string" && NICE_ID_SET.has(value);
}

/** Reads the saved "Later" item ids from raw localStorage JSON; invalid data yields an empty list. */
export function parseLaterIds(raw: string | null | undefined): NiceItemId[] {
  if (!raw) return [];
  try {
    const parsed: unknown = JSON.parse(raw);
    if (!Array.isArray(parsed)) return [];
    const seen = new Set<NiceItemId>();
    for (const entry of parsed) {
      if (isNiceItemId(entry)) seen.add(entry);
    }
    return NICE_ITEM_IDS.filter((id) => seen.has(id));
  } catch {
    return [];
  }
}

export function addLaterId(ids: readonly NiceItemId[], id: NiceItemId): NiceItemId[] {
  if (ids.includes(id)) return [...ids];
  const next = new Set(ids);
  next.add(id);
  return NICE_ITEM_IDS.filter((item) => next.has(item));
}

export function removeLaterId(ids: readonly NiceItemId[], id: NiceItemId): NiceItemId[] {
  return ids.filter((item) => item !== id);
}

export function niceRowStatus(
  id: NiceItemId,
  doneMap: Partial<Record<NiceItemId, boolean>>,
  laterIds: readonly NiceItemId[],
): NiceRowStatus {
  if (doneMap[id]) return "done";
  if (laterIds.includes(id)) return "later";
  return "idle";
}

export function partitionNiceItems(
  doneMap: Partial<Record<NiceItemId, boolean>>,
  laterIds: readonly NiceItemId[],
): { active: { id: NiceItemId; status: "done" | "idle" }[]; later: NiceItemId[] } {
  const active: { id: NiceItemId; status: "done" | "idle" }[] = [];
  const later: NiceItemId[] = [];
  for (const id of NICE_ITEM_IDS) {
    const status = niceRowStatus(id, doneMap, laterIds);
    if (status === "later") later.push(id);
    else active.push({ id, status });
  }
  return { active, later };
}
