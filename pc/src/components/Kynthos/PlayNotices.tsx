import { onCleanup, onMount, Show } from "solid-js";
import { useToast } from "solid-notifications";
import { SCREEN_NAMES, type PlayQuestion } from "../../api/play";
import { answerPlayQuestion, dismissAsk, playAsked, startPlayNotices } from "../../stores/play";
import { useDialogKeys } from "./Parts";

/** App-wide: toasts for steps that did not work, and "Keep your changes?" once after playing. */
export default function PlayNotices() {
  const { notify } = useToast();
  onMount(() => onCleanup(startPlayNotices((text) => notify(text, { type: "info" }))));
  return (
    <Show when={playAsked()[0]} keyed>
      {(q) => <Ask question={q} />}
    </Show>
  );
}

function Ask(props: { question: PlayQuestion }) {
  const { notify } = useToast();
  // Closing without an answer changes nothing: the game page keeps asking.
  const focusBox = useDialogKeys(() => dismissAsk(props.question.game_id));
  const screen = () => SCREEN_NAMES[props.question.screen];
  const answer = (keep: boolean) =>
    void answerPlayQuestion(props.question.game_id, keep).catch((e) => notify(String(e), { type: "error" }));
  return (
    <div class="gp-ask">
      <div role="dialog" aria-modal="true" aria-labelledby="gp-ask-title" tabindex="-1" ref={focusBox}>
        <h3 id="gp-ask-title">Keep your changes for {screen()}?</h3>
        <p>
          The settings changed while you played {props.question.title} on the {screen()}. Keep them for next time, or
          go back to the saved {screen()} copy.
        </p>
        <div class="gp-acts end">
          <button type="button" class="d-btn ghost" onClick={() => answer(false)}>
            Undo
          </button>
          <button type="button" class="d-btn primary" onClick={() => answer(true)}>
            Keep
          </button>
        </div>
      </div>
    </div>
  );
}
