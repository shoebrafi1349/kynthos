import { save } from "@tauri-apps/plugin-dialog";
import { Check } from "lucide-solid";
import { createEffect, createMemo, createSignal, For, onCleanup, Show, type JSX } from "solid-js";
import { commands, type ProblemReport, type ReportParts, type ReportSpan } from "../../../bindings";
import { Toggle } from "../../../components/Kynthos/Parts";
import { copyText } from "../../../helpers/clipboard";
import { PlainWords } from "../../../helpers/plainWords";

interface PreviewSegment {
  marked: boolean;
  text: string;
}

const PART_KEYS: (keyof ReportParts)[] = ["versions", "hardware", "recentLog", "healthCheck"];

/** Splits plain report text into alternating raw and replaced segments using UTF-16 spans. */
function buildPreviewSegments(text: string, spans: ReportSpan[]): PreviewSegment[] {
  if (text.length === 0) return [];
  if (spans.length === 0) return [{ marked: false, text }];

  const ordered = [...spans]
    .filter((s) => s.end > s.start && s.start >= 0 && s.end <= text.length)
    .sort((a, b) => a.start - b.start || a.end - b.end);

  const segments: PreviewSegment[] = [];
  let cursor = 0;
  for (const span of ordered) {
    if (span.start < cursor) continue;
    if (span.start > cursor) {
      segments.push({ marked: false, text: text.slice(cursor, span.start) });
    }
    segments.push({ marked: true, text: text.slice(span.start, span.end) });
    cursor = span.end;
  }
  if (cursor < text.length) {
    segments.push({ marked: false, text: text.slice(cursor) });
  }
  return segments;
}

/** Settings > Help > Report a problem drawer body. Kynthos never sends the report anywhere. */
export default function ReportProblem(): JSX.Element {
  const w = PlainWords.report;

  const [reason, setReason] = createSignal<string>(w.reasons[0]?.id ?? "cantConnect");
  const [note, setNote] = createSignal<string>("");
  const [parts, setParts] = createSignal<ReportParts>({
    hardware: true,
    healthCheck: true,
    recentLog: true,
    versions: true,
  });
  const [showHidden, setShowHidden] = createSignal<boolean>(false);
  const [report, setReport] = createSignal<ProblemReport | null>(null);
  const [loading, setLoading] = createSignal<boolean>(true);
  const [loadError, setLoadError] = createSignal<string | null>(null);
  const [saving, setSaving] = createSignal<boolean>(false);
  const [actionNote, setActionNote] = createSignal<{ err: boolean; text: string } | null>(null);

  let mounted = true;
  let requestSeq = 0;
  let debounceTimer: number | undefined;
  let prevNote = note();
  let firstLoad = true;

  onCleanup(() => {
    mounted = false;
    if (debounceTimer !== undefined) {
      window.clearTimeout(debounceTimer);
      debounceTimer = undefined;
    }
  });

  createEffect(() => {
    const currentReason = reason();
    const currentNote = note();
    const currentParts = parts();

    const seq = ++requestSeq;
    const noteChangedOnly = !firstLoad && currentNote !== prevNote;
    prevNote = currentNote;
    firstLoad = false;

    setActionNote(null);

    if (debounceTimer !== undefined) {
      window.clearTimeout(debounceTimer);
      debounceTimer = undefined;
    }

    const fetchReport = async () => {
      setLoading(true);
      setLoadError(null);
      try {
        const res = await commands.problemReport(currentReason, currentNote, currentParts);
        if (!mounted || seq !== requestSeq) return;
        if (res.status === "ok") {
          setReport(res.data);
        } else {
          setLoadError(res.error || w.loadError);
        }
      } catch (err) {
        if (!mounted || seq !== requestSeq) return;
        setLoadError(err instanceof Error ? err.message : w.loadError);
      } finally {
        if (mounted && seq === requestSeq) {
          setLoading(false);
        }
      }
    };

    if (noteChangedOnly) {
      debounceTimer = window.setTimeout(() => {
        debounceTimer = undefined;
        void fetchReport();
      }, 250);
    } else {
      void fetchReport();
    }
  });

  const segments = createMemo<PreviewSegment[]>(() => {
    const current = report();
    if (!current) return [];
    return buildPreviewSegments(current.text, current.spans);
  });

  async function handleCopy(): Promise<void> {
    let text = report()?.text ?? "";
    if (!text || loading() || debounceTimer !== undefined) {
      const res = await commands.problemReport(reason(), note(), parts());
      if (!mounted) return;
      if (res.status === "ok") {
        setReport(res.data);
        text = res.data.text;
      } else {
        setActionNote({ err: true, text: res.error || w.copyFailed });
        return;
      }
    }
    const ok = await copyText(text);
    if (!mounted) return;
    setActionNote(ok ? { err: false, text: w.copied } : { err: true, text: w.copyFailed });
  }

  async function handleSave(): Promise<void> {
    if (saving()) return;
    setSaving(true);
    setActionNote(null);
    try {
      const chosen = await save({
        defaultPath: w.saveDefaultName,
        filters: [{ extensions: ["txt"], name: w.saveDialogFilter }],
        title: w.saveDialogTitle,
      });
      if (!mounted || !chosen) return;
      const res = await commands.saveProblemReport(chosen);
      if (!mounted) return;
      if (res.status === "ok") {
        setActionNote({ err: false, text: w.saveSuccess });
      } else {
        setActionNote({ err: true, text: res.error || w.saveError });
      }
    } catch (err) {
      if (!mounted) return;
      setActionNote({ err: true, text: err instanceof Error ? err.message : w.saveError });
    } finally {
      if (mounted) setSaving(false);
    }
  }

  return (
    <div class="rp-root">
      <p class="d-small rp-lead">{w.lead}</p>

      <div class="rp-grid">
        <div class="rp-col">
          <div class="sp-card rp-card">
            <div class="sp-card-title">
              <h3>{w.stepOneTitle}</h3>
            </div>
            <div class="rp-picklist" role="radiogroup" aria-label={w.stepOneTitle}>
              <For each={w.reasons}>
                {(item) => {
                  const active = () => reason() === item.id;
                  return (
                    <button
                      type="button"
                      role="radio"
                      aria-checked={active()}
                      class="rp-pickrow"
                      classList={{ active: active() }}
                      onClick={() => setReason(item.id)}
                    >
                      <span class="rp-pickmark" aria-hidden="true">
                        <Show when={active()}>
                          <Check size={13} strokeWidth={2.5} />
                        </Show>
                      </span>
                      <span class="rp-pickcopy">
                        <span class="rp-picklabel">{item.label}</span>
                        <span class="rp-picksub">{item.sub}</span>
                      </span>
                    </button>
                  );
                }}
              </For>
            </div>

            <label class="rp-note-label" for="rp-note-input">
              {w.noteLabel}
            </label>
            <textarea
              id="rp-note-input"
              class="rp-textarea"
              placeholder={w.notePlaceholder}
              rows={3}
              value={note()}
              onInput={(e) => setNote(e.currentTarget.value)}
            />
          </div>

          <div class="sp-card rp-card">
            <div class="sp-card-title">
              <h3>{w.stepTwoTitle}</h3>
            </div>
            <div class="rp-switches">
              <For each={PART_KEYS}>
                {(key) => {
                  const info = w.parts[key];
                  return (
                    <div class="rp-switch-row">
                      <div class="rp-switch-copy">
                        <div class="rp-switch-label">{info.label}</div>
                        <div class="d-tiny">{info.sub}</div>
                      </div>
                      <Toggle
                        label={info.label}
                        on={parts()[key]}
                        onChange={(next) => setParts((prev) => ({ ...prev, [key]: next }))}
                      />
                    </div>
                  );
                }}
              </For>
            </div>

            <div class="rp-hidden-wrap">
              <button
                type="button"
                class="d-link rp-hidden-toggle"
                aria-expanded={showHidden()}
                onClick={() => setShowHidden((v) => !v)}
              >
                {showHidden() ? w.hideHidden : w.showHidden}
              </button>
              <Show when={showHidden()}>
                <ul class="rp-kinds">
                  <For each={w.redactedKinds}>{(kind) => <li>{kind}</li>}</For>
                </ul>
              </Show>
            </div>
          </div>
        </div>

        <div class="rp-col">
          <div class="sp-card rp-card rp-preview-card">
            <div class="sp-card-title rp-preview-head">
              <h3>{w.previewTitle}</h3>
              <Show when={loading()}>
                <span class="d-tiny">{w.loading}</span>
              </Show>
            </div>
            <p class="d-tiny rp-preview-hint">{w.previewHint}</p>

            <Show when={report()?.logWithheld}>
              <div class="rp-notice">{w.logWithheldNote}</div>
            </Show>

            <Show when={loadError()}>
              {(errMsg) => <div class="rp-status-err">{errMsg()}</div>}
            </Show>

            <pre class="rp-preview">
              <For each={segments()}>
                {(seg) =>
                  seg.marked ? <span class="rp-mark">{seg.text}</span> : seg.text
                }
              </For>
            </pre>
          </div>

          <div class="sp-card rp-card">
            <div class="sp-card-title">
              <h3>{w.stepThreeTitle}</h3>
            </div>
            <p class="d-tiny rp-step-sub">{w.stepThreeSub}</p>
            <div class="rp-actions">
              <button
                type="button"
                class="d-btn primary"
                disabled={saving()}
                onClick={() => void handleCopy()}
              >
                {w.copyBtn}
              </button>
              <button
                type="button"
                class="d-btn ghost"
                disabled={saving() || loading()}
                onClick={() => void handleSave()}
              >
                {saving() ? w.saveProgress : w.saveBtn}
              </button>
            </div>
            <Show when={actionNote()}>
              {(status) => (
                <div class={status().err ? "rp-status-err" : "rp-status-ok"}>
                  {status().text}
                </div>
              )}
            </Show>
          </div>
        </div>
      </div>
    </div>
  );
}
