import { Show, type JSX } from "solid-js";
import { Smartphone, Tv } from "lucide-solid";
import { PlainWords } from "../../helpers/plainWords";
import { deviceSeen } from "../../stores/setupLogic";

/** A device on the Connect screen: connected, asking to connect, or "waiting for another device". */
export default function DeviceRow(props: {
  state: "found" | "waiting" | "asking";
  name?: string;
  role?: string;
  /** Paired during this dialog session: the only case that says "connected just now". */
  fresh?: boolean;
  lastSeen?: string | null;
  onAllow?: () => void;
  onDeny?: () => void;
  /** Shows Remove on an older device (the Connect dialog). */
  onRemove?: () => void;
}): JSX.Element {
  const words = PlainWords.connect;
  const isTv = () => props.role === "tv";
  const seenLine = () => {
    const seen = deviceSeen({ fresh: props.fresh, id: "", lastSeen: props.lastSeen, name: "", role: props.role ?? "" }, new Date());
    const when =
      seen.kind === "justNow" ? words.pairedMoment : seen.kind === "seen" ? PlainWords.devices.lastSeen(seen.when) : PlainWords.devices.neverSeen;
    return `${isTv() ? "TV" : "phone"} · ${when}`;
  };
  return (
    <Show
      when={props.state !== "waiting"}
      fallback={
        <div class="s-dev wait">
          <span class="s-spin" />
          <div class="d-grow">{words.waiting}</div>
        </div>
      }
    >
      <div class={`s-dev ${props.state === "asking" ? "ask" : "found"}`}>
        <span class="s-dic">{isTv() ? <Tv size={16} /> : <Smartphone size={16} />}</span>
        <div class="d-grow">
          <b>
            {props.state === "asking" ? words.allowTitle(props.name ?? "") : props.name}
            <Show when={props.fresh}>
              <span class="s-new">{words.newTag}</span>
            </Show>
          </b>
          <div class="d-tiny">{props.state === "asking" ? words.allowBody : seenLine()}</div>
        </div>
        <Show
          when={props.state === "asking"}
          fallback={
            <Show
              when={!props.fresh && props.onRemove}
              fallback={<span class="d-chip ok">{props.fresh ? words.connectedJustNow : words.connected}</span>}
            >
              <button class="d-btn sm ghost" onClick={props.onRemove}>
                {PlainWords.devices.remove}
              </button>
            </Show>
          }
        >
          <button class="d-btn sm ghost" onClick={props.onDeny}>
            {words.deny}
          </button>
          <button class="d-btn sm primary" onClick={props.onAllow}>
            {words.allow}
          </button>
        </Show>
      </div>
    </Show>
  );
}
