import { createEffect, createSignal, on, Show, type JSX } from "solid-js";
import { useToast } from "solid-notifications";
import { Apollo } from "../../../api/apollo/api";
import { PlainWords } from "../../../helpers/plainWords";
import { activeDrawer } from "./SettingsDrawers";

/** Settings > Game art (round 95): Steam art is automatic; other games need a free SteamGridDB key. */
export default function GameArtCard(props: { onOpenDrawer: (drawer: "art") => void }): JSX.Element {
  const w = PlainWords.gameArt;
  const { notify } = useToast();
  const [keySaved, setKeySaved] = createSignal<boolean | null>(null);
  const [busy, setBusy] = createSignal(false);

  async function refresh() {
    setKeySaved(await Apollo.steamGridDbKeySaved());
  }

  // On open, and again whenever a drawer closes (the key may have just been saved in it).
  createEffect(on(activeDrawer, () => void refresh()));

  async function checkKey() {
    setBusy(true);
    const r = await Apollo.checkSteamGridDbKey();
    setBusy(false);
    if (r.status === "error") return notify(r.error, { type: "error" });
    notify(w.keyChecked, { type: "success" });
  }

  async function removeKey() {
    setBusy(true);
    const r = await Apollo.removeSteamGridDbKey();
    setBusy(false);
    if (r.status === "error") return notify(r.error, { type: "error" });
    notify(w.keyRemoved, { type: "success" });
    await refresh();
  }

  return (
    <div class="sp-card">
      <div class="sp-card-title">
        <h3>{w.settingsTitle}</h3>
      </div>

      <div class="sp-row">
        <div>
          {w.steamTitle}
          <small>{w.steamHint}</small>
        </div>
        <span class="sp-v">{w.steamOn}</span>
      </div>

      <div class="sp-row">
        <div>
          {w.otherTitle}
          <small>{keySaved() ? w.otherHintSaved : w.otherHintNoKey}</small>
        </div>
        <Show
          when={keySaved()}
          fallback={
            <button class="d-btn sm" disabled={keySaved() === null} onClick={() => props.onOpenDrawer("art")}>
              {w.getPictures}
            </button>
          }
        >
          <button class="d-btn sm" disabled={busy()} onClick={() => void checkKey()}>
            {busy() ? w.checking : w.checkKey}
          </button>
          <button class="d-btn sm ghost" disabled={busy()} onClick={() => void removeKey()}>
            {w.remove}
          </button>
        </Show>
      </div>

      <div class="sp-row">
        <div>
          {w.pickTitle}
          <small>{w.pickHint}</small>
        </div>
      </div>
    </div>
  );
}
