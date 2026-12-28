import { Show } from "solid-js";
import type { FitMode } from "../../../bindings";
import type { Frame } from "./cropMath";

/** A box showing the slot-shaped result of a crop, covering the box the way a card does. */
export default function CropPreview(props: {
  src: string;
  frame: Frame;
  mode: FitMode;
  aspect: number;
  w: number;
  h: number;
}) {
  const inner = () => {
    const w = Math.max(props.w, props.h * props.aspect);
    return { height: `${w / props.aspect}px`, width: `${w}px` };
  };
  const url = () => `url("${props.src}")`;
  const offset = (pos: number, size: number) => (size >= 1 ? 0 : (pos / (1 - size)) * 100);
  return (
    <div class="d-pv" style={{ height: `${props.h}px`, width: `${props.w}px` }}>
      <div style={inner()}>
        <Show when={props.mode === "fill"}>
          <div
            style={{
              "background-image": url(),
              "background-position": `${offset(props.frame.x, props.frame.w)}% ${offset(props.frame.y, props.frame.h)}%`,
              "background-repeat": "no-repeat",
              "background-size": `${100 / props.frame.w}% ${100 / props.frame.h}%`,
              inset: 0,
              position: "absolute",
            }}
          />
        </Show>
        <Show when={props.mode === "stretch"}>
          <div
            style={{
              "background-image": url(),
              "background-size": "100% 100%",
              inset: 0,
              position: "absolute",
            }}
          />
        </Show>
        <Show when={props.mode === "blur"}>
          <div
            class="blur"
            style={{
              "background-image": url(),
              "background-size": "cover",
              inset: 0,
              position: "absolute",
            }}
          />
          <div
            style={{
              "background-image": url(),
              "background-position": "center",
              "background-repeat": "no-repeat",
              "background-size": "contain",
              inset: 0,
              position: "absolute",
            }}
          />
        </Show>
      </div>
    </div>
  );
}
