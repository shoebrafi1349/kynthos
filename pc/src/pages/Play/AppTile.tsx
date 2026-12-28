import { Show } from "solid-js";
import { convertFileSrc } from "@tauri-apps/api/core";
import type { AppRow } from "../../bindings";
import { glyphFor, shownName, subtitleFor } from "./appDraft";

export function AppTile(props: { app: AppRow; onClick: () => void }) {
  const bgImg = () => (props.app.image_file ? convertFileSrc(props.app.image_file) : null);

  return (
    <button
      type="button"
      class="pl-app-tile"
      onClick={props.onClick}
      aria-label={`Settings for ${shownName(props.app)}`}
    >
      <div
        class={`pl-app-card ${bgImg() ? "has-image" : ""}`}
        style={bgImg() ? { "background-image": `url("${bgImg()}")` } : undefined}
      >
        <Show when={props.app.running}>
          <span class="pl-app-badge live">Running</span>
        </Show>
        <Show when={props.app.pending}>
          <span class="pl-app-badge warn">Waiting</span>
        </Show>
        <b class="pl-app-glyph">{glyphFor(props.app)}</b>
        <span class="pl-app-title">{shownName(props.app)}</span>
        <small class="pl-app-sub">{subtitleFor(props.app)}</small>
      </div>
    </button>
  );
}

export function AddAppTile(props: { onClick: () => void }) {
  return (
    <button
      type="button"
      class="pl-app-tile"
      onClick={props.onClick}
      aria-label="Add an app"
    >
      <div class="pl-app-card pl-app-card-add">
        <b class="pl-app-glyph">+</b>
        <span class="pl-app-title">Add an app</span>
        <small class="pl-app-sub">a program or shortcut</small>
      </div>
    </button>
  );
}
