import { listen } from "@tauri-apps/api/event";
import { createSignal } from "solid-js";
import { PlayApi, type Phase, type PlayNotice, type PlayQuestion } from "../api/play";

/** The steps running for a game right now. */
export type Run = { phase: Phase; marks: Record<number, "now" | "done" | "bad">; label: string };

const [runs, setRuns] = createSignal<Record<string, Run>>({});
const [asked, setAsked] = createSignal<PlayQuestion[]>([]);
const [changed, setChanged] = createSignal(0);

export const playRuns = runs;
/** Questions not yet shown in the pop-up. */
export const playAsked = asked;
/** Counts up when a game's settings or results changed behind the page's back. */
export const playChanged = changed;

export const dismissAsk = (gameId: string) => setAsked((list) => list.filter((q) => q.game_id !== gameId));

export async function answerPlayQuestion(gameId: string, keep: boolean) {
  await PlayApi.answer(gameId, keep);
  dismissAsk(gameId);
  setChanged((n) => n + 1);
}

async function loadQuestions() {
  setAsked(await PlayApi.questions());
  setChanged((n) => n + 1);
}

/** Listens for progress for as long as the window lives. `say` shows a toast. */
export function startPlayNotices(say: (text: string) => void) {
  const unlisten = listen<PlayNotice>("play::notice", ({ payload: n }) => {
    if (n.kind === "step") {
      setRuns((all) => {
        const old = all[n.game_id]?.phase === n.phase ? all[n.game_id].marks : {};
        const marks = n.step === null ? old : { ...old, [n.step]: n.state };
        const label = n.state === "now" ? `${n.label}…` : n.label;
        return { ...all, [n.game_id]: { label, marks, phase: n.phase } };
      });
      if (n.state === "bad" && n.message) say(`${n.label}: ${n.message}`);
    } else if (n.kind === "done") {
      setRuns(({ [n.game_id]: _, ...rest }) => rest);
      setChanged((c) => c + 1);
      if (n.failed.length) {
        const what = n.failed.join(", ");
        const kept = n.phase === "before" ? " The game still started." : "";
        say(`${n.title}: did not work: ${what}.${kept}`);
      }
    } else {
      void loadQuestions().catch((e) => say(String(e)));
    }
  });
  // A question left over from before Kynthos started. No answer from the backend just means none to show yet.
  void loadQuestions().catch((e) => console.warn("play questions not read", e));
  return () => void unlisten.then((off) => off());
}
