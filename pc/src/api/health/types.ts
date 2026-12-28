// Hand-written mirrors of kynthos-health/src/types.rs (camelCase JSON). `bindings.ts` is
// not regenerated for these, so this file is the source of truth for the frontend.
export type { ApiError, ApiResult } from "../setup/types";

export type HealthStatus = "ok" | "warn" | "bad";
export type HealthOverall = "ok" | "attention" | "broken";

export type HealthItem = {
  /** "engine" | "devices" | "away" | "graphics" | "firewall" | "lan" | "network" */
  id: string;
  status: HealthStatus | (string & {});
  title: string;
  detail: string;
  fixable: boolean;
  /** One button for a problem Kynthos cannot fix itself; older backends leave it out. */
  helpAction?: { label: string; uri: string } | null;
};

export type HealthReport = {
  overall: HealthOverall | (string & {});
  items: HealthItem[];
  engineVersion: string | null;
  testedLatest: string | null;
  lastCheckedAt: string;
  autoUpdate: boolean;
};

export type FixStepId = "restartEngine" | "checkFirewall" | "checkPhoneReach" | "reinstallEngine";

export type FixStep = {
  id: FixStepId | (string & {});
  /** "todo" | "active" | "done" | "failed" | "skipped" */
  status: string;
  message: string;
};

export type FixRun = { id: string; steps: FixStep[] };

/** `at` is RFC 3339. */
export type RecentFix = { id: string; title: string; detail: string; at: string };

export type AwayState = "notInstalled" | "installed" | "needsLogin" | "waiting" | "running" | "stopped" | "error";

export type AwayStatus = {
  state: AwayState | (string & {});
  installedVersion: string | null;
  latestVersion: string | null;
  authUrl: string | null;
  ips: string[] | null;
  dnsName: string | null;
};

/** `health::changed` */
export type HealthChangedEvent = { overall: string };
/** `health::fixProgress` (the backend also sends `message`). */
export type FixProgressEvent = { runId: string; stepId: string; status: string; message?: string };
/** `away::state` */
export type AwayStateEvent = { state: string; authUrl?: string | null };
