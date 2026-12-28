export type Store = "steam" | "epic" | "gog" | "hoyoplay" | "xbox" | "ea" | "folder";

export type StoreId = Exclude<Store, "folder">;

export type Find = {
  cover: string | null;
  folder: string;
  id: string;
  store: Store;
  title: string;
};

export type AddStep = "host" | "art" | "ready" | "failed";

export type AddProgress = {
  game_key: string | null;
  id: string;
  message: string;
  step: AddStep;
  title: string;
};

export type FoundState = {
  adding: AddProgress[];
  finds: Find[];
  host_ready: boolean;
  last_scan: string | null;
  scanning: boolean;
};

export type StoreRow = {
  enabled: boolean;
  id: StoreId;
  installed: boolean;
  name: string;
  path: string | null;
};

export type HiddenFind = {
  id: string;
  store: Store;
  title: string;
};

export type GamesSettings = {
  folders: string[];
  hidden: HiddenFind[];
  stores: StoreRow[];
};

export type LibraryChangedEvent = {
  exe_exists: boolean;
  game_key: string;
};

export type MissingActionReply = {
  ok: boolean;
};
