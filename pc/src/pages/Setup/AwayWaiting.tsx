import { createSignal, Show, type JSX } from "solid-js";
import { Away } from "../../api/health/api";
import CheckRow from "../../components/Setup/CheckRow";
import Wiz, { Spacer } from "../../components/Setup/Wiz";
import { copyText } from "../../helpers/clipboard";
import { PlainWords } from "../../helpers/plainWords";
import { SetupStore } from "../../stores/setup";

/** Screen 11b: the browser is open; Kynthos waits and carries on by itself when the sign-in completes. */
export default function AwayWaiting(): JSX.Element {
  const w = PlainWords.away;
  const [copied, setCopied] = createSignal(false);
  const link = () => SetupStore.away()?.authUrl ?? null;

  async function copyLink() {
    const url = link();
    if (url) setCopied(await copyText(url));
  }

  return (
    <Wiz
      step={3}
      title={w.waitingTitle}
      sub={w.waitingSub}
      practice={SetupStore.isPractice()}
      footer={
        <>
          <button class="d-btn ghost" onClick={() => void SetupStore.cancelAway()}>
            {w.cancel}
          </button>
          <Spacer />
          <span class="d-tiny">{w.waitingHint}</span>
        </>
      }
    >
      <div class="s-chk">
        <CheckRow mark={{ symbol: "✓", tone: "ok" }} title={w.installedDone} result="Done" />
        <CheckRow
          mark={{ symbol: "2", tone: "wait" }}
          working
          title={w.waitingStep}
          hint={`${w.browserHint}`}
          result="Waiting"
        >
          <span class="d-row" style={{ gap: "12px" }}>
            <button class="d-link" onClick={() => void Away.openSignInAgain()}>
              {w.openAgain}
            </button>
            <Show when={link()}>
              <button class="d-link" onClick={() => void copyLink()}>
                {copied() ? "Link copied" : `Copy the link`}
              </button>
            </Show>
          </span>
        </CheckRow>
        <CheckRow mark={{ symbol: "3", tone: "wait" }} title={w.deviceTitle} hint={w.deviceWaitBody} result={w.waitingNext} />
      </div>
    </Wiz>
  );
}
