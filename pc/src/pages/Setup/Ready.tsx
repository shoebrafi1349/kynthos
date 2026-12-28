import { openAddGame } from "../../components/AddGame/openAddGame";
import { createMemo, createSignal, For, onMount, Show, type JSX } from "solid-js";
import { useNavigate } from "@solidjs/router";
import { useToast } from "solid-notifications";
import { Apollo } from "../../api/apollo/api";
import { Setup } from "../../api/setup/api";
import type { FoundGame } from "../../api/setup/types";
import FoundGameTile from "../../components/Setup/FoundGameTile";
import GameArtSteps from "../../components/Setup/GameArtSteps";
import Wiz, { Spacer } from "../../components/Setup/Wiz";
import { missingCount } from "../../helpers/artKey";
import { makeArtLookup } from "../../helpers/artLookup";
import { PlainWords } from "../../helpers/plainWords";
import { SetupStore } from "../../stores/setup";
import { setActiveDrawer } from "../Settings-01/Groups/SettingsDrawers";

/** A cover lookup: Steam's own picture with no key, SteamGridDB with one. One request at a time per queue. */
const makeLookup = () =>
  makeArtLookup(async (title) => {
    const r = await Apollo.searchCovers(title);
    return r.status === "ok" ? (r.data[0] ?? null) : null;
  });

/**
 * Screen 5, "Your games" (round-16-audit-fixes.html, 1d): games Kynthos found on this PC that the
 * streaming host does not run yet, each with its own art and an Add button. Nothing here is required.
 */
export default function Ready(): JSX.Element {
  const w = PlainWords.ready;
  const a = PlainWords.gameArt;
  const navigate = useNavigate();
  const { notify } = useToast();
  const [games, setGames] = createSignal<FoundGame[] | null>(null);
  const hasGames = () => (games()?.length ?? 0) > 0;
  const [lookup, setLookup] = createSignal(makeLookup());
  const [artState, setArtState] = createSignal<Record<string, "has" | "none">>({});
  const [keySaved, setKeySaved] = createSignal(false);
  const [showSteps, setShowSteps] = createSignal(false);
  const [hidden, setHidden] = createSignal(false);
  const [shownCount, setShownCount] = createSignal(0);

  onMount(async () => {
    const r = await Setup.foundGames();
    setGames(r.status === "ok" ? r.data : []);
    setKeySaved(await Apollo.steamGridDbKeySaved());
  });

  /** How many found games still have no picture; null until every game was looked up. */
  const missing = createMemo(() => {
    const titles = new Set((games() ?? []).map((g) => g.title));
    return missingCount(artState(), titles.size);
  });

  function onArt(title: string, hasArt: boolean) {
    setArtState((s) => ({ ...s, [title]: hasArt ? "has" : "none" }));
    const m = missing();
    if (m !== null && !keySaved() && m > 0) setShownCount(m);
  }

  /** A key was saved: every tile asks again, now with SteamGridDB. */
  function onKeySaved() {
    setKeySaved(true);
    setArtState({});
    setLookup(() => makeLookup());
  }

  type Card = "none" | "ask" | "steps" | "done" | "left";
  const card = (): Card => {
    if (hidden() || !hasGames()) return "none";
    const m = missing();
    if (keySaved()) {
      if (m === null) return showSteps() ? "steps" : "none";
      return m === 0 ? "done" : "left";
    }
    if (m === null || m === 0) return "none";
    return showSteps() ? "steps" : "ask";
  };

  /** Closes the assistant first, then opens the page that adds a game from a file. */
  async function openAnd(path: string) {
    await SetupStore.finish();
    navigate(path);
  }

  return (
    <Wiz
      step={4}
      title={w.title}
      sub={hasGames() || games() === null ? w.sub : w.foundNone}
      practice={SetupStore.isPractice()}
      footer={
        <>
          <span class="d-tiny">
            {PlainWords.help.footerLead}
            <a
              href="/settings"
              style={{ color: "var(--d-neon)" }}
              onClick={(e) => {
                e.preventDefault();
                void openAnd("/settings").then(() => setActiveDrawer("help"));
              }}
            >
              {PlainWords.help.footerLink}
            </a>
            {PlainWords.help.footerTail}
          </span>
          <Spacer />
          <button class="d-btn ghost big" onClick={() => void openAnd("/").then(() => openAddGame())}>
            {w.chooseFileInstead}
          </button>
          <button class="d-btn primary big" onClick={() => SetupStore.setView("done")}>
            {w.continue}
          </button>
        </>
      }
    >
      <Show when={games() === null}>
        <div class="d-tiny">{w.looking}</div>
      </Show>
      <Show when={hasGames()}>
        <div class="s-found">
          <For each={games() ?? []}>{(g) => <FoundGameTile game={g} lookup={lookup} onArt={onArt} />}</For>
        </div>
        <Show when={card() !== "none"}>
          <div class="ak-card">
            <Show when={card() === "done"}>
              <h4>✓ {a.allDoneTitle}</h4>
              <p>{a.allDoneBody}</p>
            </Show>
            <Show when={card() === "left"}>
              <p>{a.noPicturesFound(missing() ?? 0)}</p>
            </Show>
            <Show when={card() === "ask" || card() === "steps"}>
              <h4>
                {a.missingTitle(shownCount())}
                <span class="ak-minis" aria-hidden="true">
                  <For each={Array.from({ length: Math.min(shownCount(), 6) })}>{() => <i />}</For>
                </span>
              </h4>
              <p>{a.missingBody}</p>
            </Show>
            <Show when={card() === "ask"}>
              <div class="ak-actions">
                <button class="d-btn primary" onClick={() => setShowSteps(true)}>
                  {a.getPictures}
                </button>
                <button
                  class="d-btn ghost"
                  onClick={() => {
                    setHidden(true);
                    notify(a.laterToast, { type: "info" });
                  }}
                >
                  {a.notNow}
                </button>
              </div>
            </Show>
            <Show when={card() === "steps"}>
              <GameArtSteps onSaved={onKeySaved} />
            </Show>
          </div>
        </Show>
      </Show>
    </Wiz>
  );
}
