import { Show } from "solid-js";
import { ButtonProps } from "../../../types/components/types";

/** The app's button for the older settings pages and the confirm boxes: the same look as `.d-btn`. */
const Button = (props: ButtonProps) => (
  <button
    id={props.id}
    type="button"
    onClick={props.onClick}
    disabled={props.disabled}
    class={`d-btn ${props.variant === "glass" || props.variant === "bordered" ? "" : "primary"} ${props.size === "sm" ? "sm" : ""} ${props.class ?? ""}`}
  >
    <Show when={props.icon}>{props.icon}</Show>
    <Show when={props.label}>{props.label}</Show>
  </button>
);

export default Button;
