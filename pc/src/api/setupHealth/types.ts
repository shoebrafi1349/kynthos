export type ItemStatus = "ready" | "needs" | "problem" | "optional";

export type FixState = "done" | "waitingOnPc" | "failed";

export type ItemLink = {
  label: string;
  url: string;
};

export type ItemFix = {
  admin: boolean;
  label: string;
};

export type Item = {
  detail: Record<string, string>;
  fix: ItemFix | null;
  id: string;
  links: ItemLink[];
  optional: boolean;
  purpose: string;
  status: ItemStatus;
  steps: string[];
  summary: string;
  title: string;
};

export type Report = {
  checked_at: string;
  items: Item[];
  ready: number;
  total: number;
};

export type FixReply = {
  message: string;
  report: Report;
  state: FixState;
};
