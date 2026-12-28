import { createSignal, Show } from "solid-js";
import { useToast } from "solid-notifications";
import { Apollo } from "../../../api/apollo/api";

/**
 * SteamGridDB key bar at the top of the Change pictures modal: shows saved state
 * with Change and Refresh art, or an inline paste-key field when missing or editing.
 */
export default function SteamGridDbKeyBar(props: {
  keySaved: boolean | null;
  refreshing?: boolean;
  onKeySaved: () => void;
  onRefresh: () => void;
}) {
  const { notify } = useToast();
  const [editing, setEditing] = createSignal(false);
  const [draft, setDraft] = createSignal("");
  const [busy, setBusy] = createSignal(false);

  async function saveKey() {
    if (busy()) return;
    const key = draft().trim();
    if (!key) {
      notify("Paste a key first", { type: "info" });
      return;
    }
    setBusy(true);
    const r = await Apollo.setSteamGridDbKey(key);
    setBusy(false);
    if (r.status === "error") {
      notify(r.error, { type: "error" });
      return;
    }
    setDraft("");
    setEditing(false);
    notify("Key saved", { type: "success" });
    props.onKeySaved();
  }

  return (
    <Show when={props.keySaved !== null}>
      <Show
        when={editing()}
        fallback={
          <Show
            when={props.keySaved}
            fallback={
              <div class="d-sgdb-bar needs">
                <div class="d-sgdb-copy">
                  <b>Add your free SteamGridDB key to browse covers, banners, and logos</b>
                  <small>Sign in at steamgriddb.com, copy your personal key, and paste it here.</small>
                </div>
                <div class="d-row" style={{ gap: "6px" }}>
                  <input
                    class="d-input"
                    type="password"
                    value={draft()}
                    placeholder="Paste key"
                    aria-label="SteamGridDB key"
                    autocomplete="off"
                    spellcheck={false}
                    style={{ width: "160px", height: "30px" }}
                    onInput={(e) => setDraft(e.currentTarget.value)}
                    onKeyDown={(e) => {
                      if (e.key === "Enter") {
                        e.preventDefault();
                        void saveKey();
                      }
                    }}
                  />
                  <button
                    type="button"
                    class="d-btn primary sm"
                    disabled={busy()}
                    onClick={() => void saveKey()}
                  >
                    {busy() ? "Saving..." : "Save key"}
                  </button>
                </div>
              </div>
            }
          >
            <div class="d-sgdb-bar">
              <div class="d-row" style={{ gap: "8px", "flex-wrap": "wrap" }}>
                <span class="d-dot" />
                <b class="d-small">SteamGridDB key</b>
                <span class="d-sgdb-mask">••••••••••••</span>
                <span class="d-tiny" style={{ color: "var(--d-ok)" }}>
                  Key saved
                </span>
              </div>
              <div class="d-row" style={{ gap: "6px" }}>
                <button
                  type="button"
                  class="d-btn ghost sm"
                  onClick={() => {
                    setDraft("");
                    setEditing(true);
                  }}
                >
                  Change
                </button>
                <button
                  type="button"
                  class="d-btn ghost sm"
                  disabled={props.refreshing}
                  onClick={() => props.onRefresh()}
                >
                  {props.refreshing ? "Refreshing..." : "Refresh art"}
                </button>
              </div>
            </div>
          </Show>
        }
      >
        <div class="d-sgdb-bar">
          <div class="d-row d-grow" style={{ gap: "8px", "min-width": "220px" }}>
            <b class="d-small" style={{ "white-space": "nowrap" }}>
              SteamGridDB key
            </b>
            <input
              class="d-input"
              type="password"
              value={draft()}
              placeholder="Paste your free key"
              aria-label="SteamGridDB key"
              autocomplete="off"
              spellcheck={false}
              style={{ height: "30px" }}
              onInput={(e) => setDraft(e.currentTarget.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter") {
                  e.preventDefault();
                  void saveKey();
                } else if (e.key === "Escape") {
                  e.stopPropagation();
                  setEditing(false);
                }
              }}
            />
          </div>
          <div class="d-row" style={{ gap: "6px" }}>
            <button
              type="button"
              class="d-btn ghost sm"
              disabled={busy()}
              onClick={() => setEditing(false)}
            >
              Cancel
            </button>
            <button
              type="button"
              class="d-btn primary sm"
              disabled={busy()}
              onClick={() => void saveKey()}
            >
              {busy() ? "Saving..." : "Save key"}
            </button>
          </div>
        </div>
      </Show>
    </Show>
  );
}
