import { createMemo, For, Show } from "solid-js";
import { useNavigate } from "@solidjs/router";
import { KynthosStore, lastPlayed, type LibGame } from "../../stores/kynthos";
import type { CollectionView } from "../../bindings";
import { openGamePage } from "../Library-01/libraryView";

function titleTint(title: string): string {
  let h = 0;
  for (let i = 0; i < title.length; i++) {
    h = (h * 31 + title.charCodeAt(i)) % 360;
  }
  return `linear-gradient(135deg, hsl(${h}, 45%, 26%), hsl(${(h + 50) % 360}, 40%, 12%))`;
}

/** One game tile in the Play page grid. */
export default function GameTile(props: {
  game: LibGame;
  bulkMode?: boolean;
  selected?: boolean;
  collections?: CollectionView[];
  onToggleSelect?: () => void;
}) {
  const tileCollections = () => props.collections ?? KynthosStore.collectionsFor(props.game.key);
  const activate = () => {
    if (props.bulkMode) {
      props.onToggleSelect?.();
    } else {
      openGamePage(navigate, props.game.key);
    }
  };
  const navigate = useNavigate();
  const artUrl = KynthosStore.artFor(props.game.key, "portrait");
  const poster = () => artUrl() || props.game.fallback || null;
  const isLive = () => KynthosStore.isLive(props.game.uuid);
  const isMissing = () => !props.game.exeExists;

  const subLine = createMemo(() => {
    const st = props.game.uuid ? KynthosStore.statsFor(props.game.uuid) : undefined;
    if (!st || !st.last_played) return "never played";
    const hours = Math.round(st.total_seconds / 3600);
    const last = lastPlayed(st.last_played);
    return `${hours} h, ${last}`;
  });

  return (
    <div
      class={`pl-tile ${isMissing() ? "missing" : ""} ${props.selected ? "selected" : ""}`}
      onClick={activate}
      role="button"
      tabindex={0}
      aria-pressed={props.bulkMode ? Boolean(props.selected) : undefined}
      onKeyDown={(e) => {
        if (e.key === "Enter" || e.key === " ") {
          e.preventDefault();
          activate();
        }
      }}
    >
      <div class="pl-tile-art">
        <Show when={props.bulkMode}>
          <span class={`pl-tile-check ${props.selected ? "on" : ""}`} aria-hidden="true">
            {props.selected ? "✓" : ""}
          </span>
        </Show>
        <Show
          when={poster()}
          fallback={
            <div class="pl-tile-ph" style={{ background: titleTint(props.game.title) }}>
              <b>{props.game.title}</b>
            </div>
          }
        >
          {(src) => <img class="pl-tile-img" src={src()} alt={props.game.title} />}
        </Show>
        <Show when={isLive()}>
          <span class="pl-tile-badge live">Running</span>
        </Show>
        <Show when={!isLive() && isMissing()}>
          <span class="d-chip warn pl-tile-missing">Not on this PC</span>
        </Show>
      </div>
      <div class="pl-tile-name" title={props.game.title}>
        {props.game.title}
      </div>
      <span class="pl-tile-sub">
        <Show when={tileCollections().length > 0}>
          <span class="pl-tile-dots" aria-hidden="true">
            <For each={tileCollections().slice(0, 4)}>
              {(c) => <span class="pl-coll-dot" style={{ background: c.color }} title={c.name} />}
            </For>
          </span>
        </Show>
        <span>{subLine()}</span>
      </span>
    </div>
  );
}
