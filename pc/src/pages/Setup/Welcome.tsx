import { For, onMount, type JSX } from "solid-js";
import { House, Play, ShieldCheck } from "lucide-solid";
import Wiz, { Spacer } from "../../components/Setup/Wiz";
import { PlainWords } from "../../helpers/plainWords";
import { SetupStore } from "../../stores/setup";

const ICONS = [Play, House, ShieldCheck];

/** Screen 1: what Kynthos does, in three short ideas. */
export default function Welcome(): JSX.Element {
  const w = PlainWords.welcome;
  // One more look for an install that is already set up, so it never has to click through this screen.
  onMount(() => void SetupStore.guardExisting());
  return (
    <Wiz
      step={0}
      title={w.title}
      sub={w.sub}
      practice={SetupStore.isPractice()}
      footer={
        <>
          <button class="d-btn primary big" onClick={() => void SetupStore.runCheck()}>
            {w.getStarted}
          </button>
          <span class="d-tiny">{w.takes}</span>
          <Spacer />
          <span class="d-tiny">{w.language}</span>
        </>
      }
    >
      <div class="s-three">
        <For each={w.pillars}>
          {(p, i) => {
            const Icon = ICONS[i()];
            return (
              <div class="s-pillar">
                <span class="s-ico">
                  <Icon size={18} />
                </span>
                <b>{p.title}</b>
                <span>{p.body}</span>
              </div>
            );
          }}
        </For>
      </div>
    </Wiz>
  );
}
