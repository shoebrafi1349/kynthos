import { createEffect, createSignal, on } from "solid-js";
import { useToast } from "solid-notifications";
import { PlayApi, type PlayView } from "../../../api/play";
import { playChanged } from "../../../stores/play";

/** The state behind the two cards, re-read whenever `watch` changes. */
export function createPlay(gameKey: () => string, watch: () => unknown) {
  const { notify } = useToast();
  const [view, setView] = createSignal<PlayView | null>(null);

  const fail = (e: unknown) => notify(String(e), { type: "error" });

  /** Runs a change and shows the new state. Answers false when it did not work (a toast says why). */
  async function run(change: (key: string) => Promise<PlayView>): Promise<boolean> {
    const key = gameKey();
    try {
      const next = await change(key);
      if (gameKey() === key) setView(next);
      return true;
    } catch (e) {
      fail(e);
      return false;
    }
  }

  createEffect(
    on([gameKey, playChanged, watch], ([key], prev) => {
      if (prev && prev[0] !== key) setView(null);
      void run(PlayApi.view);
    }),
  );

  return { fail, gameKey, run, view };
}

export type Play = ReturnType<typeof createPlay>;
