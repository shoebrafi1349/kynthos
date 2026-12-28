import { For, Show } from "solid-js";
import {
  clampFocus,
  FOCUS_PRESETS,
  focusObjectPosition,
  LOGO_STYLES,
  logoFilterCss,
  type FocusPoint,
  type LogoStyle,
} from "./cropMath";

const PAD_MIN = 0.08;
const PAD_MAX = 0.92;
const KEY_STEP = 0.02;
const KEY_BIG_STEP = 0.1;

function clampDrag(v: number): number {
  return Math.min(PAD_MAX, Math.max(PAD_MIN, v));
}

/**
 * Art studio panel: draggable focus pad over the hero image with presets,
 * logo style selector, and live Phone card / Phone lock screen previews.
 */
export default function ArtStudioPanel(props: {
  title: string;
  fallback: string;
  portraitSrc: string | null;
  heroSrc: string | null;
  landscapeSrc: string | null;
  logoSrc: string | null;
  focus: FocusPoint;
  logoStyle: LogoStyle;
  onFocusChange: (next: FocusPoint, commit: boolean) => void;
  onFocusReset: () => void;
  onLogoStyleChange: (next: LogoStyle) => void;
}) {
  const padSrc = () => props.heroSrc || props.landscapeSrc || props.portraitSrc || props.fallback;
  const cardBgSrc = () => props.heroSrc || props.landscapeSrc || props.fallback;
  const lockBgSrc = () => props.landscapeSrc || props.heroSrc || props.fallback;
  const coverSrc = () => props.portraitSrc || props.fallback;

  const pctX = () => Math.round(props.focus.x * 100);
  const pctY = () => Math.round(props.focus.y * 100);
  const objPos = () => focusObjectPosition(props.focus);
  const logoFilter = () => logoFilterCss(props.logoStyle);

  function pointFromEvent(el: HTMLElement, ev: PointerEvent): FocusPoint {
    const rect = el.getBoundingClientRect();
    const rx = (ev.clientX - rect.left) / Math.max(1, rect.width);
    const ry = (ev.clientY - rect.top) / Math.max(1, rect.height);
    return { x: clampDrag(rx), y: clampDrag(ry) };
  }

  function onPadDown(e: PointerEvent) {
    const el = e.currentTarget as HTMLElement;
    el.setPointerCapture(e.pointerId);
    props.onFocusChange(pointFromEvent(el, e), false);

    const onMove = (m: PointerEvent) => {
      props.onFocusChange(pointFromEvent(el, m), false);
    };
    const stop = (end: PointerEvent) => {
      el.removeEventListener("pointermove", onMove);
      el.removeEventListener("pointerup", stop);
      el.removeEventListener("pointercancel", stop);
      props.onFocusChange(pointFromEvent(el, end), true);
    };
    el.addEventListener("pointermove", onMove);
    el.addEventListener("pointerup", stop);
    el.addEventListener("pointercancel", stop);
  }

  function onPadKey(e: KeyboardEvent) {
    const step = e.shiftKey ? KEY_BIG_STEP : KEY_STEP;
    const moves: Record<string, [number, number]> = {
      ArrowDown: [0, step],
      ArrowLeft: [-step, 0],
      ArrowRight: [step, 0],
      ArrowUp: [0, -step],
    };
    const delta = moves[e.key];
    if (!delta) return;
    e.preventDefault();
    const next = clampFocus(props.focus.x + delta[0], props.focus.y + delta[1]);
    props.onFocusChange(next, true);
  }

  const renderPreviewOverlay = () => (
    <>
      <div class="d-studio-scrim" />
      <div class="d-studio-overlay">
        <Show when={coverSrc()}>
          {(c) => <img class="d-studio-cover" src={c()} alt="" />}
        </Show>
        <Show
          when={props.logoSrc}
          fallback={<span class="d-studio-title">{props.title}</span>}
        >
          {(l) => (
            <img
              class="d-studio-logo"
              src={l()}
              alt={props.title}
              style={{ filter: logoFilter() }}
            />
          )}
        </Show>
      </div>
    </>
  );

  return (
    <div class="d-studio">
      <div class="d-row d-between" style={{ "flex-wrap": "wrap", gap: "8px" }}>
        <b class="d-small">Art studio: focus point and phone preview</b>
        <div class="d-row" style={{ gap: "6px" }}>
          <span class="d-mono d-studio-readout">
            {pctX()}%, {pctY()}%
          </span>
          <For each={FOCUS_PRESETS}>
            {(p) => (
              <button
                type="button"
                class="d-btn ghost sm"
                onClick={() =>
                  p.label === "Center"
                    ? props.onFocusReset()
                    : props.onFocusChange({ x: p.x, y: p.y }, true)
                }
              >
                {p.label}
              </button>
            )}
          </For>
        </div>
      </div>

      <div class="d-studio-grid">
        <div class="d-studio-left">
          <div
            class="d-focus-pad"
            tabindex="0"
            role="slider"
            aria-label="Focus point over hero image"
            aria-valuetext={`${pctX()} percent, ${pctY()} percent`}
            onPointerDown={onPadDown}
            onKeyDown={onPadKey}
          >
            <Show
              when={padSrc()}
              fallback={<div class="d-studio-empty">No hero picture yet</div>}
            >
              {(src) => <img src={src()} alt={props.title} />}
            </Show>
            <div
              class="d-focus-dot"
              style={{ left: `${pctX()}%`, top: `${pctY()}%` }}
            />
          </div>

          <div class="d-studio-logo-row">
            <span class="d-tiny">Logo style</span>
            <span class="d-seg">
              <For each={LOGO_STYLES}>
                {(s) => (
                  <button
                    type="button"
                    class={props.logoStyle === s.id ? "on" : ""}
                    onClick={() => props.onLogoStyleChange(s.id)}
                  >
                    {s.label}
                  </button>
                )}
              </For>
            </span>
          </div>
        </div>

        <div class="d-studio-previews">
          <div class="d-studio-card">
            <div class="d-row d-between" style={{ "margin-bottom": "5px" }}>
              <b class="d-tiny" style={{ color: "var(--d-text)" }}>
                Phone card preview
              </b>
              <span class="d-tiny" style={{ color: "var(--d-ok)" }}>
                Live sync
              </span>
            </div>
            <div class="d-studio-stage">
              <Show when={cardBgSrc()}>
                {(src) => (
                  <img
                    class="d-studio-bg"
                    src={src()}
                    alt=""
                    style={{ "object-position": objPos() }}
                  />
                )}
              </Show>
              {renderPreviewOverlay()}
            </div>
          </div>

          <div class="d-studio-card">
            <div class="d-row d-between" style={{ "margin-bottom": "5px" }}>
              <b class="d-tiny" style={{ color: "var(--d-text)" }}>
                Phone lock screen
              </b>
            </div>
            <div class="d-studio-stage">
              <Show when={lockBgSrc()}>
                {(src) => (
                  <img
                    class="d-studio-bg"
                    src={src()}
                    alt=""
                    style={{ "object-position": objPos() }}
                  />
                )}
              </Show>
              {renderPreviewOverlay()}
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}
