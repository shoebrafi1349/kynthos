import { createResource, createSignal, Show } from "solid-js";
import { useToast } from "solid-notifications";
import { About, type HostAppMatch } from "../../../api/about/api";
import { AppsStore } from "../../../stores/apps";
import { StreamingStore } from "../../../stores/streaming";
import type { LibGame } from "../../../stores/kynthos";
import LinkHostAppModal from "./LinkHostAppModal";

/** "Not on your streaming host yet": link to an existing host app, or add a new one. */
export default function NotOnHostCard(props: { game: LibGame; add: () => Promise<void> }) {
  const { notify } = useToast();
  const [choosing, setChoosing] = createSignal(false);
  const [matches] = createResource(
    () => props.game.key,
    async (key): Promise<HostAppMatch[]> => {
      const r = await About.hostMatches(key);
      return r.status === "ok" && Array.isArray(r.data) ? r.data : [];
    },
  );
  const best = () => matches()?.find((m) => m.sameProgram) ?? matches()?.[0] ?? null;

  async function link(appId: string) {
    const r = await About.linkExisting(props.game.key, appId);
    if (r.status === "error") return void notify(r.error, { type: "error" });
    notify(`${props.game.title} linked to your streaming host`, { type: "success" });
    setChoosing(false);
    await StreamingStore.refresh();
    await AppsStore.refresh();
  }

  return (
    <div class="d-card gp-card">
      <div class="gp-card-head">
        <h3>Not on your streaming host yet</h3>
        <span class="d-chip warn">cannot stream</span>
      </div>
      <div class="d-small" style={{ margin: "8px 0" }}>
        The phone and TV only list games that are linked to an app on the streaming host.
      </div>
      <Show when={best()}>
        {(m) => (
          <div class="d-card" style={{ background: "var(--d-surface-2)", margin: "8px 0" }}>
            <div class="d-small">
              The streaming host already has an app called "{m().name}"
            </div>
            <Show when={m().reason}>
              <div class="d-tiny" style={{ color: m().sameProgram ? "var(--d-ok)" : undefined }}>
                {m().sameProgram ? "✓ " : ""}
                {m().reason}
              </div>
            </Show>
            <button class="d-btn primary sm" style={{ "margin-top": "8px" }} onClick={() => void link(m().id)}>
              Link to it
            </button>
          </div>
        )}
      </Show>
      <div class="d-row" style={{ gap: "8px", "flex-wrap": "wrap" }}>
        <button class="d-btn ghost sm" onClick={() => setChoosing(true)}>
          Choose another host app…
        </button>
        <button class="d-btn ghost sm" onClick={() => void props.add()}>
          Add as a new host app
        </button>
      </div>
      <div class="d-tiny" style={{ "margin-top": "8px" }}>
        Linking never creates a second entry on the host.
      </div>
      <Show when={choosing()}>
        <LinkHostAppModal
          title={props.game.title}
          host="streaming host"
          matches={matches() ?? []}
          apps={AppsStore.rows()}
          close={() => setChoosing(false)}
          link={link}
        />
      </Show>
    </div>
  );
}
