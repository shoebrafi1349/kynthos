import { Show } from "solid-js";
import { Check, Play, RefreshCw } from "lucide-solid";
import type { AddProgress } from "../../api/discovery/types";
import {
  addProgressHeadline,
  progressStepState,
  type ProgressStepState,
} from "../../helpers/discoveryLogic";

function StepPill(props: { label: string; state: ProgressStepState }) {
  return (
    <span class={`fd-step ${props.state}`}>
      <Show when={props.state === "done"}>
        <Check size={12} />
      </Show>
      <Show when={props.state === "active"}>
        <span class="fd-spinner" aria-hidden="true" />
      </Show>
      {props.label}
    </span>
  );
}

/** In-flight, ready, or failed add row inside the Found games card. */
export default function AddingGameRow(props: {
  busy: boolean;
  hostReady: boolean;
  item: AddProgress;
  onPlayNow: (item: AddProgress) => void;
  onRetry: (id: string) => void;
  onSetupHost: () => void;
}) {
  const isFailed = () => props.item.step === "failed";
  const isReady = () => props.item.step === "ready";

  return (
    <div class="fd-row">
      <div class="fd-info">
        <div class="fd-title">
          {props.item.title}: {addProgressHeadline(props.item.step)}
        </div>

        <Show
          when={!isFailed()}
          fallback={
            <div class="fd-error">
              {props.item.message.trim() || "Could not add this game. Please try again."}
            </div>
          }
        >
          <div class="fd-steps" aria-label="Adding progress">
            <StepPill label="Streaming host" state={progressStepState(props.item.step, "host")} />
            <StepPill label="Pictures" state={progressStepState(props.item.step, "art")} />
            <StepPill label="Ready" state={progressStepState(props.item.step, "ready")} />
          </div>
        </Show>
      </div>

      <div class="fd-acts">
        <Show when={isReady()}>
          <button
            type="button"
            class="d-btn primary sm"
            onClick={() => props.onPlayNow(props.item)}
          >
            <Play size={13} /> Play now
          </button>
        </Show>

        <Show when={isFailed()}>
          <Show
            when={props.hostReady}
            fallback={
              <button
                type="button"
                class="d-btn primary sm"
                onClick={() => props.onSetupHost()}
              >
                Set it up
              </button>
            }
          >
            <button
              type="button"
              class="d-btn sm"
              disabled={props.busy}
              onClick={() => props.onRetry(props.item.id)}
            >
              <RefreshCw size={13} /> {props.busy ? "Retrying..." : "Try again"}
            </button>
          </Show>
        </Show>
      </div>
    </div>
  );
}
