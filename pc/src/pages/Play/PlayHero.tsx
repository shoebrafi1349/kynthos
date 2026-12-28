import { createMemo, For, Show, type JSX } from "solid-js";
import { useNavigate } from "@solidjs/router";
import { useToast } from "solid-notifications";
import { Play, Square } from "lucide-solid";
import { commands } from "../../bindings";
import { KynthosStore, lastPlayed, minutesLabel, type LibGame } from "../../stores/kynthos";
import { AppsStore } from "../../stores/apps";
import { ScreenGuardStore } from "../../stores/screenGuard";
import { PlainWords } from "../../helpers/plainWords";
import { escapeHtml } from "../../helpers/html";
import { missingGameMessage } from "../../helpers/discoveryLogic";
import createBasicChoicePopup from "../../Pop-Ups/Basic-Choice-PopUp/Basic-Choice-PopUp";
import { openGamePage } from "../Library-01/libraryView";
import { Ridge } from "../../components/Kynthos/PageHead";

const NEXT_COUNT = 3;

/** The top of the Play page: the last game's art, its cover and logo, and the games played before it. */
export default function PlayHero(props: { actions: JSX.Element; fallback: JSX.Element }) {
  const navigate = useNavigate();
  const { notify } = useToast();

  const session = () => KynthosStore.session();
  const byUuid = createMemo(() => new Map(KynthosStore.games().filter((g) => g.uuid).map((g) => [g.uuid!, g])));

  const recent = createMemo(() =>
    [...KynthosStore.stats()]
      .sort((a, b) => b.last_played.localeCompare(a.last_played))
      .map((s) => byUuid().get(s.app_uuid))
      .filter((g): g is LibGame => !!g),
  );

  /** The featured game: running game if one runs, else last played game, else first library game. */
  const featured = createMemo(() => {
    const s = session();
    if (s) {
      const fromUuid = byUuid().get(s.session.app_uuid);
      if (fromUuid) return fromUuid;
      if (s.game_key) {
        const fromKey = KynthosStore.games().find((g) => g.key === s.game_key);
        if (fromKey) return fromKey;
      }
      const fromName = KynthosStore.games().find((g) => g.title === s.session.app_name);
      if (fromName) return fromName;
    }
    return recent()[0] ?? KynthosStore.games()[0] ?? null;
  });

  const isRunning = () => !!session();
  const isFeaturedMissing = () => {
    const g = featured();
    return !isRunning() && !!g && !g.exeExists;
  };

  const heroArt = createMemo(() => {
    const g = featured();
    if (!g) return null;
    return KynthosStore.artFor(g.key, "hero")() || g.fallback || null;
  });

  const logoArt = createMemo(() => {
    const g = featured();
    if (!g) return null;
    return KynthosStore.artFor(g.key, "logo")();
  });

  const statusText = createMemo(() => {
    if (ScreenGuardStore.screenLost()) {
      return PlainWords.screenLost.tag;
    }
    const s = session();
    if (s) {
      const mins = minutesLabel(s.session.seconds);
      if (s.session.connected) {
        return `Streaming to ${s.session.device} · ${mins}`;
      }
      return `Running on this PC · ${mins}`;
    }
    const g = featured();
    if (g?.uuid) {
      const st = KynthosStore.statsFor(g.uuid);
      if (st?.last_played) {
        return `Last played, ${lastPlayed(st.last_played)}`;
      }
    }
    return "Ready";
  });

  /** The dot in front of the status: only while something runs. */
  const statusDot = () => (ScreenGuardStore.screenLost() ? "d-dot warn" : session() ? "d-dot" : null);

  const cover = (game: LibGame) => KynthosStore.artFor(game.key, "portrait")() || game.fallback || null;

  /** The games to go back to, after the one on show. */
  const next = createMemo(() => recent().filter((g) => g.key !== featured()?.key).slice(0, NEXT_COUNT));

  const metaHours = createMemo(() => {
    const g = featured();
    if (!g?.uuid) return null;
    const st = KynthosStore.statsFor(g.uuid);
    if (!st || st.total_seconds <= 0) return "0 h played";
    const h = Math.round(st.total_seconds / 3600);
    return `${h} h played`;
  });

  async function playOnPc(game: LibGame) {
    if (!game.exeExists) {
      notify(missingGameMessage(game.title), { type: "error" });
      return;
    }
    const s = KynthosStore.session();
    if (s) {
      notify(`${s.session.app_name} is running. Quit it first.`, { type: "info" });
      return;
    }
    try {
      const r = await commands.launchGame(game.key);
      if (r.status === "error") {
        notify(r.error.message, { type: "error" });
      } else {
        setTimeout(() => void KynthosStore.refreshSession(), 1500);
        setTimeout(() => void KynthosStore.refreshSession(), 4000);
      }
    } catch (err: unknown) {
      const msg = err instanceof Error ? err.message : String(err);
      notify(msg, { type: "error" });
    }
  }

  async function showRunningProgram() {
    const s = KynthosStore.session();
    if (!s) return;
    const row = AppsStore.rows().find((r) => r.uuid === s.session.app_uuid);
    const exe = row?.cmd.match(/^"([^"]+)"|^(\S+)/);
    const path = exe ? (exe[1] ?? exe[2]) : "";
    if (path) {
      try {
        const r = await commands.kynthosFocusProgram(path);
        if (r.status === "ok" && r.data) return;
      } catch {
        // Fall back to toast
      }
    }
    notify(`${s.session.app_name} is running on this PC already.`, { type: "info" });
  }

  function quitRunningGame() {
    const s = KynthosStore.session();
    if (!s) return;
    createBasicChoicePopup({
      infoTitle: `Quit ${s.session.app_name}?`,
      infoMessage: s.session.connected
        ? `This ends the stream on <strong>${escapeHtml(s.session.device)}</strong> and closes the game on the PC.`
        : "This closes the game on the PC.",
      confirmLabel: "Quit game",
      cancelLabel: "Keep playing",
      action: async () => {
        try {
          const r = await commands.apolloEndSession();
          if (r.status === "error") notify(r.error.message, { type: "error" });
        } catch (err: unknown) {
          const msg = err instanceof Error ? err.message : String(err);
          notify(msg, { type: "error" });
        }
        setTimeout(() => void KynthosStore.refreshSession(), 1500);
      },
    });
  }

  return (
    <Show when={featured() || session()} fallback={props.fallback}>
      <section class={`kn-hero ${isFeaturedMissing() ? "missing" : ""}`}>
        <Show when={heroArt()}>
          {(src) => <img class="kn-hero-bg" src={src()} alt="" />}
        </Show>
        <div class="kn-hero-top">{props.actions}</div>
        <div class="kn-hero-in">
          <Show when={featured()}>
            {(g) => (
              <Show when={cover(g())}>
                {(src) => (
                  <button type="button" class="kn-cover" aria-label={`Open ${g().title}`} onClick={() => openGamePage(navigate, g().key)}>
                    <img src={src()} alt="" />
                  </button>
                )}
              </Show>
            )}
          </Show>
          <div class="kn-hero-text">
            <Show
              when={logoArt()}
              fallback={<div class="kn-hero-title">{featured()?.title ?? session()?.session.app_name}</div>}
            >
              {(logo) => (
                <img class="kn-hero-logo" src={logo()} alt={featured()?.title ?? session()?.session.app_name ?? ""} />
              )}
            </Show>
            <p class="kn-hero-line">
              <Show when={statusDot()}>{(dot) => <span class={dot()} />}</Show>
              {statusText()}
            </p>
            <div class="kn-hero-meta">
              <Show when={metaHours()}>{(h) => <span>{h()}</span>}</Show>
              <Show when={isFeaturedMissing()}>
                <span class="d-chip warn">Not on this PC</span>
              </Show>
            </div>

          <div class="kn-hero-acts">
            <Show
              when={!ScreenGuardStore.screenLost()}
              fallback={
                <button
                  type="button"
                  class="d-btn danger"
                  onClick={() => ScreenGuardStore.askClose()}
                >
                  <Square size={12} /> {PlainWords.screenLost.close}
                </button>
              }
            >
              <Show
                when={isRunning()}
                fallback={
                  <Show when={featured()}>
                    {(g) => (
                      <>
                        <button
                          type="button"
                          class={`d-btn ${g().exeExists ? "primary" : "ghost"}`}
                          onClick={() => void playOnPc(g())}
                        >
                          <Play size={14} /> Play on this PC
                        </button>
                        <button
                          type="button"
                          class="d-btn"
                          onClick={() => openGamePage(navigate, g().key)}
                        >
                          Game page
                        </button>
                      </>
                    )}
                  </Show>
                }
              >
                <button
                  type="button"
                  class="d-btn primary"
                  onClick={() => void showRunningProgram()}
                >
                  Show it
                </button>
                <Show when={featured()}>
                  {(g) => (
                    <button type="button" class="d-btn" onClick={() => openGamePage(navigate, g().key)}>
                      Game page
                    </button>
                  )}
                </Show>
                <button
                  type="button"
                  class="d-btn danger"
                  onClick={quitRunningGame}
                >
                  <Square size={12} /> Quit
                </button>
              </Show>
            </Show>
          </div>
          </div>
          <Show when={next().length > 0}>
            <div class="kn-next">
              <p>Also lately</p>
              <div>
                <For each={next()}>
                  {(g) => (
                    <button type="button" class="kn-cover" aria-label={`Open ${g.title}`} title={g.title} onClick={() => openGamePage(navigate, g.key)}>
                      <Show when={cover(g)}>{(src) => <img src={src()} alt="" />}</Show>
                    </button>
                  )}
                </For>
              </div>
            </div>
          </Show>
        </div>
        <Ridge />
      </section>
    </Show>
  );
}
