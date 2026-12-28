/** Wake and unlock, as `wake_unlock/engine.rs` and `store.rs` send it. */
export type UnlockPhone = {
  id: string;
  name: string;
  /** Local time with its offset. */
  pairedAt: string;
  allowed: boolean;
  /** Switched off after too many wrong tries. */
  stopped: boolean;
  /** The number the phone shows too; null until the phone asked once. */
  checkNumber: string | null;
  /** Also does the first sign-in after the PC starts. */
  powerOn: boolean;
};

export type UnlockLogEntry = {
  at: string;
  device: string;
  text: string;
  kind: "ok" | "warn" | "bad";
  detail: string;
};

export type UnlockState = {
  setUp: boolean;
  partial: boolean;
  needsNewPassword: boolean;
  /** Why it cannot be turned on in the folder Kynthos is in. */
  folderProblem: string | null;
  phones: UnlockPhone[];
  powerOnAway: boolean;
  /** Phones that should not do the first sign-in any more, but still can. */
  powerOnLeft: string[];
  log: UnlockLogEntry[];
};

export type UnlockChange = { done: boolean; message: string; state: UnlockState };
