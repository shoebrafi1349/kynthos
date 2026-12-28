import { Show, type JSX } from "solid-js";

/** A boxed message: warm for a caution, red for a failure, plain for information. */
export default function Callout(props: {
  tone?: "warn" | "bad" | "info";
  icon?: string;
  title?: string;
  children?: JSX.Element;
  action?: JSX.Element;
  class?: string;
}): JSX.Element {
  const icon = () => props.icon ?? (props.tone === "bad" ? "✕" : props.tone === "info" ? "ⓘ" : "!");
  return (
    <div class={`s-callout ${props.tone === "warn" || !props.tone ? "" : props.tone} ${props.class ?? ""}`} role={props.tone === "bad" ? "alert" : undefined}>
      <span aria-hidden="true">{icon()}</span>
      <div class="s-cbody">
        <Show when={props.title}>
          <b>{props.title}</b>
        </Show>
        {props.children}
      </div>
      {props.action}
    </div>
  );
}
