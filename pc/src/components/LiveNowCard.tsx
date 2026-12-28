import { createSignal, For, onCleanup, onMount, Show, type JSX } from "solid-js";
import { listen, type UnlistenFn } from "@tauri-apps/api/event";
import { MessageSquare, Square } from "lucide-solid";
import { useToast } from "solid-notifications";
import { liveNow, liveSendMessage } from "../api/live/api";
import type { LiveView } from "../api/live/types";
import { commands } from "../bindings";
import { useDialogKeys } from "./Kynthos/Parts";
import {
  elapsedLiveSeconds,
  formatBitrateMbps,
  formatFps,
  formatLiveDuration,
  formatLiveRoute,
  MESSAGE_MAX_CHARS,
  QUICK_MESSAGES,
} from "../helpers/liveActivityHelpers";
import { KynthosStore } from "../stores/kynthos";
import "../styles/live-now.css";

const FALLBACK_POLL_MS = 15_000;

function MessageDialog(props: {
  device: string;
  onClose: () => void;
  onSent: (device: string) => void;
}): JSX.Element {
  const { notify } = useToast();
  const [text, setText] = createSignal("");
  const [sending, setSending] = createSignal(false);
  const focusBox = useDialogKeys(() => {
    if (!sending()) props.onClose();
  });

  async function submit() {
    const trimmed = text().trim();
    if (!trimmed || sending()) return;
    setSending(true);
    const res = await liveSendMessage(trimmed);
    setSending(false);
    if (res.status === "ok") {
      props.onSent(res.data.to_device || props.device);
      props.onClose();
    } else {
      notify(res.error.message, { type: "error" });
    }
  }

  return (
    <div
      class="tpc-modal-backdrop"
      onClick={(e) => {
        if (e.target === e.currentTarget && !sending()) props.onClose();
      }}
    >
      <div
        class="tpc-modal"
        role="dialog"
        aria-modal="true"
        aria-label={`Message ${props.device}`}
        tabindex="-1"
        ref={focusBox}
      >
        <div class="d-row d-between">
          <span class="d-title">Message {props.device}</span>
          <button
            type="button"
            class="d-link"
            disabled={sending()}
            onClick={() => props.onClose()}
          >
            Cancel
          </button>
        </div>

        <div class="lnc-picks">
          <For each={QUICK_MESSAGES}>
            {(pick) => (
              <button
                type="button"
                class="d-chip ghost"
                onClick={() => setText(pick)}
              >
                {pick}
              </button>
            )}
          </For>
        </div>

        <textarea
          class="lnc-textarea"
          maxLength={MESSAGE_MAX_CHARS}
          placeholder="Write a short message..."
          value={text()}
          onInput={(e) => setText(e.currentTarget.value.slice(0, MESSAGE_MAX_CHARS))}
        />
        <div class="lnc-count">
          {text().length}/{MESSAGE_MAX_CHARS}
        </div>

        <div class="d-row" style={{ "justify-content": "flex-end", gap: "8px" }}>
          <button
            type="button"
            class="d-btn ghost sm"
            disabled={sending()}
            onClick={() => props.onClose()}
          >
            Cancel
          </button>
          <button
            type="button"
            class="d-btn primary sm"
            disabled={sending() || !text().trim()}
            onClick={() => void submit()}
          >
            {sending() ? "Sending..." : "Send"}
          </button>
        </div>
      </div>
    </div>
  );
}

function ConfirmEndDialog(props: {
  game: string;
  device: string;
  onClose: () => void;
}): JSX.Element {
  const { notify } = useToast();
  const [ending, setEnding] = createSignal(false);
  const focusBox = useDialogKeys(() => {
    if (!ending()) props.onClose();
  });

  async function confirmStop() {
    if (ending()) return;
    setEnding(true);
    const res = await commands.apolloEndSession();
    setEnding(false);
    if (res.status === "ok") {
      void KynthosStore.refreshSession();
      props.onClose();
    } else {
      notify(res.error.message || "Could not stop the stream.", { type: "error" });
    }
  }

  return (
    <div
      class="tpc-modal-backdrop"
      onClick={(e) => {
        if (e.target === e.currentTarget && !ending()) props.onClose();
      }}
    >
      <div
        class="tpc-modal"
        role="dialog"
        aria-modal="true"
        aria-label={`Stop ${props.game} on ${props.device}?`}
        tabindex="-1"
        ref={focusBox}
      >
        <div class="d-title">
          Stop {props.game} on {props.device}?
        </div>
        <div class="d-small" style={{ color: "var(--d-muted)" }}>
          This will end the active stream and close the game on this PC.
        </div>
        <div class="d-row" style={{ "justify-content": "flex-end", gap: "8px", "margin-top": "6px" }}>
          <button
            type="button"
            class="d-btn ghost sm"
            disabled={ending()}
            onClick={() => props.onClose()}
          >
            Cancel
          </button>
          <button
            type="button"
            class="d-btn danger sm"
            disabled={ending()}
            onClick={() => void confirmStop()}
          >
            {ending() ? "Stopping..." : "End stream"}
          </button>
        </div>
      </div>
    </div>
  );
}

/** Live stream summary card rendered first in This PC while a session is connected. */
export default function LiveNowCard(): JSX.Element {
  const { notify } = useToast();
  const [live, setLive] = createSignal<LiveView | null>(null);
  const [nowMs, setNowMs] = createSignal(Date.now());
  const [showMessage, setShowMessage] = createSignal(false);
  const [showEndConfirm, setShowEndConfirm] = createSignal(false);

  async function refreshLive() {
    const res = await liveNow();
    if (res.status === "ok") {
      setLive(res.data);
    }
  }

  onMount(() => {
    void refreshLive();
    const poll = window.setInterval(() => {
      void refreshLive();
    }, FALLBACK_POLL_MS);
    const tick = window.setInterval(() => {
      setNowMs(Date.now());
    }, 1_000);

    let unlistenLive: UnlistenFn | null = null;
    let unlistenSession: UnlistenFn | null = null;
    void listen<LiveView | Record<string, never>>("stream::live", (event) => {
      const payload = event.payload;
      if (payload && typeof payload === "object" && "device" in payload && payload.device) {
        setLive(payload as LiveView);
      } else {
        setLive(null);
      }
    }).then((fn) => {
      unlistenLive = fn;
    });

    void listen("session::changed", () => {
      void refreshLive();
    }).then((fn) => {
      unlistenSession = fn;
    });

    onCleanup(() => {
      window.clearInterval(poll);
      window.clearInterval(tick);
      unlistenLive?.();
      unlistenSession?.();
    });
  });

  const connectedSession = () => {
    const s = KynthosStore.session()?.session;
    return s && s.connected ? s : null;
  };

  const deviceName = () => live()?.device || connectedSession()?.device || "device";
  // For anything that is not a library game, the session carries the name Kynthos shows (the desktop's).
  const gameTitle = () =>
    (live()?.game_key ? live()!.game_title : connectedSession()?.app_name || live()?.game_title) || "Stream";
  const gameKey = () => live()?.game_key ?? KynthosStore.session()?.game_key ?? "";

  const heroSrc = () => (gameKey() ? KynthosStore.artFor(gameKey(), "hero")() : null);
  const coverSrc = () => {
    const key = gameKey();
    if (!key) return null;
    return (
      KynthosStore.artFor(key, "portrait")() ||
      KynthosStore.games().find((g) => g.key === key)?.fallback ||
      null
    );
  };

  const routeChipLabel = () => {
    const route = live()?.route;
    return route === "home" || route === "away" ? formatLiveRoute(route) : null;
  };

  const durationText = () => {
    const started = live()?.started_at ?? connectedSession()?.started_at ?? null;
    const secs = live()?.seconds ?? connectedSession()?.seconds ?? 0;
    return formatLiveDuration(elapsedLiveSeconds(started, secs, nowMs()));
  };

  return (
    <Show when={connectedSession()}>
      <div class="lnc-card">
        <Show when={heroSrc()}>
          {(src) => (
            <div
              class="lnc-hero-bg"
              style={{ "background-image": `url("${src()}")` }}
            />
          )}
        </Show>
        <div class="lnc-hero-scrim" />

        <div class="lnc-inner">
          <div class="lnc-top">
            <div class="lnc-chips">
              <span class="d-chip">
                <span class="d-dot live" style={{ "margin-right": "2px" }} />
                Live now
              </span>
              <Show when={routeChipLabel()}>
                {(label) => <span class="d-chip ghost">{label()}</span>}
              </Show>
            </div>
            <span class="lnc-duration d-mono">{durationText()}</span>
          </div>

          <div class="lnc-main">
            <Show
              when={coverSrc()}
              fallback={
                <div class="lnc-cover" aria-hidden="true">
                  {gameTitle().trim().charAt(0).toUpperCase() || "S"}
                </div>
              }
            >
              {(src) => <img class="lnc-cover" src={src()} alt={gameTitle()} />}
            </Show>

            <div class="lnc-title-wrap">
              <div class="lnc-title">{gameTitle()}</div>
              <div class="lnc-sub">Streaming to {deviceName()}</div>
            </div>

            <div class="lnc-actions">
              <button
                type="button"
                class="d-btn sm ghost"
                onClick={() => setShowMessage(true)}
              >
                <MessageSquare size={14} aria-hidden="true" />
                Message
              </button>
              <button
                type="button"
                class="d-btn sm danger"
                onClick={() => setShowEndConfirm(true)}
              >
                <Square size={14} aria-hidden="true" />
                End stream
              </button>
            </div>
          </div>

          <div class="lnc-stats">
            <div class="lnc-stat">
              <small>Who</small>
              <b>{deviceName()}</b>
            </div>
            <div class="lnc-stat">
              <small>Route</small>
              <b>{formatLiveRoute(live()?.route)}</b>
            </div>
            <div class="lnc-stat">
              <small>Bitrate</small>
              <b class="d-mono">{formatBitrateMbps(live()?.bitrate_kbps)}</b>
            </div>
            <div class="lnc-stat">
              <small>Frame rate</small>
              <b class="d-mono">{formatFps(live()?.fps)}</b>
            </div>
          </div>
        </div>

        <Show when={showMessage()}>
          <MessageDialog
            device={deviceName()}
            onClose={() => setShowMessage(false)}
            onSent={(target) => notify(`Sent message to ${target}`, { type: "success" })}
          />
        </Show>

        <Show when={showEndConfirm()}>
          <ConfirmEndDialog
            game={gameTitle()}
            device={deviceName()}
            onClose={() => setShowEndConfirm(false)}
          />
        </Show>
      </div>
    </Show>
  );
}
