import type { Navigator } from "@solidjs/router";

/** Where the Library was when a game page opened, so Back puts it there again. */
let savedScroll: number | null = null;
let savedFilter = "all";

const scroller = () => document.getElementById("scrollElement");

export const gamePath = (key: string) => `/library/${encodeURIComponent(key)}`;

/** Open a game's page. Remembers the Library scroll when called from the Library. */
export function openGamePage(navigate: Navigator, key: string, fromLibrary = false) {
  savedScroll = fromLibrary ? (scroller()?.scrollTop ?? 0) : null;
  navigate(gamePath(key));
}

export const libraryFilter = () => savedFilter;
export const rememberFilter = (f: string) => {
  savedFilter = f;
};

/** Put the Library back where it was (once), after its grid has rendered. */
export function restoreLibraryScroll() {
  const top = savedScroll;
  savedScroll = null;
  if (top === null) return;
  requestAnimationFrame(() => requestAnimationFrame(() => scroller()?.scrollTo({ top })));
}
