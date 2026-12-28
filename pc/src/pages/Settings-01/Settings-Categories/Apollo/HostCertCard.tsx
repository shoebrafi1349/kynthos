import { createSignal, Show } from "solid-js";
import type { JSX } from "solid-js";
import { Apollo } from "../../../../api/apollo/api";
import ConnectFrame from "../../../../components/Setup/ConnectFrame";
import { PlainWords } from "../../../../helpers/plainWords";
import "../../../Setup/setup.css";

type Notify = (message: string, options: { type: "success" | "error" | "info" | "warning" }) => void;

/**
 * Settings > Security: "Reset host certificate" with a plain confirmation (round-17-offline-and-new.html,
 * 3c). No command reports when the certificate was pinned, so the dialog leaves that chip out.
 */
export default function HostCertCard(props: { notify: Notify }): JSX.Element {
  const w = PlainWords.security;
  const [open, setOpen] = createSignal(false);
  const [busy, setBusy] = createSignal(false);

  async function reset() {
    setBusy(true);
    const r = await Apollo.resetHostCertPin();
    setBusy(false);
    setOpen(false);
    if (r.status === "error") return props.notify(r.error || w.resetFailed, { type: "error" });
    props.notify(r.data, { type: "success" });
  }

  const footer = (
    <>
      <button class="d-btn ghost big" disabled={busy()} onClick={() => setOpen(false)}>
        {w.cancel}
      </button>
      <span class="s-sp" />
      <button class="d-btn primary big" disabled={busy()} onClick={() => void reset()}>
        {busy() ? w.resetting : w.resetConfirm}
      </button>
    </>
  );

  return (
    <div class="bg-background-30 border border-secondary-20 rounded-xl p-5 flex flex-col gap-3">
      <h3 class="text-lg font-semibold text-text">{w.title}</h3>
      <div class="flex items-center justify-between gap-4">
        <p class="text-sm text-muted">{w.certSub}</p>
        <button class="d-btn" style={{ flex: "none" }} onClick={() => setOpen(true)}>
          {w.resetButton}
        </button>
      </div>
      <Show when={open()}>
        <ConnectFrame variant="dialog" title={w.certTitle} sub={w.certSub} footer={footer} onClose={() => !busy() && setOpen(false)}>
          <div class="s-callout info">
            <div class="s-cbody">{w.certBody}</div>
          </div>
        </ConnectFrame>
      </Show>
    </div>
  );
}
