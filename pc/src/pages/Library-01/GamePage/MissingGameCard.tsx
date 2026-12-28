import { createSignal, Show } from "solid-js";
import { useToast } from "solid-notifications";
import { Discovery } from "../../../api/discovery/api";
import { escapeHtml } from "../../../helpers/html";
import createBasicChoicePopup from "../../../Pop-Ups/Basic-Choice-PopUp/Basic-Choice-PopUp";
import { AppsStore } from "../../../stores/apps";
import { KynthosStore, type LibGame } from "../../../stores/kynthos";
import { StreamingStore } from "../../../stores/streaming";
import "../../../styles/discovery.css";

/** Card shown on a missing game's page: Reinstall, Keep in library, or Remove from Kynthos. */
export default function MissingGameCard(props: {
  game: LibGame;
  onKept: () => void;
  onRemoved: () => void;
}) {
  const { notify } = useToast();
  const [busy, setBusy] = createSignal<"reinstall" | "keep" | "remove" | null>(null);
  const [note, setNote] = createSignal<string | null>(null);
  const [errorMsg, setErrorMsg] = createSignal<string | null>(null);

  async function reinstall() {
    setBusy("reinstall");
    setErrorMsg(null);
    const res = await Discovery.reinstallMissing(props.game.key);
    setBusy(null);
    if (res.status === "error") {
      const msg = res.error.message || "Could not open the store installer.";
      setErrorMsg(msg);
      notify(msg, { type: "error" });
      return;
    }
    const msg = res.data || "Opening install on this PC.";
    setNote(msg);
    notify(msg, { type: "info" });
  }

  async function keepInLibrary() {
    setBusy("keep");
    setErrorMsg(null);
    const res = await Discovery.keepMissing(props.game.key);
    setBusy(null);
    if (res.status === "error") {
      const msg = res.error.message || "Could not save your choice.";
      setErrorMsg(msg);
      notify(msg, { type: "error" });
      return;
    }
    props.onKept();
    void StreamingStore.refresh();
  }

  function removeFromKynthos() {
    createBasicChoicePopup({
      action: async () => {
        setBusy("remove");
        setErrorMsg(null);
        const res = await Discovery.removeMissing(props.game.key);
        setBusy(null);
        if (res.status === "error") {
          const msg = res.error.message || "Could not remove this game.";
          setErrorMsg(msg);
          notify(msg, { type: "error" });
          return;
        }
        notify(`${props.game.title} removed from Kynthos`, { type: "success" });
        await Promise.all([
          StreamingStore.refresh(),
          AppsStore.refresh(),
          KynthosStore.refreshDownloaded(),
        ]);
        props.onRemoved();
      },
      cancelLabel: "Keep it",
      confirmLabel: "Remove",
      infoMessage: `Remove <strong>${escapeHtml(props.game.title)}</strong> from Kynthos? Your play history is kept.`,
      infoTitle: "Remove from Kynthos?",
    });
  }

  return (
    <section class="d-card gp-card mg-card" aria-label="Not on this PC">
      <div class="mg-head">
        <h3>Not on this PC</h3>
        <span class="d-chip warn">Not on this PC</span>
      </div>

      <div class="d-small">
        Kynthos could not find the game files on this PC. You can reinstall it, keep it greyed out in your library, or remove it from Kynthos.
      </div>

      <Show when={note()}>
        {(msg) => (
          <div class="mg-note" role="status">
            {msg()}
          </div>
        )}
      </Show>

      <Show when={errorMsg()}>
        {(msg) => (
          <div class="mg-err" role="alert">
            {msg()}
          </div>
        )}
      </Show>

      <div class="mg-acts">
        <Show when={props.game.can_reinstall}>
          <button
            type="button"
            class="d-btn primary sm"
            disabled={busy() !== null}
            onClick={() => void reinstall()}
          >
            {busy() === "reinstall" ? "Opening..." : "Reinstall"}
          </button>
        </Show>

        <button
          type="button"
          class="d-btn sm"
          disabled={busy() !== null}
          onClick={() => void keepInLibrary()}
        >
          {busy() === "keep" ? "Saving..." : "Keep in library"}
        </button>

        <button
          type="button"
          class="d-btn danger sm"
          disabled={busy() !== null}
          onClick={removeFromKynthos}
        >
          Remove from Kynthos
        </button>
      </div>
    </section>
  );
}
