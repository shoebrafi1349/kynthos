import { createEffect, createSignal, For, Show, type JSX } from "solid-js";
import {
  ChevronDown,
  Cloud,
  ExternalLink,
  Image,
  KeyRound,
  Lightbulb,
  Play,
  Power,
  RefreshCw,
  Shield,
  ShieldCheck,
  Thermometer,
} from "lucide-solid";
import type { Item } from "../../api/setupHealth/types";
import { statusLabel, type RowFeedback } from "./helpers";

function RowIcon(props: { id: string }): JSX.Element {
  switch (props.id) {
    case "host":
      return <Play size={16} aria-hidden="true" />;
    case "firewall":
      return <Shield size={16} aria-hidden="true" />;
    case "tailscale":
      return <Cloud size={16} aria-hidden="true" />;
    case "wol":
      return <Power size={16} aria-hidden="true" />;
    case "lights":
      return <Lightbulb size={16} aria-hidden="true" />;
    case "temps":
      return <Thermometer size={16} aria-hidden="true" />;
    case "art":
      return <Image size={16} aria-hidden="true" />;
    case "unlock":
      return <KeyRound size={16} aria-hidden="true" />;
    case "updates":
      return <RefreshCw size={16} aria-hidden="true" />;
    default:
      return <ShieldCheck size={16} aria-hidden="true" />;
  }
}

export default function HealthRow(props: {
  artKeyError: string | null;
  busy: boolean;
  checking: boolean;
  feedback?: RowFeedback;
  fixing: boolean;
  item: Item;
  onCheck: () => void;
  onFix: () => void;
  onOpenLink: (url: string) => void;
  onSaveArtKey: (key: string) => void;
  onToggle: () => void;
  open: boolean;
  savingArtKey: boolean;
  waitingOnPc: boolean;
}): JSX.Element {
  const [artKey, setArtKey] = createSignal("");

  const showArtKeyForm = () =>
    props.item.id === "art" && props.item.detail?.key_saved === "no";

  createEffect(() => {
    if (props.item.detail?.key_saved !== "no") {
      setArtKey("");
    }
  });

  const steps = () => props.item.steps ?? [];
  const links = () => props.item.links ?? [];

  return (
    <div class={`shl-row ${props.open ? "open" : ""}`}>
      <button
        type="button"
        class="shl-row-head"
        aria-expanded={props.open}
        onClick={props.onToggle}
      >
        <div class="shl-row-left">
          <div class="shl-ico">
            <RowIcon id={props.item.id} />
          </div>
          <div class="shl-titles">
            <div class="shl-title-line">
              <span>{props.item.title}</span>
              <Show when={props.item.optional}>
                <span class="shl-opt-tag">(Optional)</span>
              </Show>
            </div>
            <div class="shl-summary-line">{props.item.summary}</div>
          </div>
        </div>

        <div class="shl-row-right">
          <Show
            when={props.checking}
            fallback={
              <span class={`shl-pill ${props.item.status}`}>
                {statusLabel(props.item.status)}
              </span>
            }
          >
            <span class="shl-pill checking">
              <span class="shl-spinner" aria-hidden="true" />
              Checking
            </span>
          </Show>
          <ChevronDown size={16} class="shl-chev" aria-hidden="true" />
        </div>
      </button>

      <Show when={props.open}>
        <div class="shl-row-body">
          <p class="shl-purpose">{props.item.purpose}</p>

          <Show when={props.feedback}>
            {(fb) => (
              <div
                class={`shl-note ${fb().kind === "done" ? "ok" : "warn"}`}
                role={fb().kind === "error" ? "alert" : "status"}
                aria-live="polite"
              >
                <Show when={fb().kind === "waiting"}>
                  <span class="shl-spinner" aria-hidden="true" />
                </Show>
                <span>{fb().message}</span>
              </div>
            )}
          </Show>

          <Show when={steps().length > 0}>
            <ol class="shl-steps">
              <For each={steps()}>{(step) => <li>{step}</li>}</For>
            </ol>
          </Show>

          <Show when={showArtKeyForm()}>
            <div class="shl-key-box">
              <label class="shl-key-label" for={`shl-art-key-${props.item.id}`}>
                SteamGridDB API key
              </label>
              <div class="shl-key-row">
                <input
                  id={`shl-art-key-${props.item.id}`}
                  type="text"
                  class="d-input"
                  autocomplete="off"
                  spellcheck={false}
                  placeholder="Paste your SteamGridDB API key"
                  value={artKey()}
                  disabled={props.busy}
                  onInput={(e) => setArtKey(e.currentTarget.value)}
                  onKeyDown={(e) => {
                    if (e.key === "Enter") {
                      e.preventDefault();
                      props.onSaveArtKey(artKey());
                    }
                  }}
                />
                <button
                  type="button"
                  class="d-btn sm primary"
                  disabled={props.busy}
                  onClick={() => props.onSaveArtKey(artKey())}
                >
                  <Show when={props.savingArtKey} fallback="Save">
                    <span class="shl-spinner" aria-hidden="true" />
                    Saving...
                  </Show>
                </button>
              </div>
              <Show when={props.artKeyError}>
                {(err) => (
                  <div class="shl-note warn" role="alert">
                    {err()}
                  </div>
                )}
              </Show>
            </div>
          </Show>

          <Show when={links().length > 0}>
            <div class="shl-links">
              <For each={links()}>
                {(link) => (
                  <button
                    type="button"
                    class="shl-ext-link"
                    onClick={() => props.onOpenLink(link.url)}
                  >
                    <span>{link.label}</span>
                    <ExternalLink size={13} aria-hidden="true" />
                  </button>
                )}
              </For>
            </div>
          </Show>

          <div class="shl-actions">
            <button
              type="button"
              class="d-btn sm ghost"
              disabled={props.busy}
              onClick={props.onCheck}
            >
              <Show when={props.checking} fallback="Check">
                <span class="shl-spinner" aria-hidden="true" />
                Checking...
              </Show>
            </button>

            <Show when={props.item.fix}>
              {(fix) => (
                <>
                  <button
                    type="button"
                    class="d-btn sm primary"
                    disabled={props.busy || props.waitingOnPc}
                    onClick={props.onFix}
                  >
                    <Show when={props.fixing} fallback={fix().label}>
                      <span class="shl-spinner" aria-hidden="true" />
                      Working...
                    </Show>
                  </button>
                  <Show when={fix().admin}>
                    <span class="shl-admin-note">Windows will ask for permission</span>
                  </Show>
                </>
              )}
            </Show>
          </div>
        </div>
      </Show>
    </div>
  );
}
