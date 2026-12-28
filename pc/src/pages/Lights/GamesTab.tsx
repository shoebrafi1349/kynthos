import { createSignal, For, Show, type JSX } from "solid-js";
import type { GameLightMode, GameLightPref, LightsState } from "../../api/lights/types";
import { DEFAULT_LIGHT_COLOR, profileNameFor } from "../../api/lights/logic";
import { KynthosStore, type LibGame } from "../../stores/kynthos";
import { StreamingStore } from "../../stores/streaming";
import { LightsStore } from "../../stores/lights";
import { Drawer, Seg, Toggle } from "../../components/Kynthos/Parts";
import ColorPicker from "./ColorPicker";

const MODE_OPTIONS: { label: string; value: GameLightMode }[] = [
  { label: "From art", value: "auto" },
  { label: "My colour", value: "custom" },
  { label: "Profile", value: "profile" },
  { label: "Off", value: "off" },
];

type LinkedLightFields = {
  light_color?: string | null;
  light_mode?: GameLightMode | null;
  light_profile_id?: string | null;
  lights_enabled?: boolean;
};

export default function GamesTab(props: { state: LightsState }): JSX.Element {
  const [pickingGame, setPickingGame] = createSignal<{
    key: string;
    title: string;
    color: string;
  } | null>(null);

  const s = () => props.state;
  const games = () => KynthosStore.games();
  const disabled = () => !s().openrgb_installed;

  function prefFor(gameKey: string): GameLightPref {
    const local = LightsStore.gamePrefs()[gameKey];
    if (local) return local;
    const linked = StreamingStore.get(gameKey) as LinkedLightFields | undefined;
    const mode: GameLightMode =
      linked?.light_mode ??
      (linked?.lights_enabled === false ? "off" : "auto");
    return {
      color: linked?.light_color ?? null,
      mode,
      profile_id: linked?.light_profile_id ?? null,
    };
  }

  function ruleSummary(pref: GameLightPref): string {
    if (pref.mode === "off") return "Lights stay on schedule";
    if (pref.mode === "custom") {
      return `My colour (${pref.color ?? DEFAULT_LIGHT_COLOR})`;
    }
    if (pref.mode === "profile") {
      const pid = pref.profile_id ?? s().default_profile_id;
      return `Profile: ${profileNameFor(pid, s().profiles)}`;
    }
    return pref.color ? `From art (${pref.color})` : "Colour from game art";
  }

  function handleMode(game: LibGame, mode: GameLightMode) {
    const cur = prefFor(game.key);
    if (mode === "custom") {
      const color = cur.color ?? DEFAULT_LIGHT_COLOR;
      void LightsStore.setGameLight(game.key, { color, mode: "custom" });
      setPickingGame({ color, key: game.key, title: game.title });
      return;
    }
    if (mode === "profile") {
      const profile_id =
        cur.profile_id ?? s().profiles[0]?.id ?? s().default_profile_id;
      void LightsStore.setGameLight(game.key, { mode: "profile", profile_id });
      return;
    }
    void LightsStore.setGameLight(game.key, { mode });
  }

  return (
    <div class="lg-stack">
      <div class={`d-card d-row d-between ${disabled() ? "lg-dim" : ""}`}>
        <div class="d-grow">
          <div class="d-title">Match game colours while streaming</div>
          <div class="d-tiny">
            When a game starts streaming, lights follow its rule below. Your schedule returns when you quit.
          </div>
        </div>
        <Toggle
          on={s().games_auto}
          onChange={(enabled) => void LightsStore.setGamesAuto(enabled)}
          disabled={disabled()}
          label="Match game colours while streaming"
        />
      </div>

      <Show
        when={games().length > 0}
        fallback={
          <div class="d-card d-empty">
            No games in your library yet. Add games in Play to pick colours for them here.
          </div>
        }
      >
        <div class={`lg-stack ${disabled() ? "lg-dim" : ""}`} style={{ gap: "10px" }}>
          <For each={games()}>
            {(game) => {
              const artUrl = KynthosStore.artFor(game.key, "landscape");
              const imgSrc = () => artUrl() || game.fallback || "";
              const pref = () => prefFor(game.key);
              const isLive = () => KynthosStore.isLive(game.uuid);

              return (
                <div class="d-card lg-game-row">
                  <div class="lg-game-art">
                    <Show when={imgSrc()} fallback={<span>No art</span>}>
                      {(src) => <img src={src()} alt={game.title} />}
                    </Show>
                  </div>

                  <div class="d-grow" style={{ "min-width": "160px" }}>
                    <div class="d-row" style={{ gap: "8px" }}>
                      <span class="d-small" style={{ "font-weight": "600" }}>
                        {game.title}
                      </span>
                      <Show when={isLive()}>
                        <span class="d-chip ok">Streaming now</span>
                      </Show>
                    </div>
                    <div class="d-tiny">{ruleSummary(pref())}</div>
                  </div>

                  <div class="d-row" style={{ "flex-wrap": "wrap", gap: "8px" }}>
                    <Seg
                      value={pref().mode}
                      options={MODE_OPTIONS}
                      onChange={(mode) => handleMode(game, mode)}
                    />
                    <Show when={pref().mode === "custom"}>
                      <button
                        type="button"
                        class="d-btn sm ghost"
                        aria-label={`Pick colour for ${game.title}`}
                        onClick={() =>
                          setPickingGame({
                            color: pref().color ?? DEFAULT_LIGHT_COLOR,
                            key: game.key,
                            title: game.title,
                          })
                        }
                      >
                        <span
                          class="lg-dot"
                          style={{
                            background: pref().color ?? DEFAULT_LIGHT_COLOR,
                          }}
                        />
                        <span class="d-mono">
                          {pref().color ?? DEFAULT_LIGHT_COLOR}
                        </span>
                      </button>
                    </Show>
                    <Show when={pref().mode === "profile"}>
                      <select
                        class="d-input"
                        style={{ height: "32px", width: "auto" }}
                        aria-label={`Profile for ${game.title}`}
                        value={pref().profile_id ?? s().default_profile_id}
                        onChange={(e) =>
                          void LightsStore.setGameLight(game.key, {
                            mode: "profile",
                            profile_id: e.currentTarget.value,
                          })
                        }
                      >
                        <For each={s().profiles}>
                          {(p) => <option value={p.id}>{p.name}</option>}
                        </For>
                      </select>
                    </Show>
                  </div>
                </div>
              );
            }}
          </For>
        </div>
      </Show>

      <Show when={pickingGame()}>
        {(target) => (
          <Drawer
            label={`Pick colour for ${target().title}`}
            width="420px"
            onClose={() => setPickingGame(null)}
          >
            <ColorPicker
              initialColor={target().color}
              title={`Colour for ${target().title}`}
              previewLook={(hex) => ({
                brightness: Math.max(s().now?.brightness ?? 100, 1),
                effect: "still",
                parts: { default: { colors: [hex], on: true } },
                speed: 50,
                wave_style: null,
              })}
              onCancel={() => setPickingGame(null)}
              onConfirm={(hex) => {
                void LightsStore.setGameLight(target().key, {
                  color: hex,
                  mode: "custom",
                });
                setPickingGame(null);
              }}
            />
          </Drawer>
        )}
      </Show>
    </div>
  );
}
