import { createSignal, For, Show, type JSX } from "solid-js";
import { Health } from "../../api/health/api";
import { copyText } from "../../helpers/clipboard";
import { PlainWords } from "../../helpers/plainWords";
import { HealthStore } from "../../stores/health";
import CheckRow from "../Setup/CheckRow";
import Callout from "../Setup/Callout";
import { stepMark } from "../../stores/setupLogic";

/** Screen 10: what "Fix it for me" does, step by step, and the last resort if it does not work. */
export default function FixItDialog(): JSX.Element {
  const w = PlainWords.fix;
  const [copied, setCopied] = createSignal(false);
  const outcome = () => HealthStore.fixOutcome();

  async function copyDetails() {
    const r = await Health.supportDetails();
    if (r.status === "ok") setCopied(await copyText(r.data));
  }

  return (
    <div class="s-fixgrid">
      <div class="d-card">
        <div class="d-title" style={{ "margin-bottom": "10px" }}>
          {w.willDo}
        </div>
        <div class="s-chk" style={{ border: "0" }}>
          <For each={HealthStore.fixSteps()}>
            {(s) => (
              <CheckRow
                mark={stepMark(s.status)}
                working={s.status === "active"}
                title={w.steps[s.id] ?? s.message}
                result={w.stepStatus[s.status] ?? ""}
              />
            )}
          </For>
          <Show when={HealthStore.fixSteps().length === 0 && HealthStore.fixRunning()}>
            <CheckRow mark={{ symbol: "", tone: "wait" }} working title={w.steps.restartEngine} result={w.stepStatus.active} />
          </Show>
        </div>
        <Show when={outcome() === "fixed"}>
          <Callout tone="info" icon={"✓"} title={w.doneTitle}>
            {w.doneBody}
          </Callout>
        </Show>
        <Show when={outcome() === "failed" && HealthStore.fixSteps().length === 0 && HealthStore.error()}>
          <Callout tone="bad" title={w.notFixedTitle}>
            {HealthStore.error()?.message}
          </Callout>
        </Show>
        <Show when={outcome() === "nothing"}>
          <Callout tone="info" title={w.nothingTitle}>
            {w.nothingBody}
          </Callout>
        </Show>
      </div>
      <div class="d-card">
        <div class="d-title" style={{ "margin-bottom": "10px" }}>
          {w.after}
        </div>
        <Show when={HealthStore.fixFailed()}>
          <Callout tone="bad" title={w.notFixedTitle}>
            {w.notFixedBody}
          </Callout>
        </Show>
        <div class="d-tiny" style={{ margin: "0 0 10px" }}>
          {HealthStore.reinstalling() ? w.reinstalling : w.afterBody}
        </div>
        <div class="d-row" style={{ gap: "8px", "flex-wrap": "wrap" }}>
          <button class="d-btn" disabled={HealthStore.reinstalling()} onClick={() => void HealthStore.reinstall()}>
            {w.reinstall}
          </button>
          <button class="d-btn ghost" onClick={() => void copyDetails()}>
            {copied() ? PlainWords.health.copied : w.copyDetails}
          </button>
          <Show when={!HealthStore.fixRunning()}>
            <button class="d-btn ghost" onClick={() => HealthStore.closeFix()}>
              {PlainWords.away.finish}
            </button>
          </Show>
        </div>
      </div>
    </div>
  );
}
