import { createMemo, createSignal, For, Show } from "solid-js";
import { Portal } from "solid-js/web";
import { Trash2, X } from "lucide-solid";
import { useToast } from "solid-notifications";
import { KynthosStore } from "../../stores/kynthos";
import { Toggle, useDialogKeys } from "../../components/Kynthos/Parts";
import "../../styles/kynthos-picker.css";

const SWATCHES = ["#7dd3fc", "#4cd6a0", "#fbbf24", "#fb7185", "#818cf8"];

/** Manage collections modal (Play page): create, toggle phone visibility, delete, and pick games. */
export default function ManageCollectionsModal(props: { close: () => void }) {
  const { notify } = useToast();
  const [pickingId, setPickingId] = createSignal<string | null>(null);
  const [newName, setNewName] = createSignal("");
  const [newColor, setNewColor] = createSignal(SWATCHES[0]);
  const [confirmDeleteId, setConfirmDeleteId] = createSignal<string | null>(null);
  const [busy, setBusy] = createSignal(false);

  const focusBox = useDialogKeys(() => props.close());

  const pickingCollection = createMemo(() => {
    const id = pickingId();
    return id ? KynthosStore.collections().find((c) => c.id === id) ?? null : null;
  });

  async function createNew() {
    const name = newName().trim();
    if (!name || busy()) return;
    setBusy(true);
    const res = await KynthosStore.createCollection(name, newColor());
    setBusy(false);
    if (res.status === "error") {
      notify(res.error, { type: "error" });
      return;
    }
    setNewName("");
    notify(`Created ${res.data.name}`, { type: "success" });
  }

  async function togglePhone(id: string, show: boolean) {
    const res = await KynthosStore.updateCollection(id, { show_on_phone: show });
    if (res.status === "error") notify(res.error, { type: "error" });
  }

  async function removeCollection(id: string, name: string) {
    if (busy()) return;
    setBusy(true);
    const res = await KynthosStore.deleteCollection(id);
    setBusy(false);
    setConfirmDeleteId(null);
    if (res.status === "error") {
      notify(res.error, { type: "error" });
      return;
    }
    if (pickingId() === id) setPickingId(null);
    notify(`Removed ${name}`, { type: "success" });
  }

  async function togglePickGame(collId: string, gameKey: string, currentlyIn: boolean) {
    const coll = KynthosStore.collections().find((c) => c.id === collId);
    if (!coll || busy()) return;
    const next = currentlyIn
      ? coll.game_keys.filter((k) => k !== gameKey)
      : [...coll.game_keys, gameKey];
    setBusy(true);
    const res = await KynthosStore.setCollectionGames(collId, next);
    setBusy(false);
    if (res.status === "error") notify(res.error, { type: "error" });
  }

  return (
    <Portal>
      <div class="d-scrim" onMouseDown={(e) => e.target === e.currentTarget && props.close()}>
        <div
          class="d-modal"
          style={{ outline: "none", width: "min(600px, 100%)" }}
          role="dialog"
          aria-modal="true"
          aria-label={pickingCollection() ? `Games in ${pickingCollection()!.name}` : "Manage collections"}
          tabindex="-1"
          ref={focusBox}
        >
          <Show
            when={pickingCollection()}
            fallback={
              <>
                <div class="d-row d-between">
                  <h2>Manage collections</h2>
                  <button type="button" class="d-btn sm ghost" aria-label="Close" onClick={props.close}>
                    <X size={14} />
                  </button>
                </div>
                <div class="d-note">
                  Collections appear as filter chips on the Play page and sync to your phone's Play tab.
                </div>
                <div class="d-modal-body" style={{ gap: "8px" }}>
                  <Show
                    when={KynthosStore.collections().length > 0}
                    fallback={
                      <div class="d-tiny" style={{ padding: "8px 0" }}>
                        No collections yet. Create one below to group your games.
                      </div>
                    }
                  >
                    <For each={KynthosStore.collections()}>
                      {(c) => (
                        <div class="pl-coll-modal-row">
                          <div class="d-row d-grow" style={{ gap: "8px", "min-width": "0" }}>
                            <span class="pl-coll-dot lg" style={{ background: c.color }} />
                            <strong class="d-small" style={{ overflow: "hidden", "text-overflow": "ellipsis", "white-space": "nowrap" }}>
                              {c.name}
                            </strong>
                            <span class="d-tiny">
                              ({c.count} {c.count === 1 ? "game" : "games"})
                            </span>
                          </div>
                          <div class="d-row" style={{ gap: "10px", flex: "none" }}>
                            <button
                              type="button"
                              class="d-btn sm"
                              onClick={() => {
                                setConfirmDeleteId(null);
                                setPickingId(c.id);
                              }}
                            >
                              Pick games
                            </button>
                            <div class="d-row" style={{ gap: "6px" }}>
                              <span class="d-tiny">On phone</span>
                              <Toggle
                                on={c.show_on_phone}
                                onChange={(v) => void togglePhone(c.id, v)}
                                label={`Show ${c.name} on phone`}
                              />
                            </div>
                            <Show
                              when={confirmDeleteId() === c.id}
                              fallback={
                                <button
                                  type="button"
                                  class="d-btn sm ghost"
                                  aria-label={`Delete ${c.name}`}
                                  title={`Delete ${c.name}`}
                                  onClick={() => setConfirmDeleteId(c.id)}
                                >
                                  <Trash2 size={14} />
                                </button>
                              }
                            >
                              <div class="d-row" style={{ gap: "4px" }}>
                                <button
                                  type="button"
                                  class="d-btn sm danger"
                                  disabled={busy()}
                                  onClick={() => void removeCollection(c.id, c.name)}
                                >
                                  Delete
                                </button>
                                <button
                                  type="button"
                                  class="d-btn sm ghost"
                                  onClick={() => setConfirmDeleteId(null)}
                                >
                                  Keep
                                </button>
                              </div>
                            </Show>
                          </div>
                        </div>
                      )}
                    </For>
                  </Show>

                  <div class="pl-coll-create-box">
                    <div class="d-small" style={{ "font-weight": "600", "margin-bottom": "8px" }}>
                      Create a collection
                    </div>
                    <div class="d-row" style={{ gap: "8px", "flex-wrap": "wrap" }}>
                      <input
                        class="d-input d-grow"
                        style={{ "min-width": "180px", "font-family": "var(--d-sans)" }}
                        type="text"
                        placeholder="Collection name"
                        value={newName()}
                        onInput={(e) => setNewName(e.currentTarget.value)}
                        onKeyDown={(e) => {
                          if (e.key === "Enter") {
                            e.preventDefault();
                            void createNew();
                          }
                        }}
                      />
                      <div class="pl-swatches" role="radiogroup" aria-label="Collection colour">
                        <For each={SWATCHES}>
                          {(color) => (
                            <button
                              type="button"
                              class={`pl-swatch ${newColor() === color ? "on" : ""}`}
                              style={{ background: color }}
                              aria-label={`Colour ${color}`}
                              aria-checked={newColor() === color}
                              role="radio"
                              onClick={() => setNewColor(color)}
                            />
                          )}
                        </For>
                      </div>
                      <button
                        type="button"
                        class="d-btn primary sm"
                        disabled={!newName().trim() || busy()}
                        onClick={() => void createNew()}
                      >
                        Add
                      </button>
                    </div>
                  </div>
                </div>
                <div class="d-modal-foot" style={{ "justify-content": "flex-end" }}>
                  <button type="button" class="d-btn primary sm" onClick={props.close}>
                    Done
                  </button>
                </div>
              </>
            }
          >
            {(coll) => (
              <>
                <div class="d-row d-between">
                  <h2>Games in {coll().name}</h2>
                  <button type="button" class="d-btn sm ghost" aria-label="Close" onClick={props.close}>
                    <X size={14} />
                  </button>
                </div>
                <div class="d-modal-body" style={{ "max-height": "380px", gap: "6px" }}>
                  <For each={KynthosStore.games()}>
                    {(game) => {
                      const included = () => coll().game_keys.includes(game.key);
                      return (
                        <button
                          type="button"
                          class={`pl-pick-row ${included() ? "on" : ""}`}
                          aria-pressed={included()}
                          disabled={busy()}
                          onClick={() => void togglePickGame(coll().id, game.key, included())}
                        >
                          <span>{game.title}</span>
                          <span class="pl-pick-state">{included() ? "Included" : "Add"}</span>
                        </button>
                      );
                    }}
                  </For>
                </div>
                <div class="d-modal-foot d-between">
                  <button type="button" class="d-btn sm" onClick={() => setPickingId(null)}>
                    ‹ Back
                  </button>
                  <button type="button" class="d-btn primary sm" onClick={props.close}>
                    Done
                  </button>
                </div>
              </>
            )}
          </Show>
        </div>
      </div>
    </Portal>
  );
}
