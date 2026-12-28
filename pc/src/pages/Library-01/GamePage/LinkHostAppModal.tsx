import { createMemo, createSignal, For, Show } from "solid-js";
import { Portal } from "solid-js/web";
import { X } from "lucide-solid";
import type { AppRow } from "../../../bindings";
import { useDialogKeys } from "../../../components/Kynthos/Parts";
import type { HostAppMatch } from "../../../api/about/api";
import "../../../styles/kynthos-picker.css";

type Choice = { id: string; name: string; note: string; good: boolean; best: boolean; system: boolean };

/** Choose another host app (round-11-pc-about-host.html, 3b): matches first, then every host app. */
export default function LinkHostAppModal(props: {
  title: string;
  host: string;
  matches: HostAppMatch[];
  apps: AppRow[];
  close: () => void;
  link: (appId: string) => Promise<void>;
}) {
  const choices = createMemo<Choice[]>(() => {
    const found = new Set(props.matches.map((m) => m.id));
    const first = props.matches.map((m, i) => ({
      best: i === 0 && m.sameProgram,
      good: m.sameProgram,
      id: m.id,
      name: m.name,
      note: m.reason || (m.sameProgram ? "same program" : "similar name"),
      system: false,
    }));
    const rest = props.apps
      .filter((a) => !found.has(a.uuid))
      .map((a) => ({
        best: false,
        good: false,
        id: a.uuid,
        name: a.desktop?.display_name ?? a.name,
        note: a.kind === "game" ? "different program" : "system app, not a game",
        system: a.kind !== "game",
      }));
    return [...first, ...rest];
  });
  const [picked, setPicked] = createSignal<string | null>(null);
  const [busy, setBusy] = createSignal(false);
  const chosen = () => picked() ?? choices()[0]?.id ?? null;

  async function submit() {
    const id = chosen();
    if (!id) return;
    setBusy(true);
    await props.link(id);
    setBusy(false);
  }

  const focusBox = useDialogKeys(() => props.close());

  return (
    <Portal>
      <div class="d-scrim" onMouseDown={(e) => e.target === e.currentTarget && props.close()}>
        <div
          class="d-modal"
          style={{ outline: "none", width: "min(560px, 100%)" }}
          role="dialog"
          aria-modal="true"
          aria-label={`Link ${props.title} to a host app`}
          tabindex="-1"
          ref={focusBox}
        >
          <div class="d-row d-between">
            <h2>Link "{props.title}" to a host app</h2>
            <button class="d-btn sm ghost" aria-label="Close" onClick={props.close}>
              <X size={14} />
            </button>
          </div>
          <div class="d-note">Pick the {props.host} app that starts this game. Matches by program or name come first.</div>
          <div class="d-modal-body">
            <Show when={choices().length} fallback={<div class="d-note">The host has no apps to link to.</div>}>
              <For each={choices()}>
                {(c) => (
                  <button
                    class="d-card d-row"
                    style={{
                      "border-color": chosen() === c.id ? "var(--d-neon)" : undefined,
                      cursor: "pointer",
                      "text-align": "left",
                    }}
                    aria-pressed={chosen() === c.id}
                    onClick={() => setPicked(c.id)}
                  >
                    <span class="d-grow">
                      <div class="d-small">{c.name}</div>
                      <div class="d-tiny" style={{ color: c.good ? "var(--d-ok)" : undefined }}>
                        {c.good ? `✓ ${c.note}` : c.note}
                      </div>
                    </span>
                    <Show when={c.best}>
                      <span class="d-chip ok">best match</span>
                    </Show>
                  </button>
                )}
              </For>
            </Show>
          </div>
          <div class="d-modal-foot">
            <button class="d-btn ghost" onClick={props.close}>
              Cancel
            </button>
            <button class="d-btn primary grow" disabled={!chosen() || busy()} onClick={() => void submit()}>
              {busy() ? "Linking..." : `Link "${props.title}"`}
            </button>
          </div>
        </div>
      </div>
    </Portal>
  );
}
