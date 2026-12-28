import { For, type JSX } from "solid-js";
import { splitCode } from "../../stores/setupLogic";

/** A six-digit code shown as six boxes (the code is read aloud as one number). */
export default function CodeBoxes(props: { code: string | null | undefined }): JSX.Element {
  const label = () => (props.code ? `Code ${props.code.split("").join(" ")}` : "No code yet");
  return (
    <div class="s-code" role="img" aria-label={label()}>
      <For each={splitCode(props.code)}>{(c) => <i>{c}</i>}</For>
    </div>
  );
}
