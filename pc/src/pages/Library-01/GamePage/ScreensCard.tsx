import { createSignal, For, onCleanup, Show } from "solid-js";
import { open as openDialog } from "@tauri-apps/plugin-dialog";
import { PlayApi, SCREEN_NAMES, type PlayView, type Screen } from "../../../api/play";
import { Toggle } from "../../../components/Kynthos/Parts";
import { answerPlayQuestion } from "../../../stores/play";
import type { Play } from "./usePlay";

/** How long the small message (and its Undo) stays. */
const NOTE_MS = 6000;

/** "Settings for each screen": the settings file and one saved copy for the TV, the phone and the desk. */
export default function ScreensCard(props: { play: Play }) {
  const [note, setNote] = createSignal<{ text: string; undo: boolean } | null>(null);
  let timer: number | undefined;
  onCleanup(() => clearTimeout(timer));

  function say(text: string, undo = false) {
    clearTimeout(timer);
    setNote({ text, undo });
    timer = window.setTimeout(() => setNote(null), NOTE_MS);
  }

  async function choose() {
    const picked = await openDialog({ multiple: false, title: "Choose the game's settings file" });
    if (typeof picked !== "string") return;
    if (await props.play.run((k) => PlayApi.chooseFile(k, picked))) say("Kynthos will use that file.");
  }

  async function save(screen: Screen, replacing: boolean) {
    const name = SCREEN_NAMES[screen];
    if (await props.play.run((k) => PlayApi.saveCopy(k, screen))) {
      say(replacing ? `The ${name} copy was replaced.` : `Today's settings are now the ${name} copy.`, replacing);
    }
  }

  async function forget(screen: Screen) {
    if (await props.play.run((k) => PlayApi.forgetCopy(k, screen))) {
      say(`The ${SCREEN_NAMES[screen]} copy is removed. The game's own file is not touched.`, true);
    }
  }

  async function use(screen: Screen) {
    if (await props.play.run((k) => PlayApi.useCopy(k, screen))) {
      say(`The ${SCREEN_NAMES[screen]} copy is now the game's settings.`);
    }
  }

  async function undo() {
    setNote(null);
    if (await props.play.run(PlayApi.undoCopy)) say("Undone.");
  }

  const fileName = (path: string) => path.split(/[/\\]/).pop() ?? path;

  return (
    <Show when={props.play.view()}>
      {(v) => (
        <section class="d-card gp-card gp-new" aria-label="Settings for each screen">
          <div class="gp-card-head">
            <h3>Settings for each screen</h3>
          </div>
          <p class="gp-lead">
            Set the game up while you play on a screen, then save it. Kynthos keeps a copy for each screen.
          </p>
          <Show
            when={!v().missing}
            fallback={
              <div class="gp-note warn">
                <b>Settings file not found.</b>
                <br />
                This is the file where the game remembers its picture and control choices. It is often in Documents or
                in the game's own folder. Tip: change one option in the game, then pick the file with the newest date.
                <div class="gp-acts">
                  <button type="button" class="d-btn primary" onClick={() => void choose()}>
                    Choose file
                  </button>
                </div>
              </div>
            }
          >
            <div class="gp-row">
              <div title={v().file ?? ""}>
                Settings file
                <small>
                  {fileName(v().file ?? "")}, {v().chosen ? "chosen by you" : "found automatically"}
                </small>
              </div>
              <button type="button" class="d-btn ghost" onClick={() => void choose()}>
                Change
              </button>
            </div>
            <Show when={v().running}>
              <div class="gp-note" id="gp-why">
                The game is running, so settings cannot be swapped now. Quit it to use another copy. Saving still works.
              </div>
            </Show>
            <Show when={v().ask}>
              {(screen) => <Question view={v()} screen={screen()} play={props.play} />}
            </Show>
            <Show when={v().changed_by_update}>
              <div class="gp-note warn">
                <b>A game update changed this file.</b>
                <br />
                Your saved copies are from before the update. Kynthos has not replaced the new file.
                <div class="gp-acts">
                  <button
                    type="button"
                    class="d-btn primary"
                    onClick={() => void props.play.run((k) => PlayApi.afterUpdate(k, true))}
                  >
                    Use the new one
                  </button>
                  <button
                    type="button"
                    class="d-btn ghost"
                    onClick={() => void props.play.run((k) => PlayApi.afterUpdate(k, false))}
                  >
                    Put mine back
                  </button>
                </div>
              </div>
            </Show>
            <Show when={v().cloud}>
              <div class="gp-note">
                Some stores also sync this file between computers. If the store asks which copy to keep, choose the one
                on this PC.
              </div>
            </Show>
            <For each={v().copies}>
              {(c) => {
                const name = SCREEN_NAMES[c.screen];
                return (
                  <div class="gp-row">
                    <div>
                      {name}
                      <small>
                        {c.saved ? (c.old ? `Saved ${c.saved}, before the update` : `Saved ${c.saved}`) : "Not saved yet"}
                      </small>
                    </div>
                    <div class="gp-acts tight">
                      <Show
                        when={c.saved}
                        fallback={
                          <button type="button" class="d-btn ghost" onClick={() => void save(c.screen, false)}>
                            Save as {name}
                          </button>
                        }
                      >
                        <button
                          type="button"
                          class="d-btn ghost"
                          aria-label={`Replace the ${name} copy`}
                          onClick={() => void save(c.screen, true)}
                        >
                          Replace
                        </button>
                        <button
                          type="button"
                          class="d-btn ghost"
                          aria-label={`Use the ${name} copy now`}
                          aria-describedby={v().running ? "gp-why" : undefined}
                          disabled={v().running}
                          onClick={() => void use(c.screen)}
                        >
                          Use now
                        </button>
                        <button
                          type="button"
                          class="d-btn ghost"
                          aria-label={`Forget the ${name} copy`}
                          onClick={() => void forget(c.screen)}
                        >
                          Forget
                        </button>
                      </Show>
                    </div>
                  </div>
                );
              }}
            </For>
            <div class="gp-row">
              <div>
                Put these back before each launch
                <small>
                  {v().copies.some((c) => c.saved)
                    ? "Kynthos picks the copy for the screen you will play on"
                    : "Save at least one screen first"}
                </small>
              </div>
              <Toggle
                label="Put these back before each launch"
                on={v().put_back && v().copies.some((c) => c.saved)}
                disabled={!v().copies.some((c) => c.saved)}
                onChange={(on) => void props.play.run((k) => PlayApi.setPutBack(k, on))}
              />
            </div>
          </Show>
          <Show when={note()}>
            {(n) => (
              <div class="gp-toast" role="status">
                <span>{n().text}</span>
                <Show when={n().undo}>
                  <button type="button" class="d-btn sm" onClick={() => void undo()}>
                    Undo
                  </button>
                </Show>
              </div>
            )}
          </Show>
        </section>
      )}
    </Show>
  );
}

function Question(props: { view: PlayView; screen: Screen; play: Play }) {
  const name = () => SCREEN_NAMES[props.screen];
  const answer = (keep: boolean) => void answerPlayQuestion(props.view.game_id, keep).catch(props.play.fail);
  return (
    <div class="gp-note">
      <b>Keep your changes for {name()}?</b>
      <br />
      The settings changed while you played on the {name()}.
      <div class="gp-acts">
        <button type="button" class="d-btn primary" onClick={() => answer(true)}>
          Keep
        </button>
        <button type="button" class="d-btn ghost" disabled={props.view.running} onClick={() => answer(false)}>
          Undo
        </button>
      </div>
    </div>
  );
}
