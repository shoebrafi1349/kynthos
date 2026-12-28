import { For, Show, type JSX } from "solid-js";
import { PlainWords } from "../../helpers/plainWords";

/** The five-step bar at the top of every assistant screen. `current` is 0 to 4. */
export default function Stepper(props: { current: number; practice?: boolean }): JSX.Element {
  const names = PlainWords.setupSteps;
  return (
    <nav class="s-steps" aria-label="Setup steps">
      <For each={names}>
        {(name, i) => (
          <>
            <span
              class={`s-st ${i() < props.current ? "ok" : i() === props.current ? "on" : ""}`}
              aria-current={i() === props.current ? "step" : undefined}
            >
              <i>{i() < props.current ? "✓" : i() + 1}</i>
              {name}
            </span>
            <Show when={i() < names.length - 1}>
              <span class="s-line" />
            </Show>
          </>
        )}
      </For>
      <Show when={props.practice}>
        <span class="d-chip warn s-practice">{PlainWords.install.practice}</span>
      </Show>
    </nav>
  );
}
