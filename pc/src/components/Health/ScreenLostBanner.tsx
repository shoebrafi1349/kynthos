import { onCleanup, onMount, Show, type JSX } from "solid-js";
import { bannerTitle } from "../../helpers/screenGuard";
import { PlainWords } from "../../helpers/plainWords";
import { ScreenGuardStore } from "../../stores/screenGuard";
import Callout from "../Setup/Callout";
import CloseGameDialog from "./CloseGameDialog";

const DOT = "●";

/**
 * Stream guard 1a: a paused game whose TV screen is gone. Shown on every page (mounted in the app shell,
 * under the health banner, so a health problem always comes first). Never has "Fix it for me". Also owns
 * the one close dialog, which the Home card opens as well.
 */
export default function ScreenLostBanner(): JSX.Element {
  const w = PlainWords.screenLost;
  onMount(() => ScreenGuardStore.init());
  onCleanup(() => ScreenGuardStore.dispose());

  return (
    <>
      <Show when={ScreenGuardStore.screenLost()}>
        <div class="s-bannerwrap">
          <Callout
            class="s-banner"
            tone="warn"
            icon={DOT}
            title={bannerTitle(ScreenGuardStore.title())}
            action={
              <button class="d-btn primary big" onClick={() => ScreenGuardStore.askClose()}>
                {w.close}
              </button>
            }
          >
            {w.bannerBody}
          </Callout>
        </div>
      </Show>
      <Show when={ScreenGuardStore.confirmOpen()}>
        <CloseGameDialog />
      </Show>
    </>
  );
}
