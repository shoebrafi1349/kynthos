import { onMount, type JSX } from "solid-js";
import { useToast } from "solid-notifications";
import { closedMessage, closeTitle, shortTitle } from "../../helpers/screenGuard";
import { PlainWords } from "../../helpers/plainWords";
import { ScreenGuardStore } from "../../stores/screenGuard";
import ConnectFrame from "../Setup/ConnectFrame";
import "../../pages/Setup/setup.css";

/** Stream guard 1b: the second tap before a paused game is closed. "Keep it" has focus first. */
export default function CloseGameDialog(): JSX.Element {
  const w = PlainWords.screenLost;
  const { notify } = useToast();
  let keepButton: HTMLButtonElement | undefined;
  // The frame focuses its own box on mount; move focus to the safe button afterwards.
  onMount(() => setTimeout(() => keepButton?.focus(), 0));

  const title = () => ScreenGuardStore.title();
  const busy = () => ScreenGuardStore.closing();
  const cancel = () => !busy() && ScreenGuardStore.dismissConfirm();

  async function confirm() {
    const name = title();
    const ok = await ScreenGuardStore.closeGame();
    ScreenGuardStore.dismissConfirm();
    notify(ok ? closedMessage(name) : w.closeFailed, { type: ok ? "success" : "error" });
  }

  const footer = (
    <>
      <button class="d-btn ghost big" ref={keepButton} disabled={busy()} onClick={cancel}>
        {w.keep}
      </button>
      <span class="s-sp" />
      <button class="d-btn danger big" disabled={busy()} onClick={() => void confirm()}>
        {busy() ? w.closing : w.close}
      </button>
    </>
  );

  return (
    <ConnectFrame variant="dialog" title={closeTitle(title())} sub={w.closeBody} footer={footer} onClose={cancel}>
      <div class="s-callout info">
        <div class="s-cbody">
          <div style={{ display: "flex", "justify-content": "space-between", "align-items": "center", gap: "12px" }}>
            <b style={{ margin: 0 }}>{shortTitle(title())}</b>
            <span class="d-chip">{w.chip}</span>
          </div>
          <div class="d-tiny" style={{ "margin-top": "6px" }}>
            {w.closeNote}
          </div>
        </div>
      </div>
    </ConnectFrame>
  );
}
