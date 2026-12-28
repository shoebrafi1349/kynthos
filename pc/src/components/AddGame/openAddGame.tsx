import { createRoot, getOwner, type Owner } from "solid-js";
import { insert } from "solid-js/web";
import { useNavigate, type Navigator } from "@solidjs/router";
import AddGameModal from "./AddGameModal";

let activeClose: (() => void) | null = null;
let savedNavigator: Navigator | null = null;
let host: Owner | null = null;

/**
 * Sits inside the app's router and notices and lends both to the window, which is drawn outside the app.
 * Without it the window fails to open: it needs the notices.
 */
export function AddGameHost(): null {
  savedNavigator = useNavigate();
  host = getOwner();
  return null;
}

/**
 * Opens the "Add a game" window with three ways.
 * Singleton: calling it twice does not open two modals.
 */
export function openAddGame(navigate?: Navigator): void {
  if (navigate) {
    savedNavigator = navigate;
  }

  if (activeClose) {
    return;
  }

  const container = document.createElement("div");
  container.className = "ag-container";
  document.body.appendChild(container);

  const close = () => {
    if (activeClose === close) {
      activeClose = null;
    }
    dispose();
    container.remove();
  };
  activeClose = close;

  // Drawn outside the app's own tree, but owned by it, so the window finds the notices.
  const dispose = createRoot((end) => {
    insert(container, <AddGameModal onClose={close} navigate={navigate ?? savedNavigator ?? undefined} />);
    return end;
  }, host ?? undefined);
}
