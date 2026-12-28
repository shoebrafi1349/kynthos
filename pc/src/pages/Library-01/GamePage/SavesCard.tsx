import { createEffect, createSignal, For, on, onCleanup, Show } from "solid-js";
import { SavesApi, type SaveCopy, type SavesView } from "../../../api/saves";
import { Toggle } from "../../../components/Kynthos/Parts";
import { savedPlace, savedReason, savedSize, savedWhen, whyNotBringBack } from "../../../helpers/savesWords";
import type { Play } from "./usePlay";

/** The copy after closing is made about 5 seconds later (kynthos-launch keeper_page.rs). */
const AFTER_CLOSE_MS = [8000, 20_000];

/** "Saves" (round 124): copies around each play, copy now, and bring an older one back. */
export default function SavesCard(props: {
  play: Play;
  title: string;
  /** Lets the person pick the save folder; also switches the copies on. */
  chooseFolder: () => Promise<unknown>;
  /** The switch changed: the other cards show it too. */
  changed: () => void;
}) {
  const [view, setView] = createSignal<SavesView | null>(null);
  const [note, setNote] = createSignal("");
  const [undo, setUndo] = createSignal<{ file: string; when: string } | null>(null);
  const [asking, setAsking] = createSignal<SaveCopy | null>(null);
  const [busy, setBusy] = createSignal(false);
  let timers: number[] = [];
  onCleanup(() => timers.forEach(clearTimeout));

  const when = (copy: SaveCopy) => savedWhen(copy.at, new Date());

  /** Runs a change and shows the new state; false when it did not work (a message says why). */
  async function run(change: (key: string) => Promise<SavesView>): Promise<SavesView | null> {
    const key = props.play.gameKey();
    try {
      const next = await change(key);
      if (props.play.gameKey() !== key) return null;
      setView(next);
      return next;
    } catch (e) {
      props.play.fail(e);
      return null;
    }
  }

  // The play view is read again when a game starts or stops and when the folder or switch changes.
  createEffect(
    on([props.play.gameKey, props.play.view], ([key], prev) => {
      if (prev && prev[0] !== key) {
        setView(null);
        setUndo(null);
        setNote("");
      }
      const wasRunning = !!view()?.running;
      void run(SavesApi.view).then((next) => {
        if (!wasRunning || !next || next.running) return;
        timers.forEach(clearTimeout);
        timers = AFTER_CLOSE_MS.map((ms) => window.setTimeout(() => void run(SavesApi.view), ms));
      });
    }),
  );

  async function act(change: () => Promise<void>) {
    if (busy()) return;
    setBusy(true);
    await change();
    setBusy(false);
  }

  const switchTo = (to: boolean) =>
    act(async () => {
      if (to && !view()?.folder) {
        await props.chooseFolder();
      } else if (await run((k) => SavesApi.setOn(k, to))) {
        setNote(to ? "" : "Automatic copies are off. The copies you have are kept.");
      }
      props.changed();
    });

  const copyNow = () =>
    act(async () => {
      setNote("");
      if (await run(SavesApi.copyNow)) setNote("Copied just now.");
    });

  const bringBack = (file: string, said: string) =>
    act(async () => {
      setNote("");
      const next = await run((k) => SavesApi.bringBack(k, file));
      if (!next) return;
      if (undo()) {
        setUndo(null);
        setNote("Undone. Your previous save is back.");
      } else if (next.undo) {
        setUndo({ file: next.undo, when: said });
      } else {
        setNote(`Brought back: ${said}.`);
      }
    });

  function confirmed(copy: SaveCopy) {
    setAsking(null);
    // A new choice starts its own undo.
    setUndo(null);
    void bringBack(copy.file, when(copy));
  }

  return (
    <Show when={view()}>
      {(v) => (
        <section class="d-card gp-card gp-new" aria-label="Saves">
          <div class="gp-card-head">
            <h3>Saves</h3>
            <Toggle label="Copy saves before starting and after closing" on={v().on} onChange={(to) => void switchTo(to)} />
          </div>
          <p class="gp-lead">Copies the save folder before the game starts and after it closes.</p>
          <Show when={undo()}>
            {(u) => (
              <div class="gp-note" role="status">
                Brought back: {u().when}. Your previous save was copied first.
                <div class="gp-acts">
                  <button
                    type="button"
                    class="d-btn ghost"
                    disabled={busy() || v().running}
                    onClick={() => void bringBack(u().file, u().when)}
                  >
                    Undo
                  </button>
                </div>
              </div>
            )}
          </Show>
          <Show when={note()}>
            <div class="gp-note" role="status">
              {note()}
            </div>
          </Show>
          <Show when={!v().folder_found}>
            <div class="gp-note warn">
              <b>{v().folder ? "Save folder not found." : "No save folder yet."}</b>
              <br />
              {v().folder
                ? `It is not at ${v().folder} any more. If ${props.title} has never been played here, play it once first.`
                : `Show Kynthos where ${props.title} keeps its saves. It is often in Documents, Saved Games or AppData.`}
              <div class="gp-acts">
                <button type="button" class="d-btn primary" onClick={() => void act(async () => void (await props.chooseFolder()))}>
                  Choose folder
                </button>
              </div>
            </div>
          </Show>
          <Show when={v().running}>
            <div class="gp-note">{props.title} is running. Quit it first to copy a save or bring one back.</div>
          </Show>
          <Show when={v().server === "offline"}>
            <div class="gp-note">
              The home server is not reachable. New copies stay safe on this PC and go there later.
            </div>
          </Show>
          <Show when={v().cloud}>
            <div class="gp-note">
              Steam may keep cloud saves for this game too. If Steam asks which save to keep after you bring one back,
              choose the one on this PC.
            </div>
          </Show>
          <div class="gp-row">
            <div>
              Last copy
              <small>{v().copies[0] ? when(v().copies[0]) : "None yet"}</small>
            </div>
            <Show when={v().folder_found}>
              <button type="button" class="d-btn" disabled={busy() || v().running} onClick={() => void copyNow()}>
                {busy() ? "Working…" : "Copy now"}
              </button>
            </Show>
          </div>
          <div class="gp-row">
            <div>
              Where copies are kept
              <small>{v().server ? "This PC and your home server, the last 10" : "This PC, the last 10"}</small>
            </div>
          </div>
          <Show when={v().copies.length}>
            <div class="gp-sub">Saved copies</div>
            <For each={v().copies}>
              {(copy) => (
                <div class="gp-row">
                  <div>
                    {when(copy)}
                    <small>
                      {savedReason(copy)}, {savedSize(copy.bytes)}
                      {v().server ? `, ${savedPlace(copy)}` : ""}
                      {v().server && copy.waiting ? ", waiting for the server" : ""}
                    </small>
                  </div>
                  <button
                    type="button"
                    class="d-btn ghost"
                    aria-label={`Bring back the save from ${when(copy)}`}
                    title={whyNotBringBack(v(), copy) ?? ""}
                    disabled={busy() || !!whyNotBringBack(v(), copy)}
                    onClick={() => setAsking(copy)}
                  >
                    Bring back
                  </button>
                </div>
              )}
            </For>
          </Show>
          <Show when={asking()}>
            {(copy) => (
              <div class="gp-ask" onClick={(e) => e.target === e.currentTarget && setAsking(null)}>
                <div
                  role="dialog"
                  aria-modal="true"
                  aria-labelledby="gp-saves-ask"
                  tabIndex={-1}
                  ref={(el) => queueMicrotask(() => el.querySelector<HTMLButtonElement>("button")?.focus())}
                  onKeyDown={(e) => e.key === "Escape" && setAsking(null)}
                >
                  <h3 id="gp-saves-ask">Bring back this save?</h3>
                  <p>
                    Kynthos copies your present save first, then replaces it with the one from {when(copy())}. You can undo
                    it.
                  </p>
                  <div class="gp-acts">
                    <button type="button" class="d-btn ghost" onClick={() => setAsking(null)}>
                      Cancel
                    </button>
                    <button type="button" class="d-btn primary" onClick={() => confirmed(copy())}>
                      Bring this save back
                    </button>
                  </div>
                </div>
              </div>
            )}
          </Show>
        </section>
      )}
    </Show>
  );
}
