import { createSignal, Show } from "solid-js";
import type { ArtShape } from "../../../bindings";
import { KynthosStore, type LibGame } from "../../../stores/kynthos";
import { StreamingStore } from "../../../stores/streaming";
import { focusObjectPosition } from "./cropMath";
import PicturePicker from "./PicturePicker";

/**
 * Pictures card: shows poster and landscape previews, and Change opens the picture picker.
 */
export default function PicturesCard(props: { game: LibGame }) {
  const [tick, setTick] = createSignal(0);
  const [picking, setPicking] = createSignal<ArtShape | null>(null);

  const key = () => props.game.key;
  const art = (shape: ArtShape) => {
    tick();
    return KynthosStore.artFor(key(), shape)();
  };

  const changed = (shape: ArtShape) => {
    KynthosStore.forgetArt(key(), shape);
    setTick((t) => t + 1);
  };

  const portraitSrc = () => art("portrait") || props.game.fallback;
  const landscapeSrc = () => art("landscape") || art("hero") || props.game.fallback;
  const landscapePos = () => focusObjectPosition(StreamingStore.get(key())?.link.focus);

  return (
    <div class="d-card gp-card">
      <div class="gp-card-head">
        <h3>Pictures</h3>
        <a onClick={() => setPicking("portrait")}>Change</a>
      </div>
      <div class="gp-pics-wrap">
        <Show when={portraitSrc()} fallback={<div class="gp-pic-portrait" />}>
          <img src={portraitSrc()} alt={`${props.game.title} poster`} class="gp-pic-portrait" />
        </Show>
        <Show when={landscapeSrc()} fallback={<div class="gp-pic-landscape" />}>
          <img
            src={landscapeSrc()}
            alt={`${props.game.title} wide`}
            class="gp-pic-landscape"
            style={{ "object-position": landscapePos() }}
          />
        </Show>
      </div>
      <Show when={picking()}>
        {(shape) => (
          <PicturePicker
            game={props.game}
            initial={shape()}
            close={() => setPicking(null)}
            changed={changed}
          />
        )}
      </Show>
    </div>
  );
}
