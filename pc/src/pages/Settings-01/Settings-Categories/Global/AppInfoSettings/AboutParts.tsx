import { For, Show, type JSX } from "solid-js";
import type { AboutInfo } from "../../../../../api/about/api";

/** One titled card of the About page. */
export function AboutCard(props: { title: string; aside?: JSX.Element; children: JSX.Element }) {
  return (
    <div class="d-card">
      <div class="d-row d-between" style={{ "margin-bottom": "10px" }}>
        <span class="d-title">{props.title}</span>
        {props.aside}
      </div>
      {props.children}
    </div>
  );
}

/** A label and its value; an optional action sits at the end. */
export function Fact(props: { label: string; value: JSX.Element; action?: JSX.Element; mono?: boolean }) {
  return (
    <>
      <span>{props.label}</span>
      <span class={props.mono ? "d-mono" : undefined} style={{ display: "flex", gap: "10px", "align-items": "center" }}>
        <span class="d-grow">{props.value}</span>
        {props.action}
      </span>
    </>
  );
}

const orDash = (v: string | number | null | undefined) => (v === undefined || v === null || v === "" ? "unknown" : String(v));

/** The hero card: Kynthos itself, its version and build. */
export function HeroCard(props: { info: AboutInfo | null; tauriFallback: string; versionFallback: string }) {
  const i = () => props.info;
  return (
    <div class="d-card" style={{ padding: "18px 20px" }}>
      <div class="d-row" style={{ "align-items": "baseline", gap: "12px" }}>
        <span style={{ "font-size": "28px", "font-weight": "700" }}>
          Kynthos
        </span>
        <span class="d-tiny">Your games, streamed to the phone and the TV</span>
      </div>
      <div class="d-small" style={{ "margin-top": "10px", "line-height": "1.7" }}>
        <div>
          Version {orDash(i()?.version ?? props.versionFallback)}
          <Show when={i()?.buildId}> · build {i()!.buildId}</Show>
        </div>
        <Show when={i()?.builtAt || i()?.commit}>
          <div class="d-tiny">
            <Show when={i()?.builtAt}>Built {i()!.builtAt}</Show>
            <Show when={i()?.builtAt && i()?.commit}> · </Show>
            <Show when={i()?.commit}>commit {i()!.commit}</Show>
          </div>
        </Show>
        <div class="d-tiny">Made with Tauri {orDash(i()?.tauriVersion ?? props.tauriFallback)} · SolidJS · Rust</div>
      </div>
    </div>
  );
}

/** Phone and TV apps: which device runs which build. */
export function DeviceList(props: { rows: { name: string; version: string; seen: string }[] }) {
  return (
    <Show when={props.rows.length} fallback={<div class="d-tiny">No phone or TV paired yet.</div>}>
      <div class="d-kv" style={{ "grid-template-columns": "170px 1fr" }}>
        <For each={props.rows}>{(r) => <Fact label={r.name} value={`${r.version} · ${r.seen}`} />}</For>
      </div>
    </Show>
  );
}
