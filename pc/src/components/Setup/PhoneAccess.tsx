import { For, Show, type JSX } from "solid-js";
import type { DeviceAccess } from "../../api/remote/api";
import { PlainWords } from "../../helpers/plainWords";

const w = PlainWords.connect;
const CHOICES: { access: DeviceAccess; title: string; body: string }[] = [
  { access: "player", body: w.playBody, title: w.playTitle },
  { access: "full", body: w.fullBody, title: w.fullTitle },
];

/** "What this phone may do" (round 109). Real radio buttons, so the arrow keys and screen readers work. */
export default function PhoneAccess(props: { value: DeviceAccess; onChange: (access: DeviceAccess) => void }): JSX.Element {
  return (
    <fieldset class="s-access">
      <legend>{w.mayDo}</legend>
      <div class="s-access-list">
        <For each={CHOICES}>
          {(c) => (
            <label class="s-access-opt" classList={{ on: props.value === c.access }}>
              <input
                type="radio"
                name="phone-access"
                value={c.access}
                checked={props.value === c.access}
                onChange={() => props.onChange(c.access)}
              />
              <span>
                <b>{c.title}</b>
                <small>{c.body}</small>
              </span>
            </label>
          )}
        </For>
      </div>
      <Show when={props.value === "player"}>
        <p class="s-access-note">{w.playNote}</p>
      </Show>
    </fieldset>
  );
}
