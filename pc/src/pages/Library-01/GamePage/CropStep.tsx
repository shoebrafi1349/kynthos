import { createMemo, createSignal, For, onMount, Show } from "solid-js";
import { convertFileSrc } from "@tauri-apps/api/core";
import { useToast } from "solid-notifications";
import { commands, type ArtOption, type ArtShape, type FitMode } from "../../../bindings";
import CropPreview from "./CropPreview";
import { focusFromLink, frameFor, MAX_ZOOM, SLOT_ASPECT, viewOf } from "./cropMath";

const STAGE = 340;
const NUDGE = 0.02;
const BIG_NUDGE = 0.1;
const ZOOM_STEP = 0.1;
const WHEEL_ZOOM = 0.002;

const MODES: { mode: FitMode; label: string }[] = [
  { label: "Crop to fill", mode: "fill" },
  { label: "Fit with blurred sides", mode: "blur" },
  { label: "Stretch", mode: "stretch" },
];

/** The boxes the result is previewed in, per slot (the phone widget is the Galaxy slot's 2x4). */
const PREVIEWS: Partial<Record<ArtShape, { label: string; w: number; h: number; widget?: boolean }[]>> = {
  galaxy: [
    { h: 155, label: "Library card", w: 110 },
    { h: 0, label: "Phone widget 2x4", w: 0, widget: true },
  ],
  hero: [{ h: 70, label: "Banner", w: 217 }],
  landscape: [{ h: 78, label: "Widget 4x2", w: 167 }],
  portrait: [{ h: 155, label: "Library card", w: 110 }],
  square: [{ h: 120, label: "Widget 4x4", w: 120 }],
};

const asSrc = (path: string) => (path.startsWith("http") ? path : convertFileSrc(path));

/** Screen 2b: place a locked-ratio frame on the picture, then see it as it will appear. */
export default function CropStep(props: {
  gameKey: string;
  shape: ArtShape;
  title: string;
  option: ArtOption;
  focus?: [number, number] | null;
  back: () => void;
  saved: () => void;
}) {
  const { notify } = useToast();
  const aspect = SLOT_ASPECT[props.shape] ?? 1;
  const [src, setSrc] = createSignal<string | null>(null);
  const [current, setCurrent] = createSignal<string | null>(null);
  const [size, setSize] = createSignal({
    h: props.option.height,
    w: props.option.width,
  });
  const initial = focusFromLink(props.focus);
  const [view, setView] = createSignal({ cx: initial.x, cy: initial.y, zoom: 1 });
  const [mode, setMode] = createSignal<FitMode>("fill");
  const [busy, setBusy] = createSignal(false);

  const frame = createMemo(() => frameFor(size().w, size().h, aspect, view().zoom, view().cx, view().cy));
  const shown = createMemo(() => {
    const scale = Math.min(STAGE / size().w, STAGE / size().h);
    const w = size().w * scale;
    const h = size().h * scale;
    return { h, left: (STAGE - w) / 2, top: (STAGE - h) / 2, w };
  });
  const box = () => ({
    height: `${frame().h * shown().h}px`,
    left: `${shown().left + frame().x * shown().w}px`,
    top: `${shown().top + frame().y * shown().h}px`,
    width: `${frame().w * shown().w}px`,
  });

  onMount(() => {
    void (async () => {
      const [copy, saved, now] = await Promise.all([
        commands.apolloArtFetch(props.option.url),
        commands.apolloArtCrop(props.gameKey, props.shape),
        commands.apolloArtSrc(props.gameKey, props.shape),
      ]);
      if (copy.status === "error") return void notify(copy.error.message, { type: "error" });
      setSrc(asSrc(copy.data));
      if (now.status === "ok" && now.data) setCurrent(asSrc(now.data));
      if (saved.status === "ok" && saved.data?.url === props.option.url) {
        setMode(saved.data.mode ?? "fill");
        setView(viewOf(saved.data, size().w, size().h, aspect));
      }
    })();
  });

  const move = (dx: number, dy: number) =>
    setView((v) => ({
      ...v,
      cx: Math.min(1, Math.max(0, v.cx + dx)),
      cy: Math.min(1, Math.max(0, v.cy + dy)),
    }));
  const zoomBy = (d: number) =>
    setView((v) => ({
      ...v,
      zoom: Math.min(MAX_ZOOM, Math.max(1, v.zoom + d)),
    }));

  function drag(e: PointerEvent) {
    const el = e.currentTarget as HTMLElement;
    el.setPointerCapture(e.pointerId);
    let last = { x: e.clientX, y: e.clientY };
    const onMove = (m: PointerEvent) => {
      move((m.clientX - last.x) / shown().w, (m.clientY - last.y) / shown().h);
      last = { x: m.clientX, y: m.clientY };
    };
    const stop = () => {
      el.removeEventListener("pointermove", onMove);
      el.removeEventListener("pointerup", stop);
      el.removeEventListener("pointercancel", stop);
    };
    el.addEventListener("pointermove", onMove);
    el.addEventListener("pointerup", stop);
    el.addEventListener("pointercancel", stop);
  }

  function keys(e: KeyboardEvent) {
    const step = e.shiftKey ? BIG_NUDGE : NUDGE;
    const moves: Record<string, [number, number]> = {
      ArrowDown: [0, step],
      ArrowLeft: [-step, 0],
      ArrowRight: [step, 0],
      ArrowUp: [0, -step],
    };
    if (moves[e.key]) move(...moves[e.key]);
    else if (e.key === "+" || e.key === "=") zoomBy(ZOOM_STEP);
    else if (e.key === "-" || e.key === "_") zoomBy(-ZOOM_STEP);
    else return;
    e.preventDefault();
  }

  async function save() {
    setBusy(true);
    const f = frame();
    const whole = mode() !== "fill";
    const r = await commands.apolloSetArtCrop(props.gameKey, props.shape, {
      h: whole ? 1 : f.h,
      mode: mode(),
      url: props.option.url,
      w: whole ? 1 : f.w,
      x: whole ? 0 : f.x,
      y: whole ? 0 : f.y,
    });
    setBusy(false);
    if (r.status === "error") return void notify(r.error.message, { type: "error" });
    notify("Picture changed", { type: "success" });
    props.saved();
  }

  async function automatic() {
    setBusy(true);
    const r = await commands.apolloClearArt(props.gameKey, props.shape);
    setBusy(false);
    if (r.status === "error") return void notify(r.error.message, { type: "error" });
    notify("Back to the automatic picture", { type: "success" });
    props.saved();
  }

  const previews = () => PREVIEWS[props.shape] ?? [];
  const currentBox = () => previews().find((p) => !p.widget) ?? { h: 155, w: 110 };
  const pv = (w: number, h: number) => (
    <Show when={src()} fallback={<div class="d-pv" style={{ height: `${h}px`, width: `${w}px` }} />}>
      {(s) => <CropPreview src={s()} frame={frame()} mode={mode()} aspect={aspect} w={w} h={h} />}
    </Show>
  );

  return (
    <>
      <div class="d-row d-between">
        <h2>
          Crop for {props.shape} · {props.title}
        </h2>
        <span class="d-tiny">
          source {props.option.width}x{props.option.height}
        </span>
      </div>
      <div class="d-modal-body">
        <div class="d-split">
          <div style={{ display: "grid", gap: "10px" }}>
            <div
              class="d-stage"
              tabindex="0"
              role="application"
              aria-label="Crop frame: arrow keys move it, plus and minus zoom"
              onKeyDown={keys}
              onWheel={(e) => {
                e.preventDefault();
                zoomBy(-e.deltaY * WHEEL_ZOOM);
              }}
            >
              <Show
                when={src()}
                fallback={
                  <span class="d-tiny" style={{ padding: "12px", display: "block" }}>
                    Loading the picture…
                  </span>
                }
              >
                {(s) => (
                  <img
                    src={s()}
                    alt=""
                    style={{
                      height: `${shown().h}px`,
                      left: `${shown().left}px`,
                      top: `${shown().top}px`,
                      width: `${shown().w}px`,
                    }}
                    onLoad={(e) =>
                      setSize({
                        h: e.currentTarget.naturalHeight,
                        w: e.currentTarget.naturalWidth,
                      })
                    }
                  />
                )}
              </Show>
              <Show when={src() && mode() === "fill"}>
                <div class="d-cropbox" style={box()} onPointerDown={drag}>
                  <i />
                  <i />
                  <i />
                  <i />
                </div>
              </Show>
            </div>
            <div class="d-row" style={{ gap: "10px" }}>
              <span class="d-tiny" style={{ width: "34px" }}>
                Zoom
              </span>
              <input
                class="d-zoom"
                type="range"
                min="1"
                max={MAX_ZOOM}
                step="0.05"
                value={view().zoom}
                disabled={mode() !== "fill"}
                aria-label="Zoom"
                onInput={(e) =>
                  setView((v) => ({
                    ...v,
                    zoom: Number(e.currentTarget.value),
                  }))
                }
              />
              <span class="d-tiny d-mono">{Math.round(view().zoom * 100)}%</span>
            </div>
            <div class="d-tiny">
              Drag the frame to move it, or click the picture and use the arrow keys. Plus and minus zoom.
            </div>
          </div>
          <div style={{ display: "grid", gap: "14px" }}>
            <div class="d-field">
              <label>How to fill the slot</label>
              <span class="d-seg">
                <For each={MODES}>
                  {(m) => (
                    <button class={mode() === m.mode ? "on" : ""} onClick={() => setMode(m.mode)}>
                      {m.label}
                    </button>
                  )}
                </For>
              </span>
            </div>
            <div class="d-field">
              <label>Preview where it appears</label>
              <div class="d-previews">
                <For each={previews()}>
                  {(p) => (
                    <div>
                      <Show when={p.widget} fallback={pv(p.w, p.h)}>
                        <div class="d-wid">
                          {pv(104, Math.round(104 / aspect))}
                          <span class="d-tiny">{props.title}</span>
                        </div>
                      </Show>
                      {p.label}
                    </div>
                  )}
                </For>
                <Show when={current()}>
                  {(c) => (
                    <div>
                      <div
                        class="d-pv"
                        style={{
                          "background-image": `url("${c()}")`,
                          "background-position": "center",
                          "background-size": "cover",
                          height: `${currentBox().h}px`,
                          width: `${currentBox().w}px`,
                        }}
                      />
                      Current
                    </div>
                  )}
                </Show>
              </div>
            </div>
            <div class="d-card" style={{ padding: "10px 12px" }}>
              <div class="d-note">
                <b style={{ color: "var(--d-text)" }}>Kept per slot.</b> This crop applies to {props.shape} only; the
                other slots keep their own pictures. "Back to automatic" returns the slot to the best exact fit.
              </div>
            </div>
          </div>
        </div>
      </div>
      <div class="d-modal-foot">
        <button class="d-btn ghost" onClick={props.back} disabled={busy()}>
          ← Back
        </button>
        <button class="d-btn ghost" onClick={() => void automatic()} disabled={busy()}>
          Back to automatic
        </button>
        <button class="d-btn primary grow" onClick={() => void save()} disabled={busy() || !src()}>
          Use this crop
        </button>
      </div>
    </>
  );
}
