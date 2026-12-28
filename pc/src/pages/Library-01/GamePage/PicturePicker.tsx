import { createEffect, createMemo, createSignal, For, onCleanup, onMount, Show } from "solid-js";
import { Portal } from "solid-js/web";
import { X } from "lucide-solid";
import { useToast } from "solid-notifications";
import { Apollo } from "../../../api/apollo/api";
import { commands, type AppLink, type ArtOption, type ArtOptions, type ArtShape } from "../../../bindings";
import { KynthosStore, type LibGame } from "../../../stores/kynthos";
import { StreamingStore } from "../../../stores/streaming";
import ArtStudioPanel from "./ArtStudioPanel";
import CropStep from "./CropStep";
import SteamGridDbKeyBar from "./SteamGridDbKeyBar";
import {
  DEFAULT_FOCUS,
  fitLabel,
  focusFromLink,
  LOGO_STYLES,
  normalizeLogoStyle,
  SLOT_ASPECT,
  sizeKind,
  type FocusPoint,
  type LogoStyle,
  type SizeFilter,
} from "./cropMath";
import "../../../styles/kynthos-picker.css";

const SLOTS: { shape: ArtShape; label: string; ratio: string; desc: string }[] = [
  { label: "Portrait", ratio: "2:3", shape: "portrait", desc: "Used on Play grids and the game cover." },
  {
    label: "Galaxy",
    ratio: "22:31",
    shape: "galaxy",
    desc: "The Galaxy slot is the 22:31 cover used by the phone's 2x4 widget. Pick any picture and Kynthos crops it to fit; you choose the crop.",
  },
  { label: "Square", ratio: "1:1", shape: "square", desc: "Used on compact shortcuts and quick launch tiles." },
  { label: "Landscape", ratio: "2:1", shape: "landscape", desc: "Used on wide cards in Pictures and recent banners." },
  { label: "Hero", ratio: "wide", shape: "hero", desc: "Wide backdrop behind the Play hero and Game page." },
  { label: "Logo", ratio: "free", shape: "logo", desc: "Transparent title logo placed over the Hero backdrop." },
];
const FILTERS: { id: SizeFilter; label: string }[] = [
  { id: "all", label: "All" },
  { id: "tall", label: "Tall" },
  { id: "square", label: "Square" },
  { id: "wide", label: "Wide" },
];
const THUMB_HEIGHT = 96;
const THUMB_MAX_WIDTH = 190;

/** Screen 2a: a tab per slot, pictures made for it, then other sizes that need a crop. */
export default function PicturePicker(props: {
  game: Pick<LibGame, "fallback" | "key" | "title">;
  /** For an entry that is not a library game (the built-in Desktop): its saved focus and logo style. */
  link?: AppLink;
  initial: ArtShape;
  close: () => void;
  changed: (shape: ArtShape) => void;
}) {
  const { notify } = useToast();
  // null until asked; false means SteamGridDB choices cannot be listed yet (no key).
  const [keySaved, setKeySaved] = createSignal<boolean | null>(null);
  const [shape, setShape] = createSignal<ArtShape>(props.initial);
  const [loaded, setLoaded] = createSignal<Partial<Record<ArtShape, ArtOptions>>>({});
  const [failed, setFailed] = createSignal<string | null>(null);
  const [filter, setFilter] = createSignal<SizeFilter>("all");
  const [pick, setPick] = createSignal<ArtOption | null>(null);
  const [cropping, setCropping] = createSignal(false);
  const [busy, setBusy] = createSignal(false);
  const [refreshing, setRefreshing] = createSignal(false);

  const link = () => StreamingStore.get(props.game.key)?.link ?? props.link;
  const [focus, setFocus] = createSignal<FocusPoint>(focusFromLink(link()?.focus));
  const [logoStyle, setLogoStyle] = createSignal<LogoStyle>(normalizeLogoStyle(link()?.logo_style));
  const [draggingFocus, setDraggingFocus] = createSignal(false);

  createEffect(() => {
    const l = link();
    if (!l || draggingFocus()) return;
    setFocus(focusFromLink(l.focus));
    setLogoStyle(normalizeLogoStyle(l.logo_style));
  });

  const options = () => loaded()[shape()];
  const others = createMemo(() =>
    (options()?.other ?? []).filter((o) => filter() === "all" || sizeKind(o.width, o.height) === filter()),
  );
  const activeSlot = () => SLOTS.find((s) => s.shape === shape()) ?? SLOTS[0];
  const label = () => activeSlot().label;
  const needsCrop = () => {
    const p = pick();
    return !!p && p.fit.tag !== "exact" && SLOT_ASPECT[shape()] !== null;
  };

  async function load(next: ArtShape, force = false) {
    setShape(next);
    setPick(null);
    setFailed(null);
    if (!force && loaded()[next]) return;
    if ((keySaved() ?? (await Apollo.steamGridDbKeySaved())) === false) return void setKeySaved(false);
    setKeySaved(true);
    const r = await commands.apolloArtOptions(props.game.key, next);
    if (shape() !== next) return;
    if (r.status === "error") return void setFailed(r.error.message);
    setLoaded((l) => ({ ...l, [next]: r.data }));
  }

  function handleKeySaved() {
    setKeySaved(true);
    setLoaded({});
    void load(shape(), true);
  }

  async function handleRefreshArt() {
    if (refreshing()) return;
    setRefreshing(true);
    setLoaded({});
    await load(shape(), true);
    setRefreshing(false);
    notify("Art refreshed", { type: "success" });
  }

  function refreshCroppedSlots() {
    for (const s of ["portrait", "galaxy", "square", "landscape", "hero"] as ArtShape[]) {
      props.changed(s);
    }
  }

  async function handleFocusChange(next: FocusPoint, commit: boolean) {
    setDraggingFocus(!commit);
    setFocus(next);
    if (!commit) return;
    const r = await commands.apolloSetFocus(props.game.key, next.x, next.y);
    if (r.status === "error") return void notify(r.error.message, { type: "error" });
    void StreamingStore.refresh();
    refreshCroppedSlots();
  }

  async function handleFocusReset() {
    setDraggingFocus(false);
    setFocus(DEFAULT_FOCUS);
    const r = await commands.apolloClearFocus(props.game.key);
    if (r.status === "error") return void notify(r.error.message, { type: "error" });
    void StreamingStore.refresh();
    refreshCroppedSlots();
  }

  async function handleLogoStyleChange(next: LogoStyle) {
    setLogoStyle(next);
    const value = LOGO_STYLES.find((s) => s.id === next)?.value ?? null;
    const r = await commands.apolloSetLogoStyle(props.game.key, value);
    if (r.status === "error") return void notify(r.error.message, { type: "error" });
    void StreamingStore.refresh();
    props.changed("logo");
  }

  async function apply() {
    const p = pick();
    if (!p) return;
    if (needsCrop()) return void setCropping(true);
    setBusy(true);
    const r = await commands.apolloSetArt(props.game.key, shape(), p.url);
    setBusy(false);
    if (r.status === "error") return void notify(r.error.message, { type: "error" });
    notify("Picture changed", { type: "success" });
    props.changed(shape());
    props.close();
  }

  async function automatic() {
    setBusy(true);
    const r = await commands.apolloClearArt(props.game.key, shape());
    setBusy(false);
    if (r.status === "error") return void notify(r.error.message, { type: "error" });
    notify("Back to the automatic picture", { type: "success" });
    props.changed(shape());
    props.close();
  }

  const onKey = (e: KeyboardEvent) => {
    if (e.key === "Escape") props.close();
  };
  onMount(() => {
    window.addEventListener("keydown", onKey);
    void load(props.initial);
  });
  onCleanup(() => window.removeEventListener("keydown", onKey));

  const thumb = (o: ArtOption) => {
    const ratio = o.width / Math.max(1, o.height);
    const w = Math.min(THUMB_MAX_WIDTH, Math.round(THUMB_HEIGHT * ratio));
    return { h: Math.round(w / ratio), w };
  };
  const candidate = (o: ArtOption) => {
    const t = thumb(o);
    return (
      <button
        class={`d-cand ${pick()?.url === o.url ? "pick" : ""}`}
        onClick={() => setPick(o)}
        title={`${o.width}x${o.height}`}
      >
        <span
          class="d-poster"
          style={{
            "background-image": `url("${o.thumb}")`,
            "background-size": shape() === "logo" ? "contain" : "cover",
            height: `${t.h}px`,
            width: `${t.w}px`,
          }}
        />
        <span class="lab">
          <b>
            {o.width}x{o.height}
          </b>
        </span>
        <span class={`d-fit ${o.fit.tag}`}>{fitLabel(o.fit)}</span>
      </button>
    );
  };

  return (
    <Portal>
      <div class="d-scrim" onMouseDown={(e) => e.target === e.currentTarget && props.close()}>
        <div class="d-modal" role="dialog" aria-modal="true" aria-label={`Change pictures for ${props.game.title}`}>
          <Show when={cropping() ? pick() : null} keyed>
            {(p) => (
              <CropStep
                gameKey={props.game.key}
                shape={shape()}
                title={props.game.title}
                option={p}
                focus={[focus().x, focus().y]}
                back={() => setCropping(false)}
                saved={() => {
                  props.changed(shape());
                  props.close();
                }}
              />
            )}
          </Show>
          <Show when={!cropping()}>
            <div class="d-row d-between">
              <h2>Change pictures · {props.game.title}</h2>
              <button class="d-btn ghost sm" onClick={props.close} aria-label="Close">
                <X size={14} />
              </button>
            </div>
            <div class="d-slots" role="tablist">
              <For each={SLOTS}>
                {(s) => (
                  <button
                    role="tab"
                    aria-selected={shape() === s.shape}
                    class={`d-slot ${shape() === s.shape ? "on" : ""}`}
                    onClick={() => void load(s.shape)}
                  >
                    {s.label}
                    <small>{s.ratio}</small>
                  </button>
                )}
              </For>
            </div>
            <div class="d-modal-body">
              <div class="d-note">{activeSlot().desc}</div>
              <SteamGridDbKeyBar
                keySaved={keySaved()}
                refreshing={refreshing()}
                onKeySaved={handleKeySaved}
                onRefresh={() => void handleRefreshArt()}
              />
              <Show when={failed()}>
                <div class="d-banner">{failed()}</div>
              </Show>
              <Show
                when={options()}
                fallback={
                  <Show when={!failed() && keySaved() !== false}>
                    <span class="d-tiny">Looking for game pictures…</span>
                  </Show>
                }
              >
                {(o) => (
                  <>
                    <span class="d-eyebrow">Made for this slot · from game pictures</span>
                    <Show
                      when={o().for_slot.length}
                      fallback={<span class="d-tiny">Nothing made for the {label().toLowerCase()} slot.</span>}
                    >
                      <div class="d-cands">
                        <For each={o().for_slot}>{candidate}</For>
                      </div>
                    </Show>
                    <Show when={o().other.length}>
                      <div class="d-row d-between" style={{ "margin-top": "2px" }}>
                        <span class="d-eyebrow">Other sizes · crop needed</span>
                        <span class="d-seg">
                          <For each={FILTERS}>
                            {(f) => (
                              <button class={filter() === f.id ? "on" : ""} onClick={() => setFilter(f.id)}>
                                {f.label}
                              </button>
                            )}
                          </For>
                        </span>
                      </div>
                      <Show when={others().length} fallback={<span class="d-tiny">No pictures of that size.</span>}>
                        <div class="d-cands">
                          <For each={others()}>{candidate}</For>
                        </div>
                      </Show>
                    </Show>
                  </>
                )}
              </Show>
              <ArtStudioPanel
                title={props.game.title}
                fallback={props.game.fallback}
                portraitSrc={
                  (shape() === "portrait" ? pick()?.thumb : null) ||
                  KynthosStore.artFor(props.game.key, "portrait")()
                }
                heroSrc={
                  (shape() === "hero" ? pick()?.thumb : null) ||
                  KynthosStore.artFor(props.game.key, "hero")()
                }
                landscapeSrc={
                  (shape() === "landscape" ? pick()?.thumb : null) ||
                  KynthosStore.artFor(props.game.key, "landscape")()
                }
                logoSrc={
                  (shape() === "logo" ? pick()?.thumb : null) ||
                  KynthosStore.artFor(props.game.key, "logo")()
                }
                focus={focus()}
                logoStyle={logoStyle()}
                onFocusChange={(next, commit) => void handleFocusChange(next, commit)}
                onFocusReset={() => void handleFocusReset()}
                onLogoStyleChange={(next) => void handleLogoStyleChange(next)}
              />
            </div>
            <div class="d-modal-foot">
              <button class="d-btn ghost" onClick={props.close}>
                Cancel
              </button>
              <button class="d-btn ghost" onClick={() => void automatic()} disabled={busy()}>
                Back to automatic
              </button>
              <button class="d-btn primary grow" onClick={() => void apply()} disabled={!pick() || busy()}>
                {needsCrop() ? "Next: choose the crop →" : "Use this picture"}
              </button>
            </div>
          </Show>
        </div>
      </div>
    </Portal>
  );
}
