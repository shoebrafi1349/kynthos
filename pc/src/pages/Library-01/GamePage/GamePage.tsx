import { Ridge } from "../../../components/Kynthos/PageHead";
import { createEffect, createMemo, createSignal, on, onCleanup, onMount, Show } from "solid-js";
import { listen, type UnlistenFn } from "@tauri-apps/api/event";
import { useNavigate, useParams } from "@solidjs/router";
import { useToast } from "solid-notifications";
import { PlayApi } from "../../../api/play";
import { commands } from "../../../bindings";
import { KynthosStore, lastPlayed, playtime, type LibGame } from "../../../stores/kynthos";
import { StreamingStore } from "../../../stores/streaming";
import { escapeHtml } from "../../../helpers/html";
import { isMissingPromptVisible, missingGameMessage } from "../../../helpers/discoveryLogic";
import createBasicChoicePopup from "../../../Pop-Ups/Basic-Choice-PopUp/Basic-Choice-PopUp";
import { createGameActions } from "./useGameActions";
import MissingGameCard from "./MissingGameCard";
import PicturesCard from "./PicturesCard";
import StreamingCard from "./StreamingCard";
import NotOnHostCard from "./NotOnHostCard";
import OnThisPcCard from "./OnThisPcCard";
import AdvancedCard from "./AdvancedCard";
import ScreensCard from "./ScreensCard";
import SavesCard from "./SavesCard";
import StepsCard from "./StepsCard";
import { createPlay } from "./usePlay";
import "../../../styles/game-page.css";

function safeDecode(value: string): string {
  try {
    return decodeURIComponent(value);
  } catch {
    return value;
  }
}

/** A game's own page (round 60 prototype); shows hero, update card, 3-card row, and advanced card. */
export default function GamePage() {
  const params = useParams<{ key: string }>();
  const navigate = useNavigate();

  // Keys travel URL-encoded; accept both decoded and raw forms.
  const game = createMemo(() => {
    const raw = params.key;
    const decoded = safeDecode(raw);
    return KynthosStore.games().find((g) => g.key === raw || g.key === decoded) ?? null;
  });

  const back = () => navigate("/");

  return (
    <div class="d-body">
      <Show when={game()} fallback={<NotFound loaded={KynthosStore.games().length > 0} />}>
        {(g) => <Content game={g()} leave={back} />}
      </Show>
    </div>
  );
}

function NotFound(props: { loaded: boolean }) {
  return <div class="d-empty">{props.loaded ? "This game is no longer in the library." : "Loading..."}</div>;
}

function Content(props: { game: LibGame; leave: () => void }) {
  const g = () => props.game;
  const navigate = useNavigate();
  const { notify } = useToast();
  const actions = createGameActions(g, props.leave);
  const stat = () => KynthosStore.statsFor(g().uuid);
  const [keptLocal, setKeptLocal] = createSignal(false);

  createEffect(
    on(
      () => [g().key, g().exeExists, g().kept] as const,
      ([, exeExists, kept]) => {
        if (exeExists || kept) setKeptLocal(false);
      },
    ),
  );

  onMount(() => {
    let unlisten: UnlistenFn | null = null;
    void listen("library::changed", () => {
      void StreamingStore.refresh();
      void KynthosStore.refreshDownloaded();
    }).then((fn) => {
      unlisten = fn;
    });
    onCleanup(() => {
      unlisten?.();
    });
  });

  const session = () => KynthosStore.session();
  const isRunningOnThisPc = () => {
    const s = session();
    if (!s) return false;
    if (s.game_key && s.game_key === g().key) return true;
    if (g().uuid && s.session.app_uuid === g().uuid) return true;
    return false;
  };

  const otherRunningGame = () => {
    const s = session();
    if (!s) return null;
    if (isRunningOnThisPc()) return null;
    return s.session.app_name || "Another game";
  };

  // Re-read when the game starts or stops, or the save backup changes elsewhere on the page.
  const play = createPlay(
    () => g().key,
    () => `${isRunningOnThisPc()}|${actions.row()?.save_backup_folder ?? ""}`,
  );

  async function playOnPc() {
    if (!g().exeExists) {
      notify(missingGameMessage(g().title), { type: "error" });
      return;
    }
    const other = otherRunningGame();
    if (other) {
      notify(`${other} is running. Quit it first.`, { type: "info" });
      return;
    }
    notify(`Starting ${g().title} on this PC`, { type: "info" });
    try {
      const res = await commands.launchGame(g().key);
      if (res.status === "error") {
        notify(res.error.message, { type: "error" });
      }
    } catch (e) {
      notify(String(e), { type: "error" });
    }
    setTimeout(() => void KynthosStore.refreshSession(), 1500);
    setTimeout(() => void KynthosStore.refreshSession(), 4000);
  }

  async function showIt() {
    const r = actions.row();
    const exe = g().installed?.executable_info?.executable_path || r?.cmd || "";
    if (!exe) {
      notify("Could not find the program path to focus.", { type: "info" });
      return;
    }
    try {
      const res = await commands.kynthosFocusProgram(exe);
      if (res.status === "error") {
        notify(res.error, { type: "error" });
      }
    } catch (e) {
      notify(String(e), { type: "error" });
    }
  }

  function quitGame() {
    createBasicChoicePopup({
      action: async () => {
        try {
          const res = await commands.apolloEndSession();
          if (res.status === "error") {
            notify(res.error.message, { type: "error" });
            return;
          }
          notify(`${g().title} closed`, { type: "success" });
          await KynthosStore.refreshSession();
        } catch (e) {
          notify(String(e), { type: "error" });
        }
      },
      cancelLabel: "Cancel",
      confirmLabel: "Quit",
      infoMessage: `Close ${escapeHtml(g().title)}?`,
      infoTitle: `Quit ${g().title}?`,
    });
  }

  const sourceText = () =>
    g().installed ? "Found on this PC" : g().key.startsWith("apollo:") ? "Streaming host" : "Added by you";
  const hoursPlayed = () => (stat()?.total_seconds ? playtime(stat()!.total_seconds) : "0 h played");
  const lastPlayedText = () => (stat()?.last_played ? `last ${lastPlayed(stat()!.last_played)}` : "never played");

  const heroSrc = () => KynthosStore.artFor(g().key, "hero")();
  const coverSrc = () => KynthosStore.artFor(g().key, "portrait")() || g().fallback || null;
  const logoSrc = () => KynthosStore.artFor(g().key, "logo")();

  return (
    <div class="gp">
      <section class={`kn-hero ${!g().exeExists && !isRunningOnThisPc() ? "missing" : ""}`}>
        <Show when={heroSrc()}>{(src) => <img class="kn-hero-bg" src={src()} alt="" />}</Show>
        <div class="kn-hero-top left">
          <button type="button" class="d-btn" onClick={() => navigate("/")}>
            ‹ Play
          </button>
        </div>
        <div class="kn-hero-in">
          <Show when={coverSrc()}>
            {(src) => (
              <div class="kn-cover">
                <img src={src()} alt="" />
              </div>
            )}
          </Show>
          <div class="kn-hero-text">
          <Show when={logoSrc()} fallback={<div class="kn-hero-title">{g().title}</div>}>
            {(l) => <img class="kn-hero-logo" src={l()} alt={g().title} />}
          </Show>
          <Show when={isRunningOnThisPc()}>
            <p class="kn-hero-line">
              <span class="d-dot" />
              Running on this PC
            </p>
          </Show>
          <div class="kn-hero-meta" style={{ "margin-top": "10px" }}>
            <span>{hoursPlayed()}</span>
            <span>{lastPlayedText()}</span>
            <span>{sourceText()}</span>
            <Show when={!g().exeExists && !isRunningOnThisPc()}>
              <span class="d-chip warn">Not on this PC</span>
            </Show>
          </div>
          <div class="kn-hero-acts">
            <Show
              when={isRunningOnThisPc()}
              fallback={
                <>
                  <button class={`d-btn ${g().exeExists ? "primary" : "ghost"}`} onClick={() => void playOnPc()}>
                    ▶ Play on this PC
                  </button>
                  <button class="d-btn" onClick={() => void actions.streamTo()}>
                    Play on the TV or phone
                  </button>
                </>
              }
            >
              <button class="d-btn primary" onClick={() => void showIt()}>
                Show it
              </button>
              <button class="d-btn danger" onClick={() => void quitGame()}>
                Quit
              </button>
            </Show>
          </div>
          </div>
        </div>
        <Ridge />
      </section>

      <Show when={isMissingPromptVisible(g()) && !keptLocal()}>
        <MissingGameCard
          game={g()}
          onKept={() => setKeptLocal(true)}
          onRemoved={props.leave}
        />
      </Show>

      <Show when={actions.qr()}>
        {(svg) => (
          <div class="d-card d-row" style={{ gap: "16px", "margin-bottom": "14px" }}>
            <div class="d-qr" innerHTML={svg()} />
            <div class="d-tiny" style={{ "line-height": "1.5" }}>
              Scan with Kynthos on the phone or TV: it opens {g().title} and starts the stream.
            </div>
          </div>
        )}
      </Show>

      <div class="gp-cols3">
        <PicturesCard game={g()} />
        <Show when={g().uuid} fallback={<NotOnHostCard game={g()} add={actions.addToApollo} />}>
          <StreamingCard actions={actions} />
        </Show>
        <OnThisPcCard game={g()} actions={actions} />
      </div>

      <div class="gp-cols2">
        <div class="gp-stack">
          <SavesCard
            play={play}
            title={g().title}
            chooseFolder={() => actions.toggleBackup(true).then(() => play.run(PlayApi.view))}
            changed={() => void play.run(PlayApi.view)}
          />
          <ScreensCard play={play} />
        </div>
        <StepsCard
          play={play}
          onBackupFirst={(on) => actions.switchBackup(on, !!play.view()?.has_save_folder)}
        />
      </div>

      <AdvancedCard game={g()} actions={actions} />
    </div>
  );
}
