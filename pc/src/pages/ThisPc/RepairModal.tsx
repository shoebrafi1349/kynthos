import { For, Show, type JSX } from "solid-js";
import { HealthStore } from "../../stores/health";
import { PlainWords } from "../../helpers/plainWords";

export default function RepairModal(): JSX.Element {
  const words = PlainWords.fix;
  const outcome = () => HealthStore.fixOutcome();
  const running = () => HealthStore.fixRunning();

  const stepTitle = (id: string, fallback: string) => words.steps[id] ?? fallback;
  const statusLabel = (status: string) => words.stepStatus[status] ?? status;

  return (
    <div class="tpc-modal-backdrop" onClick={(e) => {
      if (e.target === e.currentTarget && !running()) {
        HealthStore.closeFix();
      }
    }}>
      <div class="tpc-modal">
        <div class="d-row d-between">
          <span class="d-title">{words.willDo}</span>
          <Show when={!running()}>
            <button
              type="button"
              class="d-link"
              onClick={() => HealthStore.closeFix()}
            >
              Close
            </button>
          </Show>
        </div>

        <div class="tpc-steps">
          <For each={HealthStore.fixSteps()}>
            {(step) => (
              <div class="tpc-step-item">
                <span>{stepTitle(step.id, step.message)}</span>
                <span class="d-chip ghost">{statusLabel(step.status)}</span>
              </div>
            )}
          </For>
        </div>

        <Show when={outcome() === "fixed"}>
          <div class="tpc-callout ok">
            <b>{words.doneTitle}</b>
            {words.doneBody}
          </div>
        </Show>

        <Show when={outcome() === "nothing"}>
          <div class="tpc-callout info">
            <b>{words.nothingTitle}</b>
            {words.nothingBody}
          </div>
        </Show>

        <Show when={outcome() === "failed"}>
          <div class="tpc-callout warn">
            <b>{words.notFixedTitle}</b>
            Please check your network and Windows Firewall settings.
          </div>
        </Show>

        <div class="d-row" style={{ "justify-content": "flex-end", "margin-top": "6px" }}>
          <button
            type="button"
            class="d-btn primary sm"
            disabled={running()}
            onClick={() => HealthStore.closeFix()}
          >
            {running() ? "Working..." : "Done"}
          </button>
        </div>
      </div>
    </div>
  );
}
