import { Show, type JSX } from "solid-js";
import { Landscape } from "../Kynthos/PageHead";
import type { TimeOfDay } from "../../helpers/landscape";
import Stepper from "./Stepper";

/** The day goes round while the PC is set up: night while it works, morning when it is ready. */
const TIMES: TimeOfDay[] = ["dusk", "dusk", "night", "dusk", "day"];

/** The frame every assistant screen shares: words on solid ground, the landscape beside (or above) them. */
export default function Wiz(props: {
  step: number;
  title: string;
  sub?: string;
  practice?: boolean;
  children?: JSX.Element;
  footer?: JSX.Element;
}): JSX.Element {
  return (
    <div class="s-split">
      <section class="s-panel">
        <div class="s-wiz">
          <Stepper current={props.step} practice={props.practice} />
          <h1 class="s-title">{props.title}</h1>
          <Show when={props.sub}>
            <p class="s-sub">{props.sub}</p>
          </Show>
          {props.children}
        </div>
        <Show when={props.footer}>
          <div class="s-foot">{props.footer}</div>
        </Show>
      </section>
      <div class="s-art">
        <Landscape time={TIMES[props.step] ?? "dusk"} />
      </div>
    </div>
  );
}

/** Pushes the next footer item to the right edge. */
export function Spacer(): JSX.Element {
  return <span class="s-sp" />;
}
