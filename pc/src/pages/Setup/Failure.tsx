import { createSignal, Show, type JSX } from "solid-js";
import { Setup } from "../../api/setup/api";
import Callout from "../../components/Setup/Callout";
import CheckRow from "../../components/Setup/CheckRow";
import Wiz, { Spacer } from "../../components/Setup/Wiz";
import { copyText } from "../../helpers/clipboard";
import { FAILURE_HEADLINES, PlainWords, scrub } from "../../helpers/plainWords";
import { SetupStore } from "../../stores/setup";

/** Screen 3b: what happened, what was and was not changed, and three ways forward. */
export default function Failure(): JSX.Element {
  const w = PlainWords.failure;
  const [copied, setCopied] = createSignal(false);

  const failure = () => SetupStore.status()?.failure ?? SetupStore.failure();
  const message = () => scrub(failure()?.message) || PlainWords.generic.notReady;
  const headline = () => FAILURE_HEADLINES[failure()?.code ?? ""] ?? PlainWords.generic.wentWrong;
  const retryHint = () => (failure()?.code === "uacCancelled" ? w.retryBodyPermission : w.retryBody);
  const canRetry = () => failure()?.canRetry ?? true;
  const helpAction = () => (SetupStore.status()?.failure?.helpAction ?? null) as string | null;

  async function copyDetails() {
    const r = await Setup.supportDetails();
    const text = r.status === "ok" ? r.data : `${failure()?.code ?? "unknown"}: ${message()}`;
    setCopied(await copyText(text));
  }

  return (
    <Wiz
      step={2}
      title={w.title}
      sub={w.sub}
      practice={SetupStore.isPractice()}
      footer={
        <>
          <button class="d-btn ghost" onClick={() => void copyDetails()}>
            {copied() ? w.copied : w.copyDetails}
          </button>
          <Spacer />
          <button class="d-btn ghost" onClick={() => void SetupStore.installedMyself()}>
            {w.installedMyself}
          </button>
        </>
      }
    >
      <Callout tone="bad" title={headline()}>
        {message()}
      </Callout>
      <div class="s-chk">
        <CheckRow mark={{ symbol: "1", tone: "wait" }} title={w.retryTitle} hint={retryHint()}>
          <button class="d-btn primary" disabled={!canRetry()} onClick={() => void SetupStore.retry()}>
            {w.retryButton}
          </button>
        </CheckRow>
        <CheckRow mark={{ symbol: "2", tone: "wait" }} title={w.downloadTitle} hint={w.downloadBody}>
          <button class={`d-btn ${helpAction() === "openDownloadPage" ? "primary" : ""}`} onClick={() => void Setup.openDownloadPage()}>
            {w.downloadButton}
          </button>
        </CheckRow>
        <CheckRow mark={{ symbol: "3", tone: helpAction() === "checkAntivirus" ? "todo" : "wait" }} title={w.antivirusTitle} hint={w.antivirusBody} />
      </div>
      <Show when={SetupStore.error()}>
        <Callout tone="bad">{scrub(SetupStore.error()?.message)}</Callout>
      </Show>
    </Wiz>
  );
}
