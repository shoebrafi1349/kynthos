import { Show, type JSX } from "solid-js";
import { landscapeBig, landscapeStrip, type TimeOfDay } from "../../helpers/landscape";
import "../../styles/scene.css";

/** The mountain line that ends every picture: the day band, the night band, then the page. */
export function Ridge() {
  return (
    <svg class="kn-ridge" viewBox="0 0 100 60" preserveAspectRatio="none" aria-hidden="true">
      <path d="M0 30C14 29 22 10 34 10C46 10 48 27 62 27C78 27 82 36 100 30V60H0Z" fill="var(--day-3)" />
      <path d="M0 38C14 37 22 20 34 20C46 20 48 36 62 36C78 36 82 45 100 39V60H0Z" fill="var(--night-3)" />
      <path d="M0 46C14 45 22 30 34 30C46 30 48 44 62 44C78 44 82 53 100 47V60H0Z" fill="var(--d-page)" />
    </svg>
  );
}

/** The whole Kynthos landscape, behind the content of its box. */
export function Landscape(props: { time: TimeOfDay }) {
  return <div class="kn-land" aria-hidden="true" innerHTML={landscapeBig(props.time)} />;
}

/** The top of a page without game art: the landscape, the title and the page's own controls. */
export default function PageHead(props: { title: string; sub?: JSX.Element; time?: TimeOfDay; children?: JSX.Element }) {
  return (
    <header class="kn-head">
      <div class="kn-strip" aria-hidden="true" innerHTML={landscapeStrip(props.time ?? "dusk")} />
      <div class="kn-head-in">
        <div class="kn-head-text">
          <h1 class="d-h">{props.title}</h1>
          <Show when={props.sub}>
            <p class="kn-head-sub">{props.sub}</p>
          </Show>
        </div>
        <Show when={props.children}>
          <div class="kn-head-acts">{props.children}</div>
        </Show>
      </div>
    </header>
  );
}
