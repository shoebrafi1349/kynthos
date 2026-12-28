import { For, onCleanup, onMount, Show, type JSX } from "solid-js";
import { closeDialog, handleDialogEsc, openDialog } from "../../helpers/dialogKeys";

/** The mock-up's on/off switch. */
export function Toggle(props: { on: boolean; onChange: (on: boolean) => void; disabled?: boolean; label?: string }) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={props.on}
      aria-label={props.label}
      class={`d-toggle ${props.on ? "on" : ""}`}
      disabled={props.disabled}
      onClick={() => props.onChange(!props.on)}
    />
  );
}

/** The mock-up's segmented control. */
export function Seg<T extends string | number>(props: {
  value: T;
  options: { value: T; label: string }[];
  onChange: (value: T) => void;
}) {
  return (
    <span class="d-seg" role="group">
      <For each={props.options}>
        {(o) => (
          <button type="button" class={props.value === o.value ? "on" : ""} onClick={() => props.onChange(o.value)}>
            {o.label}
          </button>
        )}
      </For>
    </span>
  );
}

/** A label above a control. */
export function Field(props: { label: string; children: JSX.Element }) {
  return (
    <div class="d-field">
      <label>{props.label}</label>
      {props.children}
    </div>
  );
}

/** A row in a `.d-list` card: text on the left, control on the right. */
export function Line(props: { text: string; hint?: string; children?: JSX.Element }) {
  return (
    <div class="d-row" style={{ padding: "10px 0" }}>
      <span class="d-small d-grow">
        {props.text}
        <Show when={props.hint}>
          <div class="d-tiny">{props.hint}</div>
        </Show>
      </span>
      {props.children}
    </div>
  );
}

/**
 * Esc closes the surface and the first focus lands on it (so keyboard users start inside it). Call
 * from a component that mounts with the dialog; returns the ref setter for the dialog element.
 */
export function useDialogKeys(onClose: () => void): (el: HTMLElement) => void {
  const trigger = document.activeElement instanceof HTMLElement ? document.activeElement : null;
  const id = openDialog();
  const onKey = (e: KeyboardEvent) => handleDialogEsc(e, id, onClose);
  onMount(() => window.addEventListener("keydown", onKey));
  onCleanup(() => {
    window.removeEventListener("keydown", onKey);
    closeDialog(id);
    if (trigger?.isConnected) queueMicrotask(() => trigger.focus());
  });
  return (el) => queueMicrotask(() => el.focus());
}

/** The side panel the mock-up uses instead of a modal. */
export function Drawer(props: { children: JSX.Element; onClose: () => void; width?: string; label?: string }) {
  const focusBox = useDialogKeys(() => props.onClose());
  return (
    <>
      <div class="d-overlay" onClick={props.onClose} />
      <aside class="d-drawer" style={{ width: props.width, outline: "none" }} role="dialog" aria-modal="true" aria-label={props.label ?? "Side panel"} tabindex="-1" ref={focusBox}>
        {props.children}
      </aside>
    </>
  );
}
