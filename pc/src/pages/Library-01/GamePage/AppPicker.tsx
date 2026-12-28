import { createEffect, createMemo, createSignal, For, onMount, Show, type Accessor } from "solid-js";
import { PlayApi, type AppChoice } from "../../../api/play";

export type Picker = {
  apps: Accessor<AppChoice[] | null>;
  app: Accessor<AppChoice | null>;
  search: Accessor<string>;
  setApp: (a: AppChoice) => void;
  setSearch: (text: string) => void;
  load: () => Promise<void>;
  /** Puts an app chosen in Windows' file window in the list, picked. */
  addPicked: (a: AppChoice) => void;
};

const samePath = (a: AppChoice, b: AppChoice): boolean => a.path.toLowerCase() === b.path.toLowerCase();

export function createPicker(fail: (e: unknown) => void): Picker {
  const [apps, setApps] = createSignal<AppChoice[] | null>(null);
  const [app, setApp] = createSignal<AppChoice | null>(null);
  const [search, setSearch] = createSignal("");
  return {
    addPicked: (a) => {
      const known = apps()?.find((b) => samePath(a, b));
      if (!known) setApps([...(apps() ?? []), a]);
      setSearch("");
      setApp(known ?? a);
    },
    app,
    apps,
    load: async () => {
      setApp(null);
      setSearch("");
      setApps(null);
      try {
        setApps(await PlayApi.apps());
      } catch (e) {
        setApps([]);
        fail(e);
      }
    },
    search,
    setApp,
    setSearch,
  };
}

/** Every app on the PC with a search box: open ones first, then A to Z (round-107-app-picker.html). */
export default function AppPicker(props: { picker: Picker }) {
  let box!: HTMLInputElement;
  onMount(() => box.focus());
  const found = createMemo(() => {
    const words = props.picker.search().trim().toLowerCase();
    return (props.picker.apps() ?? []).filter((a) => a.name.toLowerCase().includes(words));
  });
  const open = () => found().filter((a) => a.open);
  const rest = () => found().filter((a) => !a.open).sort((a, b) => a.name.localeCompare(b.name));

  const group = (title: string, list: () => AppChoice[]) => (
    <Show when={list().length}>
      <div class="gp-grp">{title}</div>
      <For each={list()}>
        {(a) => {
          const on = () => props.picker.app() === a;
          let row!: HTMLButtonElement;
          createEffect(() => on() && row.scrollIntoView({ block: "nearest" }));
          return (
            <button ref={row} type="button" class={`gp-app ${on() ? "on" : ""}`} aria-pressed={on()} title={a.path} onClick={() => props.picker.setApp(a)}>
              <Show when={a.icon} fallback={<i />}>
                {(src) => <img src={src()} alt="" />}
              </Show>
              {a.name}
              <Show when={on()}>
                <b aria-hidden="true">✓</b>
              </Show>
            </button>
          );
        }}
      </For>
    </Show>
  );

  return (
    <>
      <input
        ref={box}
        class="d-input gp-search"
        placeholder="Search your apps"
        aria-label="Search your apps"
        value={props.picker.search()}
        onInput={(e) => props.picker.setSearch(e.currentTarget.value)}
      />
      <div class="gp-apps">
        <Show when={props.picker.apps()} fallback={<div class="gp-empty">Looking…</div>}>
          <Show
            when={found().length}
            fallback={
              <div class="gp-empty">
                {props.picker.search().trim()
                  ? `No app called "${props.picker.search().trim()}". Use Choose another to find it.`
                  : "No apps found. Use Choose another to find one."}
              </div>
            }
          >
            {group("Open now", open)}
            {group("All apps", rest)}
          </Show>
        </Show>
      </div>
    </>
  );
}
