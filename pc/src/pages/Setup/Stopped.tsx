import type { JSX } from "solid-js";
import Callout from "../../components/Setup/Callout";
import Wiz, { Spacer } from "../../components/Setup/Wiz";
import { PlainWords } from "../../helpers/plainWords";
import { SetupStore } from "../../stores/setup";

/** Screen shown when the user keeps their existing Sunshine setup and stops Kynthos setup. */
export default function Stopped(): JSX.Element {
  const w = PlainWords.stopped;
  return (
    <Wiz
      step={1}
      title={w.title}
      sub={w.sub}
      practice={SetupStore.isPractice()}
      footer={
        <>
          <Spacer />
          <button class="d-btn primary big" onClick={() => SetupStore.startOver()}>
            {w.startOver}
          </button>
        </>
      }
    >
      <Callout tone="info" title={w.calloutTitle}>
        {w.calloutBody}
      </Callout>
    </Wiz>
  );
}
