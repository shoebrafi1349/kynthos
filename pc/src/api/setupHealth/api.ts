import { call } from "../setup/api";
import type { ApiResult } from "../setup/types";
import type { FixReply, Report } from "./types";

/** Wrappers for the Setup and health Tauri commands. */
export const SetupHealth = {
  check: (id: string | null = null) => call<Report>("setup_health_check", { id }),
  fix: (id: string) => call<FixReply>("setup_health_fix", { id }),
  list: () => call<Report>("setup_health_list"),
};

export type { ApiResult };
