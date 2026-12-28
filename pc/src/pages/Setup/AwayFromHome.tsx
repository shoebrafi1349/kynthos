import { Show, type JSX } from "solid-js";
import Callout from "../../components/Setup/Callout";
import CheckRow from "../../components/Setup/CheckRow";
import Wiz, { Spacer } from "../../components/Setup/Wiz";
import { PlainWords } from "../../helpers/plainWords";
import { SetupStore } from "../../stores/setup";
import { awayCurrentStep } from "../../stores/setupLogic";

/** Screen 11a: three plain steps to play away from home. Reached from the assistant or Settings > Health. */
export default function AwayFromHome(): JSX.Element {
  const w = PlainWords.away;
  const step = () => awayCurrentStep(SetupStore.away());

  const mark = (n: number) => (step() > n ? { symbol: "✓", tone: "ok" as const } : { symbol: String(n), tone: "wait" as const });
  const ready = () => step() === 3;

  return (
    <Wiz
      step={3}
      title={ready() ? w.done : w.title}
      sub={ready() ? w.doneBody : w.sub}
      practice={SetupStore.isPractice()}
      footer={
        ready() ? (
          <>
            <Spacer />
            <button class="d-btn primary big" onClick={() => SetupStore.closeAway()}>
              {w.finish}
            </button>
          </>
        ) : (
          <>
            <button class="d-btn ghost" onClick={() => void SetupStore.skipAway()}>
              {w.notNow}
            </button>
            <Spacer />
            <span class="d-tiny">{w.laterHint}</span>
          </>
        )
      }
    >
      <div class="s-chk">
        <CheckRow mark={mark(1)} title={w.installTitle} hint={step() > 1 ? w.installedDone : w.installBody} working={SetupStore.awayBusy() && step() === 1}>
          <Show when={step() === 1}>
            <button class="d-btn primary" disabled={SetupStore.awayBusy()} onClick={() => void SetupStore.installAway()}>
              {w.install}
            </button>
          </Show>
        </CheckRow>
        <CheckRow mark={mark(2)} title={w.signInTitle} hint={w.signInBody} result={step() < 2 ? w.afterStep1 : undefined}>
          <Show when={step() === 2}>
            <button class="d-btn primary" disabled={SetupStore.awayBusy()} onClick={() => void SetupStore.signInAway()}>
              {w.signIn}
            </button>
          </Show>
        </CheckRow>
        <CheckRow mark={mark(3)} title={w.deviceTitle} hint={w.deviceBody} result={step() < 3 ? w.afterStep2 : undefined} />
      </div>
      <Show when={SetupStore.away()?.state === "error"}>
        <Callout tone="bad">{w.errorBody}</Callout>
      </Show>
      <Callout tone="info" title={w.whyTitle}>
        {w.whyBody}
      </Callout>
    </Wiz>
  );
}
