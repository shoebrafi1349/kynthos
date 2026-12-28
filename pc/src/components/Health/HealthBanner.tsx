import { createEffect, createSignal, on, Show, type JSX } from "solid-js";
import { useLocation } from "@solidjs/router";
import { Health } from "../../api/health/api";
import { helpActionOf } from "../../helpers/healthHelp";
import { PlainWords } from "../../helpers/plainWords";
import { HealthStore } from "../../stores/health";
import Callout from "../Setup/Callout";
import FixItDialog from "./FixItDialog";

const DOT = "●";

/**
 * Screen 10: on Home, a plain sentence about what is wrong and what still works. A problem Kynthos can
 * repair gets the "Fix it for me" button; one only the person can change in Windows gets a plain note
 * (round-16-audit-fixes.html, 1c) with the real problem in words and no button.
 */
export default function HealthBanner(): JSX.Element {
  const location = useLocation();
  const w = PlainWords.banner;
  const onHome = () => location.pathname === "/" || location.pathname === "";
  const tone = () => HealthStore.tone();
  const kind = () => HealthStore.bannerKind();
  const show = () => onHome() && (tone() === "bad" || tone() === "warn" || HealthStore.fixOpen());
  const title = () => HealthStore.problem()?.title ?? (tone() === "bad" ? w.brokenTitle : w.attentionTitle);
  const body = () => HealthStore.problem()?.detail ?? (tone() === "bad" ? w.brokenBody : w.attentionBody);

  const help = () => helpActionOf(HealthStore.problem());
  const [openFailed, setOpenFailed] = createSignal(false);
  // A failed "open settings" belongs to the problem it was tried for.
  createEffect(on(() => HealthStore.problem()?.id, () => setOpenFailed(false), { defer: true }));

  async function openHelp() {
    const action = help();
    if (!action) return;
    const r = await Health.openHelpLink(action.uri);
    setOpenFailed(r.status === "error");
  }

  return (
    <Show when={show()}>
      <div class="s-bannerwrap" style={{ display: "grid", gap: "14px" }}>
        <Show when={tone() !== "ok"}>
          <Callout
            class={kind() === "note" ? "s-banner note" : "s-banner"}
            tone="warn"
            icon={DOT}
            title={title()}
            action={
              <>
                <Show when={kind() === "fix"}>
                  <button class="d-btn primary big" disabled={HealthStore.fixRunning()} onClick={() => void HealthStore.startFix()}>
                    {w.fix}
                  </button>
                </Show>
                <Show when={kind() === "note" && help()}>
                  {(action) => (
                    <button class="d-btn primary big" onClick={() => void openHelp()}>
                      {action().label}
                    </button>
                  )}
                </Show>
              </>
            }
          >
            {body()}
          </Callout>
        </Show>
        <Show when={tone() !== "ok" && kind() === "note" && help()}>
          <div class="d-tiny">{w.noFixNote}</div>
        </Show>
        <Show when={openFailed()}>
          <div class="d-tiny s-bad" role="alert">
            {w.openFailed}
          </div>
        </Show>
        <Show when={HealthStore.fixOpen()}>
          <FixItDialog />
        </Show>
      </div>
    </Show>
  );
}
