import { createSignal, For, Show, type JSX } from "solid-js";
import { Setup } from "../../api/setup/api";
import Callout from "../../components/Setup/Callout";
import CheckRow from "../../components/Setup/CheckRow";
import Wiz, { Spacer } from "../../components/Setup/Wiz";
import { PlainWords, scrub } from "../../helpers/plainWords";
import { SetupStore } from "../../stores/setup";
import { stepMark } from "../../stores/setupLogic";

/** Screen 3a: the named steps with real progress, and the one restart question. */
export default function Install(): JSX.Element {
  const w = PlainWords.install;
  const [restartFailed, setRestartFailed] = createSignal(false);
  const [deferred, setDeferred] = createSignal(false);
  const [continueFailed, setContinueFailed] = createSignal(false);

  const steps = () => SetupStore.status()?.steps ?? [];
  const restartNeeded = () => SetupStore.status()?.state === "restartNeeded";
  const eta = () => {
    const m = SetupStore.etaMin();
    if (m === null) return "";
    return m <= 1 ? w.etaSeconds : w.etaMinutes(m);
  };

  async function continueWithoutRestart() {
    setContinueFailed(false);
    if (!(await SetupStore.runCheck())) setContinueFailed(true);
  }

  async function restartNow() {
    setRestartFailed(false);
    const r = await Setup.restartPc();
    if (r.status === "error") setRestartFailed(true);
  }

  return (
    <Wiz
      step={2}
      title={w.title}
      sub={w.sub}
      practice={SetupStore.isPractice()}
      footer={
        <>
          <span class="d-tiny" aria-live="polite">
            {eta()}
          </span>
          <Spacer />
          <button class="d-btn ghost" onClick={() => void SetupStore.cancel()}>
            {w.cancel}
          </button>
        </>
      }
    >
      <div class="s-chk">
        <For each={steps()}>
          {(s) => (
            <CheckRow
              mark={stepMark(s.status)}
              working={s.status === "active"}
              title={w.stepLabels[s.id] ?? scrub(s.label)}
              hint={w.stepHints[s.id]}
              percent={s.percent}
              result={s.status === "active" && s.percent != null ? `${Math.round(s.percent)}%` : (w.statusWords[s.status] ?? "")}
            />
          )}
        </For>
      </div>
      <Show when={restartNeeded()}>
        <Callout
          tone="info"
          title={deferred() ? w.restartLaterTitle : w.restartTitle}
          action={
            <span class="d-row">
              <Show when={!deferred()}>
                <button class="d-btn sm ghost" onClick={() => setDeferred(true)}>
                  {w.later}
                </button>
              </Show>
              <Show when={deferred()}>
                <button class="d-btn sm ghost" onClick={() => void continueWithoutRestart()}>
                  {w.restartContinue}
                </button>
              </Show>
              <button class="d-btn sm primary" onClick={() => void restartNow()}>
                {w.restartNow}
              </button>
            </span>
          }
        >
          {deferred() ? w.restartLaterBody : w.restartBody}
        </Callout>
      </Show>
      <Show when={continueFailed()}>
        <Callout tone="bad">{w.restartContinueFailed}</Callout>
      </Show>
      <Show when={restartFailed()}>
        <Callout tone="bad">{w.restartFailed}</Callout>
      </Show>
    </Wiz>
  );
}
