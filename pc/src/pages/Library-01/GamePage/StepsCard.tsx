import { createEffect, createSignal, For, on, Show } from "solid-js";
import { open as openDialog } from "@tauri-apps/plugin-dialog";
import { PlayApi, type Phase, type StepAction, type StepView } from "../../../api/play";
import { Toggle } from "../../../components/Kynthos/Parts";
import { playRuns } from "../../../stores/play";
import AppPicker, { createPicker } from "./AppPicker";
import type { Play } from "./usePlay";

type Kind = "menu" | "close" | "open" | "backup" | "command";

/** "Before and after playing": the person's steps. Made and changed only here, on the PC. */
export default function StepsCard(props: { play: Play; onBackupFirst: (on: boolean) => Promise<unknown> }) {
  const [adding, setAdding] = createSignal<{ phase: Phase; kind: Kind } | null>(null);
  createEffect(on(props.play.gameKey, () => setAdding(null)));

  const run = () => playRuns()[props.play.view()?.game_id ?? ""];
  const failed = () => [...(props.play.view()?.before ?? []), ...(props.play.view()?.after ?? [])].filter((s) => s.failed);

  const list = (phase: Phase, title: string, empty: string) => {
    const steps = () => props.play.view()?.[phase] ?? [];
    return (
      <>
        <div class="gp-sub">{title}</div>
        <Show when={phase === "after"}>
          <div class="d-tiny">Runs when the game closes, not when the stream ends.</div>
        </Show>
        <Show when={phase === "before"}>
          <div class={`gp-step ${props.play.view()?.backup_first ? "" : "off"}`}>
            <Toggle
              label="Copy saves before and after"
              on={!!props.play.view()?.backup_first}
              onChange={(v) => void props.onBackupFirst(v).then(() => props.play.run(PlayApi.view))}
            />
            <div class="t">
              Copy saves before and after
              <small>
                {props.play.view()?.backup_first
                  ? "Before the game starts and after it closes"
                  : props.play.view()?.has_save_folder
                    ? "Switched off"
                    : "Switch on to choose the save folder"}
              </small>
            </div>
          </div>
        </Show>
        <Show when={!steps().length && phase === "after"}>
          <div class="gp-empty">{empty}</div>
        </Show>
        <For each={steps()}>{(s, i) => <Row step={s} first={i() === 0} last={i() === steps().length - 1} />}</For>
        <Show when={!run()}>
          <Show
            when={adding()?.phase === phase}
            fallback={
              <button
                type="button"
                class="d-btn ghost gp-add"
                aria-label={`Add step: ${title}`}
                onClick={() => setAdding({ kind: "menu", phase })}
              >
                Add step
              </button>
            }
          >
            <Form
              play={props.play}
              phase={phase}
              kind={adding()!.kind}
              pick={(kind) => setAdding({ kind, phase })}
              close={() => setAdding(null)}
            />
          </Show>
        </Show>
      </>
    );
  };

  function Row(p: { step: StepView; first: boolean; last: boolean }) {
    const mark = () => run()?.marks[p.step.id];
    const bad = () => (run() ? mark() === "bad" : p.step.failed);
    const move = (up: boolean) => void props.play.run((k) => PlayApi.moveStep(k, p.step.id, up));
    return (
      <div class={`gp-step ${p.step.on ? "" : "off"}`}>
        <Show
          when={run()}
          fallback={
            <Toggle
              label={`Use step: ${p.step.name}`}
              on={p.step.on}
              onChange={(v) => void props.play.run((k) => PlayApi.setStepOn(k, p.step.id, v))}
            />
          }
        >
          <span class={`gp-mark ${mark() ?? ""}`} aria-label={p.step.on ? (mark() ?? "waiting") : "off"}>
            {mark() === "done" ? "✓" : mark() === "now" ? "…" : mark() === "bad" ? "!" : p.step.on ? "·" : "off"}
          </span>
        </Show>
        <Show when={p.step.icon}>{(src) => <img class="gp-step-app" src={src()} alt="" />}</Show>
        <div class="t">
          {p.step.name}
          <small class={bad() ? "bad" : ""}>
            {bad()
              ? `Did not work ${run() ? "just now" : "last time"}. The game still started.`
              : mark() === "now"
                ? "Working…"
                : p.step.on
                  ? p.step.detail
                  : "Switched off"}
          </small>
        </div>
        <Show when={!run()}>
          <div class="gp-acts tight">
            <button type="button" class="d-btn ghost ic" aria-label={`Move up: ${p.step.name}`} disabled={p.first} onClick={() => move(true)}>
              ↑
            </button>
            <button type="button" class="d-btn ghost ic" aria-label={`Move down: ${p.step.name}`} disabled={p.last} onClick={() => move(false)}>
              ↓
            </button>
            <button
              type="button"
              class="d-btn ghost ic"
              aria-label={`Remove: ${p.step.name}`}
              onClick={() => void props.play.run((k) => PlayApi.removeStep(k, p.step.id))}
            >
              ✕
            </button>
          </div>
        </Show>
      </div>
    );
  }

  return (
    <Show when={props.play.view()}>
      <section class="d-card gp-card gp-new" aria-label="Before and after playing">
        <div class="gp-card-head">
          <h3>Before and after playing</h3>
        </div>
        <Show when={!run() && failed().length}>
          <div class="gp-note warn" role="status">
            <b>Did not work last time:</b> {failed().map((s) => s.name).join(", ")}. The game still started.
          </div>
        </Show>
        <Show when={run()}>
          {(r) => (
            <div class="gp-note" role="status">
              {r().label}
            </div>
          )}
        </Show>
        {list("before", "Before the game starts", "Nothing happens before the game starts.")}
        {list("after", "After you stop", "Nothing happens after you stop.")}
      </section>
    </Show>
  );
}

function Form(props: { play: Play; phase: Phase; kind: Kind; pick: (k: Kind) => void; close: () => void }) {
  const picker = createPicker(props.play.fail);
  const [again, setAgain] = createSignal(true);
  const [program, setProgram] = createSignal("");
  const [args, setArgs] = createSignal("");
  const [wait, setWait] = createSignal(true);
  const [limit, setLimit] = createSignal(30);
  const [message, setMessage] = createSignal("");

  const forApp = () => props.kind === "close" || props.kind === "open";
  const offersAgain = () => props.kind === "close" && props.phase === "before";

  createEffect(
    on(
      () => props.kind,
      () => {
        if (forApp()) void picker.load();
      },
    ),
  );

  async function add(action: StepAction, reopen = false) {
    if (await props.play.run((k) => PlayApi.addStep(k, props.phase, action, reopen))) props.close();
  }

  function submit() {
    if (props.kind === "backup") return void add({ kind: "backup" });
    if (props.kind === "command") {
      if (!program().trim()) return void setMessage("Choose a program first.");
      return void add({ args: args(), kind: "command", limit_s: limit() || 30, program: program(), wait: wait() });
    }
    const chosen = picker.app();
    if (!chosen) return;
    const app = { name: chosen.name, path: chosen.path };
    void add({ app, kind: props.kind as "close" | "open" }, offersAgain() && again());
  }

  async function browse(forApp: boolean) {
    const file = await openDialog({
      filters: [{ extensions: forApp ? ["exe", "lnk"] : ["exe", "bat", "cmd"], name: "Programs" }],
      multiple: false,
      title: "Choose a program",
    });
    if (typeof file !== "string") return;
    if (!forApp) return void setProgram(file);
    setMessage("");
    try {
      picker.addPicked(await PlayApi.pickedApp(file));
    } catch (e) {
      setMessage(String(e));
    }
  }

  async function test() {
    setMessage("Testing…");
    try {
      setMessage(await PlayApi.testCommand(program(), args(), limit() || 30));
    } catch (e) {
      setMessage(String(e));
    }
  }

  const title = () =>
    ({ backup: "Back up saves", close: "Close an app", command: "Run my own command", menu: "Add a step", open: "Open an app" })[
      props.kind
    ];

  return (
    <div class="gp-form" onKeyDown={(e) => e.key === "Escape" && props.close()}>
      <h4>{title()}</h4>
      <Show
        when={props.kind !== "menu"}
        fallback={
          <div class="gp-menu">
            <button type="button" class="d-btn" onClick={() => props.pick("close")}>
              Close an app
            </button>
            <button type="button" class="d-btn" onClick={() => props.pick("open")}>
              Open an app
            </button>
            <Show when={props.phase === "after"}>
              <button type="button" class="d-btn" onClick={() => props.pick("backup")}>
                Back up saves
              </button>
            </Show>
            <button type="button" class="d-btn" onClick={() => props.pick("command")}>
              Run my own command
            </button>
          </div>
        }
      >
        <Show when={forApp()}>
          <AppPicker picker={picker} />
          <Show when={props.kind === "close" && picker.app()?.near_clock}>
            <div class="gp-note">
              {picker.app()!.name} keeps running near the clock when you close its window. Kynthos will shut it down fully.
            </div>
          </Show>
          <Show when={offersAgain()}>
            <label class="gp-pick">
              <input type="checkbox" checked={again()} onChange={(e) => setAgain(e.currentTarget.checked)} />
              Open it again after you stop
            </label>
          </Show>
        </Show>
        <Show when={props.kind === "backup"}>
          <span>
            {props.play.view()?.has_save_folder
              ? "Keeps a copy of this game's save folder after you stop playing."
              : "Choose the save folder first, under On this PC."}
          </span>
        </Show>
        <Show when={props.kind === "command"}>
          <label class="gp-field">
            Program
            <span class="d-row">
              <input class="d-input" value={program()} placeholder="Choose a program" onInput={(e) => setProgram(e.currentTarget.value)} />
              <button type="button" class="d-btn ghost" onClick={() => void browse(false)}>
                Choose
              </button>
            </span>
          </label>
          <label class="gp-field">
            Arguments (extra words for the program, can be empty)
            <input class="d-input" value={args()} onInput={(e) => setArgs(e.currentTarget.value)} />
          </label>
          <label class="gp-pick">
            <input type="checkbox" checked={wait()} onChange={(e) => setWait(e.currentTarget.checked)} />
            Wait until it finishes
          </label>
          <Show when={wait()}>
            <label class="gp-field">
              Give up after (seconds)
              <input
                class="d-input gp-limit"
                type="number"
                min="1"
                max="600"
                value={limit()}
                onInput={(e) => setLimit(Number(e.currentTarget.value))}
              />
            </label>
          </Show>
        </Show>
        <Show when={message()}>
          <span role="status">{message()}</span>
        </Show>
      </Show>
      <div class="gp-acts">
        <Show when={props.kind !== "menu"}>
          <button
            type="button"
            class="d-btn primary"
            disabled={(forApp() && !picker.app()) || (props.kind === "backup" && !props.play.view()?.has_save_folder)}
            onClick={submit}
          >
            Add step
          </button>
        </Show>
        <Show when={forApp()}>
          <button type="button" class="d-btn ghost" onClick={() => void browse(true)}>
            Choose another
          </button>
        </Show>
        <Show when={props.kind === "command"}>
          <button type="button" class="d-btn ghost" onClick={() => void test()}>
            Test
          </button>
        </Show>
        <button type="button" class="d-btn ghost" onClick={props.close}>
          Cancel
        </button>
      </div>
    </div>
  );
}
