import { Accessor, Setter } from "solid-js";
import { KynthosDnsConfig, GamehubSettings } from "../../bindings";

export type SettingsHandlers = {
  handleSwitchCheckChange?: (key: string) => void | Promise<void>;
  handleTextCheckChange?: (...args: any[]) => void | Promise<void>;
};

export type SettingsSectionProps<T> = SettingsHandlers & {
  settings: Accessor<T>;
  isDirty?: (path: string) => boolean;
  savePulse?: (path: string) => boolean;
};

export type GlobalSettings = {
  dns: KynthosDnsConfig;
  display: GamehubSettings;
};

export type GlobalSettingsPart =
  | "global-display"
  | "global-dns"
  | "global-appinfo"
  | "global-apollo";

export type SettingsPart = GlobalSettingsPart;

export type SettingsGroup = "global" | "torrent";
export type SettingsContextType = {
  activeCategory: Accessor<SettingsPart>;
  setActiveCategory: Setter<SettingsPart>;
  activeGroup: Accessor<SettingsGroup>;
  setActiveGroup: Setter<SettingsGroup>;
};

export type SettingsTypes = GlobalSettings[keyof GlobalSettings];
