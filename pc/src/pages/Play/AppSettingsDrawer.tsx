import { createEffect, createSignal, For, onCleanup, Show } from "solid-js";
import { createStore } from "solid-js/store";
import { open } from "@tauri-apps/plugin-dialog";
import { convertFileSrc } from "@tauri-apps/api/core";
import { useToast } from "solid-notifications";
import { X } from "lucide-solid";
import {
  commands,
  type AppRow,
  type ArtShape,
  type CoverCandidate,
  type Orientation,
} from "../../bindings";
import { Drawer, Field, Line, Seg, Toggle } from "../../components/Kynthos/Parts";
import createBasicChoicePopup from "../../Pop-Ups/Basic-Choice-PopUp/Basic-Choice-PopUp";
import { escapeHtml } from "../../helpers/html";
import { KynthosStore, patch } from "../../stores/kynthos";
import { AppsStore } from "../../stores/apps";
import { StreamingStore } from "../../stores/streaming";
import PicturePicker from "../Library-01/GamePage/PicturePicker";
import { BLANK_DRAFT, buildPatch, toDraft, type Draft } from "./appDraft";

const BOOSTS = [100, 130, 150].map((v) => ({ label: `${v}%`, value: v }));
const SHAPES: { label: string; value: Orientation }[] = [
  { label: "Landscape", value: "landscape" },
  { label: "Portrait", value: "portrait" },
];
const EXISTS_CHECK_MS = 350;
const DESKTOP_PICTURES: { label: string; shape: ArtShape }[] = [
  { label: "poster", shape: "portrait" },
  { label: "hero", shape: "hero" },
  { label: "logo", shape: "logo" },
];
const ART_SHAPES: ArtShape[] = ["portrait", "galaxy", "square", "landscape", "hero", "logo"];
const SGDB_ID_DIGITS = 9;

export function AppSettingsDrawer(props: {
  row: AppRow | null;
  onClose: () => void;
  onSaved: (outcome: "saved" | "queued") => void;
}) {
  const { notify } = useToast();
  const [draft, setDraft] = createStore<Draft>(
    props.row ? toDraft(props.row) : { ...BLANK_DRAFT }
  );
  const [exists, setExists] = createSignal<boolean | null>(null);
  const [saving, setSaving] = createSignal(false);
  const [covers, setCovers] = createSignal<CoverCandidate[] | null>(null);
  const [picking, setPicking] = createSignal<ArtShape | null>(null);

  // Read from the store so a saved id or picture is seen while the drawer stays open.
  const desktop = () =>
    AppsStore.rows().find((r) => r.uuid === props.row?.uuid)?.desktop ?? props.row?.desktop ?? null;
  const title = () => desktop()?.display_name ?? props.row?.name ?? "";

  const isDesktop = () =>
    props.row?.kind === "desktop" ||
    (!props.row?.cmd && Boolean(props.row?.name.toLowerCase().includes("desktop")));

  const canSave = () =>
    Boolean(desktop()) || (draft.name.trim().length > 0 && (isDesktop() || draft.cmd.trim().length > 0));

  function forgetPictures(key: string) {
    for (const shape of ART_SHAPES) KynthosStore.forgetArt(key, shape);
  }

  async function refreshDesktop() {
    await Promise.all([AppsStore.refresh(), StreamingStore.refresh()]);
  }

  /** The picker lists pictures of the saved id, so a newly typed one is saved first. */
  async function openPicker(shape: ArtShape) {
    const d = desktop();
    if (!d) return;
    const id = Number(draft.sgdbId);
    if (id !== (d.sgdb_game_id ?? 0)) {
      const r = await commands.apolloAppSave(props.row!.uuid, patch({ sgdb_game_id: id }));
      if (r.status === "error") return void notify(r.error.message, { type: "error" });
      forgetPictures(d.game_key);
      await refreshDesktop();
    }
    setPicking(shape);
  }

  createEffect(() => {
    const cmd = draft.cmd;
    if (!cmd.trim() || isDesktop()) {
      setExists(null);
      return;
    }
    const t = setTimeout(async () => {
      const r = await commands.apolloCommandExists(cmd);
      setExists(r.status === "ok" ? r.data : null);
    }, EXISTS_CHECK_MS);
    onCleanup(() => clearTimeout(t));
  });

  const quote = (p: string) => (p.includes(" ") ? `"${p}"` : p);

  async function browseProgram() {
    const picked = await open({
      filters: [{ extensions: ["exe", "bat", "cmd", "lnk"], name: "Programs" }],
      multiple: false,
      title: "Choose the program",
    });
    if (typeof picked !== "string") return;
    if (picked.toLowerCase().endsWith(".lnk")) {
      await readShortcut(picked);
      return;
    }
    setDraft({
      cmd: quote(picked),
      workingDir: draft.workingDir || picked.replace(/[\\/][^\\/]*$/, ""),
    });
  }

  async function fromShortcut() {
    const picked = await open({
      filters: [{ extensions: ["lnk"], name: "Shortcuts" }],
      multiple: false,
      title: "Choose a shortcut",
    });
    if (typeof picked === "string") {
      await readShortcut(picked);
    }
  }

  async function readShortcut(path: string) {
    const r = await commands.apolloReadShortcut(path);
    if (r.status === "error") {
      notify(r.error.message, { type: "error" });
      return;
    }
    const { arguments: args, target, working_dir: dir } = r.data;
    setDraft({
      cmd: `${quote(target)}${args ? ` ${args}` : ""}`,
      workingDir: dir || target.replace(/[\\/][^\\/]*$/, ""),
    });
  }

  async function browseFolder(field: "workingDir" | "backupSource" | "backupDest") {
    const picked = await open({ directory: true, multiple: false });
    if (typeof picked === "string") setDraft(field, picked);
  }

  async function searchCovers() {
    if (!draft.name.trim()) return;
    const r = await commands.apolloSearchCovers(draft.name);
    if (r.status === "error") {
      notify(r.error.message, { type: "error" });
      return;
    }
    setCovers(r.data.slice(0, 12));
  }

  async function save() {
    setSaving(true);
    const d = desktop();
    const r = await commands.apolloAppSave(
      props.row?.uuid ?? null,
      buildPatch(draft, props.row ? { ...props.row, desktop: d } : null)
    );
    setSaving(false);
    if (r.status === "error") {
      notify(r.error.message, { type: "error" });
      return;
    }
    if (d) {
      forgetPictures(d.game_key);
      void StreamingStore.refresh();
    }
    props.onSaved(r.data);
  }

  function remove() {
    const row = props.row;
    if (!row) return;
    createBasicChoicePopup({
      cancelLabel: "Keep it",
      confirmLabel: "Delete from host",
      infoMessage: `This removes <strong>${escapeHtml(title())}</strong> from the host's app list. The files stay on the disk.`,
      infoTitle: `Delete ${title()}?`,
      action: async () => {
        const r = await commands.apolloAppDelete(row.uuid);
        if (r.status === "error") {
          notify(r.error.message, { type: "error" });
          return;
        }
        props.onSaved(r.data);
      },
    });
  }

  const imageSrc = () =>
    props.row?.image_file ? convertFileSrc(props.row.image_file) : null;

  return (
    <Drawer
      // Escape belongs to the picture picker while it is open.
      onClose={() => !picking() && props.onClose()}
      width="44%"
      label={props.row ? `Edit ${title()}` : "Add an app"}
    >
      <div class="d-row d-between">
        <div class="d-title" style={{ "font-size": "17px" }}>
          {props.row ? `Edit: ${title()}` : "Add an app"}
        </div>
        <button type="button" class="d-btn sm ghost" onClick={props.onClose} aria-label="Close">
          <X size={14} />
        </button>
      </div>

      <Show when={imageSrc()}>
        <div
          class="pl-app-drawer-hero"
          style={{ "background-image": `url("${imageSrc()}")`, height: "100px", width: "100%" }}
        />
      </Show>

      <Field label="Name">
        <Show
          when={desktop()}
          fallback={<input class="d-input" value={draft.name} onInput={(e) => setDraft("name", e.currentTarget.value)} />}
        >
          <input
            class="d-input"
            value={draft.displayName}
            maxLength={80}
            placeholder="Windows Desktop"
            onInput={(e) => setDraft("displayName", e.currentTarget.value)}
          />
          <span class="d-tiny">Shown in Kynthos only. The streaming host keeps its own name.</span>
        </Show>
      </Field>

      <Show when={desktop()}>
        <Field label="Game pictures id">
          <div class="d-row" style={{ gap: "6px" }}>
            <input
              class="d-input"
              inputMode="numeric"
              maxLength={SGDB_ID_DIGITS}
              value={draft.sgdbId}
              onInput={(e) => {
                const digits = e.currentTarget.value.replace(/\D/g, "");
                e.currentTarget.value = digits;
                setDraft("sgdbId", digits);
              }}
            />
            <button type="button" class="d-btn sm ghost" onClick={() => setDraft("sgdbId", "")}>
              Clear
            </button>
          </div>
        </Field>
        <div class="d-card d-list" style={{ padding: "2px 12px" }}>
          <Line text="Game pictures">
            <div class="d-row" style={{ gap: "6px" }}>
              <For each={DESKTOP_PICTURES}>
                {(p) => (
                  <button type="button" class="d-chip ghost" onClick={() => void openPicker(p.shape)}>
                    {p.label}
                  </button>
                )}
              </For>
            </div>
          </Line>
        </div>
      </Show>

      <Show when={!isDesktop()}>
        <Field label="Program">
          <input
            class="d-input"
            value={draft.cmd}
            placeholder={'"C:\\Program Files\\App\\app.exe" --args'}
            onInput={(e) => setDraft("cmd", e.currentTarget.value)}
          />
          <div class="d-row" style={{ gap: "6px" }}>
            <button type="button" class="d-btn sm ghost" onClick={() => void browseProgram()}>
              Browse...
            </button>
            <button type="button" class="d-btn sm ghost" onClick={() => void fromShortcut()}>
              From a shortcut (.lnk)...
            </button>
            <Show when={exists() !== null}>
              <span class={`d-chip ${exists() ? "ok" : "warn"}`} style={{ "margin-left": "auto" }}>
                {exists() ? "✓ file exists" : "file not found"}
              </span>
            </Show>
          </div>
        </Field>

        <Field label="Working folder">
          <div class="d-row" style={{ gap: "6px" }}>
            <input
              class="d-input"
              value={draft.workingDir}
              onInput={(e) => setDraft("workingDir", e.currentTarget.value)}
            />
            <button type="button" class="d-btn sm ghost" onClick={() => void browseFolder("workingDir")}>
              Browse...
            </button>
          </div>
        </Field>
      </Show>

      <div class="d-row" style={{ gap: "16px", "align-items": "flex-start" }}>
        <Field label="Shape">
          <Seg value={draft.shape} options={SHAPES} onChange={(v) => setDraft("shape", v)} />
        </Field>
        <Show when={!isDesktop()}>
          <Field label="Resolution boost">
            <Seg value={draft.boost} options={BOOSTS} onChange={(v) => setDraft("boost", v)} />
          </Field>
        </Show>
      </div>

      <Show when={!isDesktop()}>
        <div class="d-card d-list" style={{ padding: "2px 12px" }}>
          <Line text="Game pictures" hint={draft.coverUrl ? "a new poster is picked" : undefined}>
            <button type="button" class="d-chip ghost" onClick={() => void searchCovers()}>
              pick a poster
            </button>
          </Line>
          <Show when={covers()}>
            {(list) => (
              <div class="d-row" style={{ "flex-wrap": "wrap", gap: "6px", padding: "10px 0" }}>
                <Show when={list().length} fallback={<span class="d-tiny">No pictures found for this name.</span>}>
                  <For each={list()}>
                    {(c) => (
                      <button
                        type="button"
                        class={`d-poster ${draft.coverUrl === c.url ? "sel" : ""}`}
                        style={{ "background-image": `url("${c.thumb}")`, height: "66px", width: "44px" }}
                        onClick={() => setDraft("coverUrl", c.url)}
                        aria-label="Use this poster"
                      />
                    )}
                  </For>
                </Show>
              </div>
            )}
          </Show>

          <Line text="Back up saves before launch">
            <Toggle on={draft.backupOn} onChange={(v) => setDraft("backupOn", v)} label="Back up saves" />
          </Line>
          <Show when={draft.backupOn}>
            <div style={{ display: "grid", gap: "8px", padding: "10px 0" }}>
              <div class="d-row" style={{ gap: "6px" }}>
                <input
                  class="d-input"
                  placeholder="Save folder"
                  value={draft.backupSource}
                  onInput={(e) => setDraft("backupSource", e.currentTarget.value)}
                />
                <button type="button" class="d-btn sm ghost" onClick={() => void browseFolder("backupSource")}>
                  Browse...
                </button>
              </div>
              <div class="d-row" style={{ gap: "6px" }}>
                <input
                  class="d-input"
                  placeholder="Back up to"
                  value={draft.backupDest}
                  onInput={(e) => setDraft("backupDest", e.currentTarget.value)}
                />
                <button type="button" class="d-btn sm ghost" onClick={() => void browseFolder("backupDest")}>
                  Browse...
                </button>
              </div>
            </div>
          </Show>

          <Line text="Quit when the stream ends">
            <Toggle on={draft.quit} onChange={(v) => setDraft("quit", v)} label="Quit when the stream ends" />
          </Line>

          <Line text="Run as administrator">
            <Toggle on={draft.elevated} onChange={(v) => setDraft("elevated", v)} label="Run as administrator" />
          </Line>
        </div>
      </Show>

      <div class="d-tiny">
        Saving never interrupts a stream: while something is streaming, Kynthos waits until it ends before writing the host's app list.
      </div>

      <div class="d-row" style={{ gap: "8px", "margin-top": "auto" }}>
        <Show when={props.row}>
          <button type="button" class="d-btn danger" onClick={remove}>
            Delete from host
          </button>
        </Show>
        <button type="button" class="d-btn ghost" style={{ "margin-left": "auto" }} onClick={props.onClose}>
          Cancel
        </button>
        <button
          type="button"
          class="d-btn primary"
          disabled={!canSave() || saving()}
          onClick={() => void save()}
        >
          {saving() ? "Saving..." : "Save"}
        </button>
      </div>

      <Show when={picking()}>
        {(shape) => (
          <PicturePicker
            game={{ fallback: imageSrc() ?? "", key: desktop()!.game_key, title: title() }}
            link={desktop()!}
            initial={shape()}
            close={() => {
              setPicking(null);
              void refreshDesktop();
            }}
            changed={(s) => KynthosStore.forgetArt(desktop()!.game_key, s)}
          />
        )}
      </Show>
    </Drawer>
  );
}
