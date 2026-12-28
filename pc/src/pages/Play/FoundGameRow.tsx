import { createEffect, createSignal, on, Show } from "solid-js";
import { Gamepad2 } from "lucide-solid";
import type { Find } from "../../api/discovery/types";
import { storeLabel } from "../../helpers/discoveryLogic";

/** Single discovered game row inside the Play page Found card. */
export default function FoundGameRow(props: {
  busy: boolean;
  find: Find;
  hostReady: boolean;
  onAdd: (id: string) => void;
  onNeverAsk: (id: string) => void;
  onNotNow: (id: string) => void;
  onSetupHost: () => void;
}) {
  const [imgFailed, setImgFailed] = createSignal(false);

  createEffect(
    on(
      () => props.find.cover,
      () => setImgFailed(false),
    ),
  );

  const showCover = () => !!props.find.cover && !imgFailed();

  return (
    <div class="fd-row">
      <Show
        when={showCover()}
        fallback={
          <div class="fd-cover-ph" aria-hidden="true">
            <Gamepad2 size={20} />
          </div>
        }
      >
        <img
          class="fd-cover"
          src={props.find.cover!}
          alt={props.find.title}
          onError={() => setImgFailed(true)}
        />
      </Show>

      <div class="fd-info">
        <div class="fd-title">Found {props.find.title}. Add to Kynthos?</div>
        <div class="fd-meta">
          <span class="d-chip ghost">{storeLabel(props.find.store)}</span>
          <Show when={!props.hostReady}>
            <span class="d-chip warn">Streaming host not ready</span>
          </Show>
        </div>
      </div>

      <div class="fd-acts">
        <Show
          when={props.hostReady}
          fallback={
            <button type="button" class="d-btn primary sm" onClick={() => props.onSetupHost()}>
              Set it up
            </button>
          }
        >
          <button
            type="button"
            class="d-btn primary sm"
            disabled={props.busy}
            onClick={() => props.onAdd(props.find.id)}
          >
            {props.busy ? "Adding..." : "Add"}
          </button>
        </Show>

        <button
          type="button"
          class="d-btn sm"
          disabled={props.busy}
          onClick={() => props.onNotNow(props.find.id)}
        >
          Not now
        </button>

        <button
          type="button"
          class="d-btn ghost sm"
          disabled={props.busy}
          onClick={() => props.onNeverAsk(props.find.id)}
        >
          Never ask
        </button>
      </div>
    </div>
  );
}
