import { createSignal, onCleanup, onMount, Show, type JSX } from "solid-js";
import { open as openUrl } from "@tauri-apps/plugin-shell";
import { Apollo } from "../../api/apollo/api";
import { commands } from "../../bindings";
import { isKeyShaped, isWatching, KEY_PAGE_URL } from "../../helpers/artKey";
import { PlainWords } from "../../helpers/plainWords";
import "./artKey.css";

/**
 * The three steps that get a SteamGridDB key (round 95): 1 sign in, 2 copy the key, 3 come back.
 * While step 2 is open, and for at most five minutes after "Open SteamGridDB", the clipboard is
 * looked at once each time this window regains focus. The PC hands back only text that is exactly
 * a 32-letter-and-digit key, so nothing else that was copied ever reaches this page.
 */
export default function GameArtSteps(props: { onSaved: () => void }): JSX.Element {
  const w = PlainWords.gameArt;
  const [step, setStep] = createSignal(1);
  const [typed, setTyped] = createSignal("");
  const [msg, setMsg] = createSignal("");
  const [tone, setTone] = createSignal<"ok" | "bad" | "">("");
  const [busy, setBusy] = createSignal(false);
  const [saved, setSaved] = createSignal(false);
  const [openedAt, setOpenedAt] = createSignal<number | null>(null);
  const [stopped, setStopped] = createSignal(false);
  const [clipKey, setClipKey] = createSignal<string | null>(null);

  async function save(text: string) {
    if (busy()) return;
    const key = text.trim();
    setTyped(key);
    if (!key) {
      setTone("bad");
      return setMsg(w.pasteFirst);
    }
    setBusy(true);
    setTone("");
    setMsg(w.checking);
    const r = await Apollo.setSteamGridDbKey(key);
    setBusy(false);
    if (r.status === "error") {
      setTone("bad");
      return setMsg(r.error);
    }
    setSaved(true);
    setStopped(true);
    setClipKey(null);
    setTyped("");
    setStep(3);
    setTone("ok");
    setMsg(w.keyWorks);
    props.onSaved();
  }

  async function openSite() {
    try {
      await openUrl(KEY_PAGE_URL);
    } catch (e) {
      console.warn("Could not open SteamGridDB:", e);
    }
    setStep(2);
    setStopped(false);
    setOpenedAt(Date.now());
  }

  async function onFocus() {
    if (saved() || clipKey() || !isWatching(openedAt(), Date.now(), stopped())) return;
    const found = await commands.readClipboardKey().catch(() => null);
    // Checked again after the wait: the window may have timed out or been answered meanwhile.
    if (found && isKeyShaped(found) && isWatching(openedAt(), Date.now(), stopped())) setClipKey(found);
  }

  onMount(() => window.addEventListener("focus", onFocus));
  onCleanup(() => window.removeEventListener("focus", onFocus));

  function noClip() {
    setClipKey(null);
    setStopped(true);
  }

  return (
    <>
      <div class="ak-how">
        <div class={`ak-step ${step() > 1 ? "done" : ""}`}>
          <span class="ak-n">{step() > 1 ? "✓" : "1"}</span>
          <b>{w.step1Title}</b>
          <small>{w.step1Body}</small>
          <button class="d-btn" onClick={() => void openSite()}>
            {w.step1Button}
          </button>
        </div>
        <div class={`ak-step ${step() > 2 ? "done" : ""}`}>
          <span class="ak-n">{step() > 2 ? "✓" : "2"}</span>
          <b>{w.step2Title}</b>
          <small>{w.step2Body}</small>
        </div>
        <div class={`ak-step ${saved() ? "done" : ""}`}>
          <span class="ak-n">{saved() ? "✓" : "3"}</span>
          <b>{w.step3Title}</b>
          <small>{w.step3Body}</small>
          <div class="ak-paste">
            <input
              class={tone() === "bad" ? "bad" : ""}
              placeholder={w.pastePlaceholder}
              aria-label={w.pasteLabel}
              value={typed()}
              autocomplete="off"
              spellcheck={false}
              onInput={(e) => setTyped(e.currentTarget.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter") {
                  e.preventDefault();
                  void save(typed());
                }
              }}
            />
            <button class="d-btn" disabled={busy()} onClick={() => void save(typed())}>
              {w.use}
            </button>
          </div>
          <div class={`ak-msg ${tone()}`} role="status" aria-live="polite">
            {msg()}
          </div>
        </div>
      </div>
      <Show when={clipKey() && !saved()}>
        <div class="ak-clip">
          <span>
            <b>{w.clipFound}</b> {w.clipAsk}
          </span>
          <button class="d-btn primary" disabled={busy()} onClick={() => void save(clipKey() ?? "")}>
            {w.clipUse}
          </button>
          <button class="d-btn ghost" onClick={noClip}>
            {w.clipNo}
          </button>
        </div>
      </Show>
    </>
  );
}
