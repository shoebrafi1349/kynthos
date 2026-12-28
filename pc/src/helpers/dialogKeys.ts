/** Which open dialog answers Esc. Pure helpers plus one module-level stack (newest dialog on top). */

export interface EscEvent {
  key: string;
  defaultPrevented: boolean;
  isComposing: boolean;
  target: EventTarget | { tagName?: string; isContentEditable?: boolean } | null;
}

const EDITABLE_TAGS = ["INPUT", "TEXTAREA", "SELECT"];

/** True for a field where Esc should first leave the field instead of closing the dialog. */
export function isEditableTarget(target: EscEvent["target"]): boolean {
  if (!target) return false;
  const el = target as { tagName?: string; isContentEditable?: boolean };
  if (el.isContentEditable) return true;
  return EDITABLE_TAGS.includes((el.tagName ?? "").toUpperCase());
}

/** Whether an Esc key press should close the dialog `id`. */
export function shouldCloseOnEsc(e: EscEvent, stack: readonly string[], id: string): boolean {
  if (e.key !== "Escape") return false;
  if (e.defaultPrevented || e.isComposing) return false;
  if (isEditableTarget(e.target)) return false;
  return stack.length > 0 && stack[stack.length - 1] === id;
}

export function pushDialog(stack: readonly string[], id: string): string[] {
  return [...stack.filter((s) => s !== id), id];
}

export function removeDialog(stack: readonly string[], id: string): string[] {
  return stack.filter((s) => s !== id);
}

let stack: string[] = [];
let counter = 0;

/** Registers an open dialog and returns its id. */
export function openDialog(): string {
  counter += 1;
  const id = `dialog-${counter}`;
  stack = pushDialog(stack, id);
  return id;
}

export function closeDialog(id: string): void {
  stack = removeDialog(stack, id);
}

export function currentStack(): readonly string[] {
  return stack;
}

/** Window keydown handler body shared by every dialog: closes `id` only when it is on top. */
export function handleDialogEsc(e: KeyboardEvent, id: string, onClose: () => void): void {
  if (!shouldCloseOnEsc(e, stack, id)) return;
  e.preventDefault();
  onClose();
}
