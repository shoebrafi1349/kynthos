import PageHead from "../../components/Kynthos/PageHead";
import { createMemo, createSignal, For, onMount, Show } from "solid-js";
import { KynthosStore, type LibGame } from "../../stores/kynthos";
import { AppsStore } from "../../stores/apps";
import { openAddGame } from "../../components/AddGame/openAddGame";
import { appRowsWithoutGames } from "../../helpers/appRows";
import { Seg } from "../../components/Kynthos/Parts";
import PendingExeBanner from "../Library-01/Streaming/PendingExeBanner";
import FoundGamesCard from "./FoundGamesCard";
import PlayHero from "./PlayHero";
import GameTile from "./GameTile";
import AppsTab from "./AppsTab";
import BulkEditBar from "./BulkEditBar";
import ManageCollectionsModal from "./ManageCollectionsModal";
import "../../styles/play.css";

export type PlayTab = "games" | "apps";
export type PlaySort = "recent" | "alpha" | "played";

/** Module-level signals so active tab, sort and collection filter persist across navigation. */
const [playTab, setPlayTab] = createSignal<PlayTab>("games");
const [playSort, setPlaySort] = createSignal<PlaySort>("recent");
const [activeCollection, setActiveCollection] = createSignal<string>("all");

export default function Play() {
  const [bulkMode, setBulkMode] = createSignal(false);
  const [selectedKeys, setSelectedKeys] = createSignal<Set<string>>(new Set());
  const [manageOpen, setManageOpen] = createSignal(false);

  onMount(() => {
    void KynthosStore.refreshSession();
    void KynthosStore.refreshStats();
    void KynthosStore.refreshCollections();
    void AppsStore.refresh();
  });

  const activeCollectionId = createMemo(() => {
    const id = activeCollection();
    if (id === "all") return "all";
    return KynthosStore.collections().some((c) => c.id === id) ? id : "all";
  });

  const selectedList = createMemo(() => Array.from(selectedKeys()));

  function toggleBulkMode() {
    if (bulkMode()) {
      setBulkMode(false);
      setSelectedKeys(new Set<string>());
    } else {
      setBulkMode(true);
    }
  }

  function toggleSelect(key: string) {
    setSelectedKeys((prev) => {
      const next = new Set(prev);
      if (next.has(key)) next.delete(key);
      else next.add(key);
      return next;
    });
  }

  function selectAll() {
    setSelectedKeys(new Set(sortedGames().map((g) => g.key)));
  }

  function clearSelection() {
    setSelectedKeys(new Set<string>());
  }

  const games = () => KynthosStore.games();
  /** As many as the tab shows, not every entry on the host. */
  const appCount = createMemo(() => {
    const uuids = new Set(games().flatMap((g) => (g.uuid ? [g.uuid] : [])));
    return appRowsWithoutGames(AppsStore.rows(), uuids).length;
  });

  const statsMap = createMemo(() => {
    const map = new Map<string, { total_seconds: number; last_played: string }>();
    for (const s of KynthosStore.stats()) {
      map.set(s.app_uuid, { total_seconds: s.total_seconds, last_played: s.last_played });
    }
    return map;
  });

  const sortedGames = createMemo<LibGame[]>(() => {
    const collId = activeCollectionId();
    const coll =
      collId === "all" ? null : KynthosStore.collections().find((c) => c.id === collId) ?? null;
    const allowed = coll ? new Set(coll.game_keys) : null;
    const list = allowed ? games().filter((g) => allowed.has(g.key)) : [...games()];
    const sm = statsMap();
    const sort = playSort();

    if (sort === "recent") {
      list.sort((a, b) => {
        const statA = a.uuid ? sm.get(a.uuid) : undefined;
        const statB = b.uuid ? sm.get(b.uuid) : undefined;
        const timeA = statA?.last_played ?? "";
        const timeB = statB?.last_played ?? "";
        if (timeA && !timeB) return -1;
        if (!timeA && timeB) return 1;
        if (timeA && timeB) {
          const cmp = timeB.localeCompare(timeA);
          if (cmp !== 0) return cmp;
        }
        return a.title.localeCompare(b.title);
      });
    } else if (sort === "alpha") {
      list.sort((a, b) => a.title.localeCompare(b.title));
    } else if (sort === "played") {
      list.sort((a, b) => {
        const secA = (a.uuid ? sm.get(a.uuid)?.total_seconds : 0) ?? 0;
        const secB = (b.uuid ? sm.get(b.uuid)?.total_seconds : 0) ?? 0;
        if (secB !== secA) return secB - secA;
        return a.title.localeCompare(b.title);
      });
    }
    return list;
  });

  const TopActions = () => (
    <>
      <Show when={playTab() === "games"}>
        <button
          type="button"
          class={`d-btn ${bulkMode() ? "primary" : ""}`}
          onClick={toggleBulkMode}
        >
          {bulkMode() ? `Done (${selectedList().length})` : "Select"}
        </button>
      </Show>
      <button type="button" class="d-btn" onClick={() => openAddGame()}>
        + Add a game
      </button>
    </>
  );

  return (
    <div class="d-body">
      <PlayHero actions={<TopActions />} fallback={<PageHead title="Play" time="dusk"><TopActions /></PageHead>} />

      <div class="pl-tabs">
        <Seg
          value={playTab()}
          options={[
            { value: "games", label: `Games ${games().length}` },
            { value: "apps", label: `Desktop and apps ${appCount()}` },
          ]}
          onChange={(tab) => setPlayTab(tab)}
        />
        <div class="pl-tabs-right">
          <Seg
            value={playSort()}
            options={[
              { value: "recent", label: "Recent" },
              { value: "alpha", label: "A to Z" },
              { value: "played", label: "Most played" },
            ]}
            onChange={(val) => setPlaySort(val)}
          />
        </div>
      </div>

      <Show
        when={playTab() === "games"}
        fallback={<AppsTab />}
      >
        <div class="pl-chips" role="group" aria-label="Collections">
          <button
            type="button"
            class={`pl-coll-chip ${activeCollectionId() === "all" ? "on" : ""}`}
            onClick={() => setActiveCollection("all")}
          >
            <span>All</span>
            <span class="pl-coll-count">{games().length}</span>
          </button>
          <For each={KynthosStore.collections()}>
            {(c) => (
              <button
                type="button"
                class={`pl-coll-chip ${activeCollectionId() === c.id ? "on" : ""}`}
                onClick={() => setActiveCollection(c.id)}
              >
                <span class="pl-coll-dot" style={{ background: c.color }} />
                <span>{c.name}</span>
                <span class="pl-coll-count">{c.count}</span>
              </button>
            )}
          </For>
          <button type="button" class="pl-coll-manage" onClick={() => setManageOpen(true)}>
            Manage collections
          </button>
        </div>

        <FoundGamesCard />
        <PendingExeBanner />

        <Show when={bulkMode()}>
          <div class="pl-select-bar">
            <span>{selectedList().length} selected</span>
            <div class="pl-select-bar-actions">
              <button type="button" class="d-btn sm" onClick={selectAll}>
                Select all
              </button>
              <button type="button" class="d-btn sm" onClick={clearSelection}>
                Clear
              </button>
            </div>
          </div>
        </Show>

        <Show
          when={sortedGames().length > 0}
          fallback={
            <Show
              when={games().length > 0}
              fallback={
                <div class="d-empty">
                  <div>No games in your library yet.</div>
                  <button type="button" class="d-btn primary" onClick={() => openAddGame()}>
                    + Add a game
                  </button>
                </div>
              }
            >
              <div class="d-empty">
                <div>No games in this collection yet.</div>
                <button type="button" class="d-btn" onClick={() => setManageOpen(true)}>
                  Manage collections
                </button>
              </div>
            </Show>
          }
        >
          <div class="pl-grid">
            <For each={sortedGames()}>
              {(game) => (
                <GameTile
                  game={game}
                  bulkMode={bulkMode()}
                  selected={selectedKeys().has(game.key)}
                  collections={KynthosStore.collectionsFor(game.key)}
                  onToggleSelect={() => toggleSelect(game.key)}
                />
              )}
            </For>
          </div>
        </Show>

        <Show when={bulkMode()}>
          <BulkEditBar
            selectedKeys={selectedList()}
            onApplied={() => {
              setBulkMode(false);
              clearSelection();
            }}
          />
        </Show>
      </Show>

      <Show when={manageOpen()}>
        <ManageCollectionsModal close={() => setManageOpen(false)} />
      </Show>
    </div>
  );
}
