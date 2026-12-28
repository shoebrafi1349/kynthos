import { open } from "@tauri-apps/plugin-shell";
import { createSignal, Show, type JSX } from "solid-js";
import { useToast } from "solid-notifications";
import { copyText } from "../../../helpers/clipboard";
import { CODE_EDGE, codePath, GITHUB_LINK, inIndia, UPI_CODE, UPI_ID } from "../../../helpers/support";

const SIZE = UPI_CODE.length + 2 * CODE_EDGE;

/** Settings, "Support Kynthos" (round-135-support.html): a UPI code to scan and a button to GitHub Sponsors. */
export default function SupportKynthos(): JSX.Element {
  const { notify } = useToast();
  const [browserFailed, setBrowserFailed] = createSignal(false);
  const india = inIndia(navigator.language, Intl.DateTimeFormat().resolvedOptions().timeZone);

  async function copy(text: string, done: string) {
    if (await copyText(text)) notify(done, { type: "success" });
    else notify("Could not copy it. Select the text and press Ctrl+C.", { type: "error" });
  }

  async function openGithub() {
    try {
      await open(GITHUB_LINK);
      setBrowserFailed(false);
    } catch (e) {
      console.warn("GitHub Sponsors:", e);
      setBrowserFailed(true);
    }
  }

  const upi = () => (
    <section class="d-card sk-card">
      <h3 class="d-title">From India</h3>
      <div class="sk-scan">
        <svg viewBox={`0 0 ${SIZE} ${SIZE}`} role="img" aria-label="UPI code" shape-rendering="crispEdges">
          <path d={codePath(UPI_CODE)} />
        </svg>
        <div class="sk-words">
          <b>Scan with your phone</b>
          <p>Any UPI app works.</p>
          <p>You type the amount in your UPI app. It shows who you are paying before you confirm.</p>
        </div>
      </div>
      <div class="sp-row">
        <div>
          UPI ID
          <small class="sk-id">{UPI_ID}</small>
        </div>
        <button class="d-btn sm" onClick={() => void copy(UPI_ID, "UPI ID copied")}>
          Copy
        </button>
      </div>
    </section>
  );

  const github = () => (
    <section class="d-card sk-card">
      <h3 class="d-title">From anywhere</h3>
      <p>By card, once or every month. Needs a free GitHub account.</p>
      <div>
        <button class={`d-btn ${india ? "" : "primary"}`} onClick={() => void openGithub()}>
          Open GitHub Sponsors
        </button>
      </div>
      <Show when={browserFailed()}>
        <p class="sk-bad" role="alert">
          The browser did not open. Copy the link and paste it into your browser.
        </p>
        <div>
          <button class="d-btn sm" onClick={() => void copy(GITHUB_LINK, "Link copied")}>
            Copy the link
          </button>
        </div>
      </Show>
    </section>
  );

  return (
    <div class="sk">
      <p>Kynthos is free, with no ads. A donation helps with its upkeep and unlocks nothing: everyone gets the same app.</p>
      {india ? [upi(), github()] : [github(), upi()]}
    </div>
  );
}
