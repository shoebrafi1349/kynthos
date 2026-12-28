import { createSignal, For, onCleanup, onMount, Show } from "solid-js";
import { useNavigate } from "@solidjs/router";
import { Search } from "lucide-solid";
import { commands, type SearchHitDto } from "../../bindings";
import { KynthosStore, playtime } from "../../stores/kynthos";
import { openGamePage } from "../../pages/Library-01/libraryView";
import { highlightParts } from "../../helpers/highlight";
import "../../styles/shell-search.css";

const SEARCH_LIMIT = 40;
const DEBOUNCE_MS = 120;

type Selectable = { kind: "mine"; hit: SearchHitDto };

export default function GlobalSearch() {
  const navigate = useNavigate();
  const [term, setTerm] = createSignal("");
  const [hits, setHits] = createSignal<SearchHitDto[]>([]);
  const [open, setOpen] = createSignal(false);
  const [selectedIndex, setSelectedIndex] = createSignal(-1);

  let timer: number | undefined;
  let inputRef: HTMLInputElement | undefined;
  let wrapRef: HTMLDivElement | undefined;

  const mineHits = () => hits().filter((h) => h.source === "mine");

  const selectables = (): Selectable[] => {
    const list: Selectable[] = [];
    for (const hit of mineHits()) {
      list.push({ kind: "mine", hit });
    }
    return list;
  };

  onMount(() => {
    const onKey = (e: KeyboardEvent) => {
      const active = document.activeElement;
      const inInput =
        active instanceof HTMLInputElement ||
        active instanceof HTMLTextAreaElement ||
        (active instanceof HTMLElement && active.isContentEditable);

      if ((e.ctrlKey || e.metaKey) && (e.key === "k" || e.key === "K")) {
        e.preventDefault();
        inputRef?.focus();
        inputRef?.select();
        if (term().trim()) setOpen(true);
        return;
      }

      if (e.key === "/" && !inInput && !e.ctrlKey && !e.altKey && !e.metaKey) {
        e.preventDefault();
        inputRef?.focus();
        inputRef?.select();
        if (term().trim()) setOpen(true);
      }
    };

    const onPointerDown = (e: PointerEvent) => {
      if (!wrapRef?.contains(e.target as Node)) {
        close();
      }
    };

    window.addEventListener("keydown", onKey);
    document.addEventListener("pointerdown", onPointerDown);

    onCleanup(() => {
      window.removeEventListener("keydown", onKey);
      document.removeEventListener("pointerdown", onPointerDown);
      if (timer !== undefined) clearTimeout(timer);
    });
  });

  function close() {
    setOpen(false);
    setSelectedIndex(-1);
  }

  function onInput(value: string) {
    setTerm(value);
    setSelectedIndex(-1);
    if (timer !== undefined) clearTimeout(timer);

    const q = value.trim();
    if (!q) {
      setHits([]);
      setOpen(false);
      return;
    }

    setOpen(true);
    timer = window.setTimeout(async () => {
      try {
        const res = await commands.searchGames(q, SEARCH_LIMIT);
        if (res.status === "ok") {
          setHits(res.data.hits);
        } else {
          setHits([]);
        }
      } catch {
        setHits([]);
      }
    }, DEBOUNCE_MS);
  }

  function choose(target: Selectable) {
    if (target.hit.game_key) {
      openGamePage(navigate, target.hit.game_key);
    }
    close();
  }

  function handleKeyDown(e: KeyboardEvent) {
    if (e.key === "Escape") {
      e.preventDefault();
      close();
      inputRef?.blur();
      return;
    }

    const items = selectables();
    if (e.key === "ArrowDown") {
      e.preventDefault();
      if (items.length === 0) return;
      setSelectedIndex((prev) => (prev + 1 >= items.length ? 0 : prev + 1));
      return;
    }

    if (e.key === "ArrowUp") {
      e.preventDefault();
      if (items.length === 0) return;
      setSelectedIndex((prev) => (prev <= 0 ? items.length - 1 : prev - 1));
      return;
    }

    if (e.key === "Enter") {
      e.preventDefault();
      if (items.length === 0) return;
      const idx = selectedIndex();
      const target = idx >= 0 && idx < items.length ? items[idx] : items[0];
      if (target) choose(target);
    }
  }

  function gameHours(gameKey: string | null): string {
    if (!gameKey) return "";
    const game = KynthosStore.games().find((g) => g.key === gameKey);
    if (!game) return "";
    const stat = (game.uuid ? KynthosStore.statsFor(game.uuid) : undefined) ??
      KynthosStore.stats().find((s) => s.app_name === game.title);
    if (stat && stat.total_seconds > 0) {
      return playtime(stat.total_seconds);
    }
    return "";
  }

  return (
    <div class="gs-wrap" ref={wrapRef}>
      <div class="gs-box">
        <span class="gs-icon">
          <Search size={14} />
        </span>
        <input
          ref={inputRef}
          class="gs-input"
          value={term()}
          placeholder="Search your games"
          autocomplete="off"
          onInput={(e) => onInput(e.currentTarget.value)}
          onFocus={() => {
            if (term().trim()) setOpen(true);
          }}
          onKeyDown={handleKeyDown}
          aria-label="Search your games"
        />
        <Show when={!term()}>
          <span class="gs-kbd">/</span>
        </Show>
      </div>

      <Show when={open() && term().trim()}>
        <div class="gs-popover">
          <div class="gs-head">
            <span>Your games</span>
            <span>{mineHits().length}</span>
          </div>
          <Show when={mineHits().length > 0} fallback={<div class="gs-empty">None of your games.</div>}>
            <For each={mineHits()}>
              {(hit, i) => {
                const art = () => (hit.game_key ? KynthosStore.artFor(hit.game_key, "portrait")() : null);
                const fallback = () => {
                  if (!hit.game_key) return null;
                  return KynthosStore.games().find((g) => g.key === hit.game_key)?.fallback || null;
                };
                const sub = () => gameHours(hit.game_key);
                return (
                  <button
                    type="button"
                    class={`gs-row ${selectedIndex() === i() ? "sel" : ""}`}
                    onClick={() => choose({ kind: "mine", hit })}
                    onMouseEnter={() => setSelectedIndex(i())}
                  >
                    <Show when={art() || fallback()} fallback={<span class="gs-noimg">◇</span>}>
                      {(src) => <img src={src()} class="gs-thumb" alt="" />}
                    </Show>
                    <div class="gs-info">
                      <div class="gs-title">
                        <For each={highlightParts(hit.title, hit.ranges)}>
                          {(part) => (
                            <Show when={part.hit} fallback={<span>{part.text}</span>}>
                              <mark>{part.text}</mark>
                            </Show>
                          )}
                        </For>
                      </div>
                      <Show when={sub()}>
                        {(text) => <small class="gs-sub">{text()}</small>}
                      </Show>
                    </div>
                  </button>
                );
              }}
            </For>
          </Show>
        </div>
      </Show>
    </div>
  );
}
