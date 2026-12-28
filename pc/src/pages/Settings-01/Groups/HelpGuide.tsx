import { createSignal, For, Show, type JSX } from "solid-js";
import { Health } from "../../../api/health/api";
import { copyText } from "../../../helpers/clipboard";
import { PlainWords } from "../../../helpers/plainWords";

/** The Help guide shown in the Settings > Help drawer (round-12, Ready screen footer points here). */
export default function HelpGuide(props: { onOpenReport?: () => void }): JSX.Element {
  const w = PlainWords.help;
  const [copied, setCopied] = createSignal(false);

  async function copyDetails() {
    const r = await Health.supportDetails();
    if (r.status === "ok") setCopied(await copyText(r.data));
  }

  return (
    <div>
      <Show when={props.onOpenReport}>
        {(openReport) => (
          <div class="sp-card" style={{ "margin-bottom": "12px" }}>
            <div class="sp-card-title">
              <h3>{w.reportCardTitle}</h3>
            </div>
            <p class="d-small" style={{ margin: "0 0 10px" }}>
              {w.reportCardSub}
            </p>
            <button type="button" class="d-btn primary sm" onClick={() => openReport()()}>
              {w.reportCardButton}
            </button>
          </div>
        )}
      </Show>
      <For each={w.sections}>
        {(section) => (
          <div class="sp-card" style={{ "margin-bottom": "12px" }}>
            <div class="sp-card-title">
              <h3>{section.title}</h3>
            </div>
            <ol style={{ margin: "0", "padding-left": "20px", "line-height": "1.5" }}>
              <For each={section.steps}>{(step) => <li>{step}</li>}</For>
            </ol>
          </div>
        )}
      </For>
      <div style={{ display: "flex", "align-items": "center", gap: "12px", "flex-wrap": "wrap" }}>
        <button type="button" class="d-btn ghost" onClick={() => void copyDetails()}>
          {w.copyDetails}
        </button>
        <span class="d-tiny">{copied() ? w.copied : w.copyNote}</span>
      </div>
    </div>
  );
}
