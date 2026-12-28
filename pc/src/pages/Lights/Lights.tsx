import PageHead from "../../components/Kynthos/PageHead";
import { createSignal, Match, onCleanup, onMount, Show, Switch, type JSX } from "solid-js";
import { useNavigate } from "@solidjs/router";
import { X } from "lucide-solid";
import { LightsStore } from "../../stores/lights";
import type { LightsTab } from "../../api/lights/types";
import { Seg } from "../../components/Kynthos/Parts";
import NowTab from "./NowTab";
import ProfilesTab from "./ProfilesTab";
import SchedulesTab from "./SchedulesTab";
import GamesTab from "./GamesTab";
import SignalsTab from "./SignalsTab";
import "../../styles/lights.css";

const [activeTab, setActiveTab] = createSignal<LightsTab>("now");

const TABS: { label: string; value: LightsTab }[] = [
  { label: "Now", value: "now" },
  { label: "Profiles", value: "profiles" },
  { label: "Schedules", value: "schedules" },
  { label: "Games", value: "games" },
  { label: "Signals", value: "signals" },
];

export default function Lights(): JSX.Element {
  const navigate = useNavigate();

  onMount(() => {
    LightsStore.init();
    onCleanup(() => LightsStore.dispose());
  });

  const state = () => LightsStore.state();

  return (
    <div class="d-body lg-page">
      <PageHead title="Lights" time="night">
        <Seg value={activeTab()} options={TABS} onChange={setActiveTab} />
      </PageHead>

      <Show when={LightsStore.error()}>
        {(msg) => (
          <div class="lg-error" role="alert">
            <span>{msg()}</span>
            <button
              type="button"
              class="d-btn sm ghost"
              aria-label="Dismiss error"
              onClick={() => LightsStore.clearError()}
            >
              <X size={14} aria-hidden="true" />
            </button>
          </div>
        )}
      </Show>

      <Show when={state()?.openrgb_installed === false}>
        <div class="d-card lg-missing">
          <div class="d-title">Lights need a free program called OpenRGB</div>
          <p class="d-small" style={{ color: "var(--d-muted)" }}>
            OpenRGB lets Kynthos control your PC lights, headers, and graphics card glow.
          </p>
          <ol>
            <li>Open Setup and health to install or check OpenRGB.</li>
            <li>Open OpenRGB once so it finds the lights inside your PC.</li>
            <li>Return here and check again.</li>
          </ol>
          <div class="d-row">
            <button
              type="button"
              class="d-btn primary sm"
              onClick={() => navigate("/setup-health")}
            >
              Go to Setup and health
            </button>
            <button
              type="button"
              class="d-btn ghost sm"
              onClick={() => void LightsStore.refresh()}
            >
              Check again
            </button>
          </div>
        </div>
      </Show>

      <Show when={state()?.openrgb_installed && state()?.owner === "vendor"}>
        <div class="d-banner">
          <span class="d-grow">
            Another lighting program is controlling your PC lights right now.
          </span>
          <button
            type="button"
            class="d-btn sm ghost"
            onClick={() => navigate("/setup-health")}
          >
            Open Setup and health
          </button>
        </div>
      </Show>

      <Show
        when={state()}
        fallback={
          <div class="d-empty">
            {LightsStore.loading()
              ? "Loading your lights..."
              : "Could not load PC lights right now."}
          </div>
        }
      >
        {(s) => (
          <Switch>
            <Match when={activeTab() === "now"}>
              <NowTab state={s()} />
            </Match>
            <Match when={activeTab() === "profiles"}>
              <ProfilesTab state={s()} />
            </Match>
            <Match when={activeTab() === "schedules"}>
              <SchedulesTab state={s()} />
            </Match>
            <Match when={activeTab() === "games"}>
              <GamesTab state={s()} />
            </Match>
            <Match when={activeTab() === "signals"}>
              <SignalsTab state={s()} />
            </Match>
          </Switch>
        )}
      </Show>
    </div>
  );
}
