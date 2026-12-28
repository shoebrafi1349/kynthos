import { createSignal, For, onCleanup, onMount, Show, type JSX } from "solid-js";
import { useNavigate } from "@solidjs/router";
import type { City } from "../../api/lights/types";
import { LightsStore } from "../../stores/lights";
import "../../styles/lights.css";

const SEARCH_DEBOUNCE_MS = 220;

export default function LightsDaylight(): JSX.Element {
  const navigate = useNavigate();
  const [query, setQuery] = createSignal("");
  const [matches, setMatches] = createSignal<City[]>([]);
  const [searching, setSearching] = createSignal(false);
  const [localError, setLocalError] = createSignal<string | null>(null);
  let debounceTimer: number | undefined;
  let searchSeq = 0;

  onMount(() => {
    LightsStore.init();
    onCleanup(() => {
      if (debounceTimer !== undefined) window.clearTimeout(debounceTimer);
      LightsStore.dispose();
    });
  });

  const daylight = () => LightsStore.state()?.daylight;

  function handleSearchInput(val: string) {
    setQuery(val);
    setLocalError(null);
    if (debounceTimer !== undefined) window.clearTimeout(debounceTimer);
    const trimmed = val.trim();
    if (!trimmed) {
      setMatches([]);
      setSearching(false);
      return;
    }
    setSearching(true);
    const seq = ++searchSeq;
    debounceTimer = window.setTimeout(async () => {
      const list = await LightsStore.searchCities(trimmed);
      if (seq !== searchSeq) return;
      setMatches(list.slice(0, 20));
      setSearching(false);
    }, SEARCH_DEBOUNCE_MS);
  }

  async function pickCity(city: City) {
    setLocalError(null);
    const ok = await LightsStore.setDaylight(city.id);
    if (!ok) {
      setLocalError(LightsStore.error() ?? "Could not save that city.");
      return;
    }
    setQuery("");
    setMatches([]);
  }

  const sunLine = () => {
    const d = daylight();
    if (!d?.city_name) {
      return "Pick a city so sunset and sunrise schedules use your local daylight.";
    }
    return `Today: sunrise ${d.sunrise ?? "--:--"}, sunset ${d.sunset ?? "--:--"}`;
  };

  return (
    <div class="sp-card">
      <div class="sp-card-title">
        <h3>Lights</h3>
        <button
          type="button"
          class="d-link"
          onClick={() => navigate("/lights")}
        >
          Open Lights ›
        </button>
      </div>

      <div class="sp-row">
        <div>
          Daylight city
          <small>{sunLine()}</small>
        </div>
        <span class="sp-v">
          {daylight()?.city_name ?? "Not set"}
        </span>
      </div>

      <div class="d-field" style={{ "margin-top": "8px" }}>
        <label for="lights-city-search">Change daylight city</label>
        <input
          id="lights-city-search"
          type="search"
          class="d-input"
          placeholder="Search city..."
          value={query()}
          onInput={(e) => handleSearchInput(e.currentTarget.value)}
        />
      </div>

      <Show when={localError()}>
        {(msg) => (
          <div class="d-tiny" style={{ color: "var(--d-warn)", "margin-top": "6px" }}>
            {msg()}
          </div>
        )}
      </Show>

      <Show when={searching()}>
        <div class="d-tiny" style={{ "margin-top": "6px" }}>Searching...</div>
      </Show>

      <Show when={!searching() && query().trim().length > 0 && matches().length === 0}>
        <div class="d-tiny" style={{ "margin-top": "6px" }}>
          No matching cities found.
        </div>
      </Show>

      <Show when={matches().length > 0}>
        <div class="lg-city-list" role="listbox" aria-label="Matching cities">
          <For each={matches()}>
            {(city) => (
              <button
                type="button"
                class="lg-city-btn"
                onClick={() => void pickCity(city)}
              >
                <span>{city.name}</span>
                <span class="d-tiny">{city.country}</span>
              </button>
            )}
          </For>
        </div>
      </Show>
    </div>
  );
}
