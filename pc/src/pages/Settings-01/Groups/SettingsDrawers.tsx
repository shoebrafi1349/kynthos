import { createSignal, Match, Show, Switch, type JSX } from "solid-js";
import { Drawer } from "../../../components/Kynthos/Parts";
import GlobalSettingsPage from "../Settings-Categories/Global/GlobalSettingsPage";
import ApolloSettingsPage from "../Settings-Categories/Apollo/ApolloSettings";
import HostAccess from "../Settings-Categories/Apollo/HostAccess";
import AppInfoSettings from "../Settings-Categories/Global/AppInfoSettings/AppInfo";
import LookSettings from "./LookSettings";
import SupportKynthos from "./SupportKynthos";
import HelpGuide from "./HelpGuide";
import ReportProblem from "./ReportProblem";
import GamesSettingsDrawer from "./GamesSettingsDrawer";
import GameArtSteps from "../../../components/Setup/GameArtSteps";
import { PlainWords } from "../../../helpers/plainWords";

export type SettingsDrawer = "look" | "support" | "about" | "host" | "dns" | "help" | "report" | "art" | "games" | null;

export const [activeDrawer, setActiveDrawer] = createSignal<SettingsDrawer>(null);

export default function SettingsDrawers(): JSX.Element {
  return (
    <Show when={activeDrawer()}>
      {(kind) => (
        <Switch>
          <Match when={kind() === "look"}>
            <Drawer onClose={() => setActiveDrawer(null)} label="Look settings" width="520px">
              <div class="sp-drawer-header">
                <span class="sp-drawer-title">Look</span>
                <button class="d-btn sm ghost" onClick={() => setActiveDrawer(null)}>
                  Done
                </button>
              </div>
              <LookSettings />
            </Drawer>
          </Match>

          <Match when={kind() === "support"}>
            <Drawer onClose={() => setActiveDrawer(null)} label="Support Kynthos" width="min(520px, 100%)">
              <div class="sp-drawer-header">
                <span class="sp-drawer-title">Support Kynthos</span>
                <button class="d-btn sm ghost" onClick={() => setActiveDrawer(null)}>
                  Done
                </button>
              </div>
              <SupportKynthos />
            </Drawer>
          </Match>

          <Match when={kind() === "about"}>
            <Drawer onClose={() => setActiveDrawer(null)} label="About Kynthos" width="580px">
              <div class="sp-drawer-header">
                <span class="sp-drawer-title">About Kynthos</span>
                <button class="d-btn sm ghost" onClick={() => setActiveDrawer(null)}>
                  Done
                </button>
              </div>
              <AppInfoSettings />
            </Drawer>
          </Match>

          <Match when={kind() === "host"}>
            <Drawer onClose={() => setActiveDrawer(null)} label="Streaming host" width="600px">
              <div class="sp-drawer-header">
                <span class="sp-drawer-title">Streaming host</span>
                <button class="d-btn sm ghost" onClick={() => setActiveDrawer(null)}>
                  Done
                </button>
              </div>
              <ApolloSettingsPage />
              <div style={{ "margin-top": "16px" }}>
                <HostAccess />
              </div>
            </Drawer>
          </Match>

          <Match when={kind() === "art"}>
            <Drawer onClose={() => setActiveDrawer(null)} label={PlainWords.gameArt.settingsTitle} width="640px">
              <div class="sp-drawer-header">
                <span class="sp-drawer-title">{PlainWords.gameArt.settingsTitle}</span>
                <button class="d-btn sm ghost" onClick={() => setActiveDrawer(null)}>
                  Done
                </button>
              </div>
              <p class="d-tiny" style={{ "margin-bottom": "12px" }}>
                {PlainWords.gameArt.missingBody}
              </p>
              <div class="ak-drawer">
                <GameArtSteps onSaved={() => undefined} />
              </div>
            </Drawer>
          </Match>

          <Match when={kind() === "dns"}>
            <Drawer onClose={() => setActiveDrawer(null)} label="DNS settings" width="580px">
              <div class="sp-drawer-header">
                <span class="sp-drawer-title">DNS</span>
                <button class="d-btn sm ghost" onClick={() => setActiveDrawer(null)}>
                  Done
                </button>
              </div>
              <GlobalSettingsPage settingsPart="global-dns" />
            </Drawer>
          </Match>

          <Match when={kind() === "help"}>
            <Drawer onClose={() => setActiveDrawer(null)} label="Help" width="580px">
              <div class="sp-drawer-header">
                <span class="sp-drawer-title">Help</span>
                <button class="d-btn sm ghost" onClick={() => setActiveDrawer(null)}>
                  Done
                </button>
              </div>
              <HelpGuide onOpenReport={() => setActiveDrawer("report")} />
            </Drawer>
          </Match>

          <Match when={kind() === "report"}>
            <Drawer
              onClose={() => setActiveDrawer(null)}
              label={PlainWords.report.drawerTitle}
              width="min(820px, 100%)"
            >
              <div class="sp-drawer-header">
                <span class="sp-drawer-title">{PlainWords.report.drawerTitle}</span>
                <button class="d-btn sm ghost" onClick={() => setActiveDrawer(null)}>
                  {PlainWords.report.done}
                </button>
              </div>
              <ReportProblem />
            </Drawer>
          </Match>

          <Match when={kind() === "games"}>
            <Drawer onClose={() => setActiveDrawer(null)} label="Games" width="580px">
              <div class="sp-drawer-header">
                <span class="sp-drawer-title">Games</span>
                <button type="button" class="d-btn sm ghost" onClick={() => setActiveDrawer(null)}>
                  Done
                </button>
              </div>
              <GamesSettingsDrawer />
            </Drawer>
          </Match>
        </Switch>
      )}
    </Show>
  );
}
