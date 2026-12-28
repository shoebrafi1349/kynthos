import type { ApiResult, AwayStatus, FixRun, HealthReport, RecentFix } from "./types";
import { call } from "../setup/api";

// Thin wrappers over the health, repair and away-from-home commands (kynthos-health).

export const Health = {
  checkNow: () => call<HealthReport>("health_check_now"),
  fixItForMe: () => call<FixRun>("health_fix_it_for_me"),
  /** Opens a Windows Settings page (`ms-settings:` addresses only). */
  openHelpLink: (uri: string) => call<null>("health_open_help_link", { uri }),
  recentFixes: () => call<RecentFix[]>("health_recent_fixes"),
  reinstallEngine: () => call<null>("health_reinstall_engine"),
  setAutoUpdate: (enabled: boolean) => call<null>("health_set_auto_update", { enabled }),
  status: () => call<HealthReport>("health_status"),
  supportDetails: () => call<string>("health_support_details"),
};

export const Away = {
  cancel: () => call<null>("away_cancel"),
  install: () => call<null>("away_install"),
  openSignInAgain: () => call<null>("away_open_sign_in_again"),
  skip: () => call<null>("away_skip"),
  startSignIn: () => call<AwayStatus>("away_start_sign_in"),
  status: () => call<AwayStatus>("away_status"),
};

export type { ApiResult };
