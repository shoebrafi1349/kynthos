import { createSignal, For, Show } from "solid-js";
import { Themes, currentTheme, iconColour, iconDesign } from "../../../api/theme/api";
import { Seg } from "../../../components/Kynthos/Parts";
import { iconDesigns, iconName, iconUrl } from "../../../types/appIcon";
import { CUSTOM_THEME, isThemeKey, kynthosThemes, type ColourPair } from "../../../types/theme";

/** A colour pair as a small landscape: the day sky, the two lines of the mountain and the night ground. */
function PairPicture(props: { pair: ColourPair }) {
  return (
    <svg viewBox="0 0 100 60" preserveAspectRatio="none" aria-hidden="true">
      <rect width="100" height="60" fill={props.pair.day[1]} />
      <path d="M0 30C14 29 22 10 34 10C46 10 48 27 62 27C78 27 82 36 100 30V60H0Z" fill={props.pair.day[2]} />
      <path d="M0 38C14 37 22 20 34 20C46 20 48 36 62 36C78 36 82 45 100 39V60H0Z" fill={props.pair.night[2]} />
      <path d="M0 46C14 45 22 30 34 30C46 30 48 44 62 44C78 44 82 53 100 47V60H0Z" fill={props.pair.night[3]} />
    </svg>
  );
}

/** Settings > Look: the phone app's eight colour pairs, the app icon, or two colours of your own. */
export default function LookSettings() {
  const own = Themes.ownColours();
  const [day, setDay] = createSignal(own.day);
  const [night, setNight] = createSignal(own.night);
  const isOwn = () => currentTheme() === CUSTOM_THEME;
  const follows = () => iconColour() === "";
  const iconPair = () => iconColour() || currentTheme();

  function pick(which: "day" | "night", hex: string) {
    if (which === "day") setDay(hex);
    else setNight(hex);
    if (isOwn()) void Themes.setOwnColours(day(), night());
  }

  return (
    <>
      <div class="d-card">
        <div class="d-title">Colours</div>
        <div class="d-small">
          The same eight as on your phone. Two opposite colours: day for what you press, night for what is chosen.
        </div>
        <div class="lk-pairs">
          <For each={kynthosThemes}>
            {(t) => (
              <button
                type="button"
                class={currentTheme() === t.key ? "on" : ""}
                aria-pressed={currentTheme() === t.key}
                onClick={() => void Themes.applyTheme(t.key)}
              >
                <PairPicture pair={t} />
                {t.name}
              </button>
            )}
          </For>
        </div>
      </div>

      <div class="d-card">
        <div class="d-title">App icon</div>
        <div class="d-small">On the window and near the clock. The desktop shortcut keeps the first one.</div>
        <div class="lk-icons">
          <For each={iconDesigns}>
            {(d) => (
              <button
                type="button"
                class={iconDesign() === d.id ? "on" : ""}
                aria-pressed={iconDesign() === d.id}
                onClick={() => void Themes.chooseIcon(d.id, iconColour())}
              >
                <img src={iconUrl(iconName(d.id, iconPair()))} alt="" />
                {d.name}
              </button>
            )}
          </For>
        </div>
        <Seg
          value={follows() ? "follow" : "pick"}
          options={[
            { label: "Follow the colours", value: "follow" },
            { label: "Pick one", value: "pick" },
          ]}
          onChange={(v) => void Themes.chooseIcon(iconDesign(), v === "follow" ? "" : isThemeKey(currentTheme()) ? currentTheme() : "ice")}
        />
        <Show when={!follows()}>
          <div class="lk-iconcolours" role="group" aria-label="Icon colours">
            <For each={kynthosThemes}>
              {(t) => (
                <button
                  type="button"
                  class={iconColour() === t.key ? "on" : ""}
                  aria-label={t.name}
                  aria-pressed={iconColour() === t.key}
                  title={t.name}
                  onClick={() => void Themes.chooseIcon(iconDesign(), t.key)}
                >
                  <img src={iconUrl(iconName(iconDesign(), t.key))} alt="" />
                </button>
              )}
            </For>
          </div>
        </Show>
      </div>

      <div class="d-card">
        <div class="d-title">Your own colours</div>
        <div class="d-small">
          Pick two colours: day for what you press, night for what is chosen. An icon that follows keeps Gold and ice.
        </div>
        <div class="lk-own">
          <label>
            <input type="color" value={day()} onChange={(e) => pick("day", e.currentTarget.value)} />
            Day colour
          </label>
          <label>
            <input type="color" value={night()} onChange={(e) => pick("night", e.currentTarget.value)} />
            Night colour
          </label>
          <button type="button" class={`d-btn ${isOwn() ? "" : "primary"}`} disabled={isOwn()} onClick={() => void Themes.setOwnColours(day(), night())}>
            {isOwn() ? "Your own colours are on" : "Use these two colours"}
          </button>
        </div>
      </div>
    </>
  );
}
