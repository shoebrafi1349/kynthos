import PageHead from "../../components/Kynthos/PageHead";
import { createSignal, onCleanup, onMount, Show, type JSX } from "solid-js";
import { useNavigate } from "@solidjs/router";
import { ShieldCheck } from "lucide-solid";
import { KynthosStore } from "../../stores/kynthos";
import LiveNowCard from "../../components/LiveNowCard";
import PcCard from "./PcCard";
import HealthCard from "./HealthCard";
import StorageCard from "./StorageCard";
import LaptopCard from "./LaptopCard";
import ThisPcMonthCard from "../../components/ThisPcMonthCard";
import { PcExtraStore } from "../../stores/pcExtra";
import { SetupHealth } from "../../api/setupHealth/api";
import type { Report } from "../../api/setupHealth/types";
import "../../styles/this-pc.css";

const PC_POLL_MS = 15_000;

export default function ThisPc(): JSX.Element {
  const navigate = useNavigate();
  const [setupReport, setSetupReport] = createSignal<Report | null>(null);

  onMount(() => {
    void KynthosStore.refreshPc();
    void PcExtraStore.refreshPcExtra();
    void KynthosStore.refreshSession();
    void SetupHealth.list().then((res) => {
      if (res.status === "ok") setSetupReport(res.data);
    });
    const timer = setInterval(() => {
      void PcExtraStore.refreshPcExtra();
      void KynthosStore.refreshPc();
      void KynthosStore.refreshSession();
    }, PC_POLL_MS);
    onCleanup(() => clearInterval(timer));
  });

  const setupTone = (rep: Report) =>
    rep.items.some((item) => item.status === "problem" || item.status === "needs") ? "warn" : "ok";

  return (
    <div class="d-body">
      <PageHead title="This PC" time="dusk">
        <Show when={setupReport()}>
          {(rep) => (
            <button
              type="button"
              class="tpc-setup-link"
              onClick={() => navigate("/setup-health")}
            >
              <ShieldCheck size={15} aria-hidden="true" />
              <span>Setup and health</span>
              <span class={`d-chip ${setupTone(rep())}`}>
                {rep().ready} of {rep().total} ready
              </span>
            </button>
          )}
        </Show>
      </PageHead>
      <div class="tpc-grid">
        <LiveNowCard />
        <PcCard />
        <HealthCard />
        <ThisPcMonthCard />
        <StorageCard />
        <LaptopCard />
      </div>
    </div>
  );
}
