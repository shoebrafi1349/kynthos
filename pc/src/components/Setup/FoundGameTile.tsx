import { createEffect, createSignal, Show, type JSX } from "solid-js";
import { Apollo, type CoverCandidate } from "../../api/apollo/api";
import type { FoundGame } from "../../api/setup/types";
import { tileInitial } from "../../helpers/artKey";
import { PlainWords } from "../../helpers/plainWords";
import { foundGameRequest } from "../../stores/setupLogic";
import "./artKey.css";

type AddState = "idle" | "adding" | "added" | "failed";

/**
 * One game of the Ready screen's "Your games" step: its own art (looked up lazily; a blank tile with
 * the game's first letter when there is none) and an Add button that adds it to the streaming host,
 * then says Added. `lookup` is read again when it changes (a new key was saved), and `onArt` reports
 * whether the tile ended up with a picture.
 */
export default function FoundGameTile(props: {
  game: FoundGame;
  lookup: () => (title: string) => Promise<CoverCandidate | null>;
  onArt?: (title: string, hasArt: boolean) => void;
}): JSX.Element {
  const w = PlainWords.ready;
  const [art, setArt] = createSignal<CoverCandidate | null>(null);
  const [artBroken, setArtBroken] = createSignal(false);
  const [state, setState] = createSignal<AddState>("idle");

  const [fresh, setFresh] = createSignal(false);

  createEffect(() => {
    const look = props.lookup();
    const title = props.game.title;
    void look(title).then((found) => {
      setFresh(art() === null && found !== null);
      setArtBroken(false);
      setArt(found);
      props.onArt?.(title, found !== null);
    });
  });

  async function add() {
    if (state() === "adding" || state() === "added") return;
    setState("adding");
    const r = await Apollo.addGame(foundGameRequest(props.game, art()?.url ?? null));
    setState(r.status === "ok" ? "added" : "failed");
  }

  const label = () => {
    const s = state();
    return s === "added" ? w.added : s === "adding" ? w.adding : s === "failed" ? PlainWords.generic.tryAgain : w.add;
  };

  return (
    <div class={`s-fc ${state() === "added" ? "done" : state() === "failed" ? "bad" : ""}`}>
      <div class="s-fart">
        <Show when={art() && !artBroken()} fallback={<span class="s-ini">{tileInitial(props.game.title)}</span>}>
          <img
            class={fresh() ? "fresh" : ""}
            src={art()!.thumb}
            alt=""
            loading="lazy"
            onError={() => setArtBroken(true)}
          />
        </Show>
      </div>
      <div class="s-ftitle" title={props.game.title}>
        {props.game.title}
      </div>
      <button
        class="s-fadd"
        disabled={state() === "adding" || state() === "added"}
        aria-live="polite"
        aria-label={`${label()}: ${props.game.title}`}
        title={state() === "failed" ? w.addFailed : undefined}
        onClick={() => void add()}
      >
        {label()}
      </button>
    </div>
  );
}
