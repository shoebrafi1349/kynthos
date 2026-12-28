import PageHead from "../../components/Kynthos/PageHead";
import type { JSX } from "solid-js";
import "../../styles/settings-page.css";
import AppCard from "./Groups/AppCard";
import DiskSpaceCard from "./Groups/DiskSpaceCard";
import NotificationsCard from "./Groups/NotificationsCard";
import GamesCard from "./Groups/GamesCard";
import StreamingHostCard from "./Groups/StreamingHostCard";
import GameArtCard from "./Groups/GameArtCard";
import HelpCard from "./Groups/HelpCard";
import AdvancedCard from "./Groups/AdvancedCard";
import LightsDaylight from "./LightsDaylight";
import SettingsDrawers, { setActiveDrawer } from "./Groups/SettingsDrawers";

export default function Settings(): JSX.Element {
  return (
    <div class="d-body sp-page">
      <PageHead title="Settings" time="dusk" />

      <div class="sp-grid">
        <AppCard onOpenDrawer={setActiveDrawer} />
        <DiskSpaceCard />
        <NotificationsCard />
        <LightsDaylight />
        <GamesCard onOpenDrawer={setActiveDrawer} />
        <GameArtCard onOpenDrawer={setActiveDrawer} />
        <StreamingHostCard onOpenDrawer={setActiveDrawer} />
        <HelpCard onOpen={setActiveDrawer} />
        <AdvancedCard onOpenDrawer={setActiveDrawer} />
      </div>

      <SettingsDrawers />
    </div>
  );
}
