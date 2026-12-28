import { Show, type JSX } from "solid-js";
import type { Mark } from "../../stores/setupLogic";

/** One row of a checklist: a round mark (or spinner), a title with a line under it, a result or action on the right. */
export default function CheckRow(props: {
  mark: Mark;
  working?: boolean;
  title: string;
  hint?: string;
  result?: string;
  percent?: number | null;
  children?: JSX.Element;
}): JSX.Element {
  return (
    <div class="s-row">
      <span class={`s-mk ${props.mark.tone}`} aria-hidden="true">
        <Show when={props.working} fallback={props.mark.symbol}>
          <span class="s-spin" />
        </Show>
      </span>
      <div class="s-t">
        {props.title}
        <Show when={props.hint}>
          <small>{props.hint}</small>
        </Show>
        <Show when={props.working && props.percent != null}>
          <div
            class="s-prog"
            role="progressbar"
            aria-valuemin={0}
            aria-valuemax={100}
            aria-valuenow={Math.round(props.percent ?? 0)}
          >
            <i style={{ width: `${Math.min(100, Math.max(0, props.percent ?? 0))}%` }} />
          </div>
        </Show>
      </div>
      <Show when={props.result}>
        <span class="s-res">{props.result}</span>
      </Show>
      {props.children}
    </div>
  );
}
