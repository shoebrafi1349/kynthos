import { onCleanup, onMount, Show, type JSX } from "solid-js";
import { Portal } from "solid-js/web";
import { closeDialog, handleDialogEsc, isEditableTarget, openDialog } from "../../helpers/dialogKeys";
import { SetupStore } from "../../stores/setup";
import Wiz from "./Wiz";

export type Variant = "wizard" | "dialog";

/**
 * The frame of the Connect screens: a step of the assistant, or a dialog opened from Settings. In the
 * dialog the title stays on top and the footer stays pinned at the bottom while the body scrolls
 * (round-16-audit-fixes.html, 1a and 1b).
 */
export default function ConnectFrame(props: {
  variant: Variant;
  title: string;
  sub: string;
  footer?: JSX.Element;
  onClose: () => void;
  /** A click outside the dialog. Defaults to onClose; pass a no-op to ignore it. */
  onBackdrop?: () => void;
  /** One question with one answer: a slimmer dialog. */
  narrow?: boolean;
  children: JSX.Element;
}): JSX.Element {
  let box: HTMLDivElement | undefined;
  // Esc closes only the top dialog, never while typing, composing, or under a popup or drawer.
  const dialogId = props.variant === "dialog" ? openDialog() : null;
  const onKey = (e: KeyboardEvent) => {
    if (dialogId) handleDialogEsc(e, dialogId, () => props.onClose());
  };
  // Esc inside a field only leaves the field.
  const onBoxKey = (e: KeyboardEvent) => {
    if (e.key === "Escape" && !e.isComposing && isEditableTarget(e.target)) (e.target as HTMLElement).blur();
  };
  onMount(() => {
    if (props.variant !== "dialog") return;
    window.addEventListener("keydown", onKey);
    box?.focus();
  });
  onCleanup(() => {
    window.removeEventListener("keydown", onKey);
    if (dialogId) closeDialog(dialogId);
  });

  return (
    <Show
      when={props.variant === "dialog"}
      fallback={
        <Wiz step={3} title={props.title} sub={props.sub} practice={SetupStore.isPractice()} footer={props.footer}>
          {props.children}
        </Wiz>
      }
    >
      <Portal>
        <div class="s-scrim" onMouseDown={(e) => e.target === e.currentTarget && (props.onBackdrop ?? props.onClose)()}>
          <div class="s-modal" classList={{ narrow: props.narrow }} role="dialog" aria-modal="true" aria-label={props.title} tabindex="-1" ref={box} onKeyDown={onBoxKey}>
            <div class="s-modal-head">
              <h2 class="s-title s-modal-title">{props.title}</h2>
              <p class="s-sub">{props.sub}</p>
            </div>
            <div class="s-modal-body">{props.children}</div>
            <Show when={props.footer}>
              <div class="s-modal-foot">{props.footer}</div>
            </Show>
          </div>
        </div>
      </Portal>
    </Show>
  );
}
