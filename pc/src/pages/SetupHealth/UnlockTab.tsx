import { createSignal, For, Match, onCleanup, onMount, Show, Switch, type JSX } from "solid-js";
import { Unlock } from "../../api/unlock/api";
import type { UnlockChange, UnlockPhone, UnlockState } from "../../api/unlock/types";
import { Toggle } from "../../components/Kynthos/Parts";

/** Phones and the log change while the page is open: a phone asks, or unlocks. */
const REFRESH_MS = 5_000;
const LOG_ROWS = 20;

type Note = { kind: "ok" | "bad"; text: string };

function day(at: string): string {
  return new Date(at).toLocaleDateString(undefined, {
    day: "numeric",
    month: "short",
    year: "numeric",
  });
}

function clock(at: string): string {
  return new Date(at).toLocaleTimeString(undefined, {
    hour: "2-digit",
    minute: "2-digit",
  });
}

function phoneHint(phone: UnlockPhone): string {
  if (phone.stopped) return "Turned off after too many wrong tries. Turn it on again if that was you.";
  if (!phone.checkNumber) return `Tap Wake and unlock on ${phone.name} once, then turn this on.`;
  if (phone.allowed) return `Paired ${day(phone.pairedAt)}`;
  return "New phone: off by default";
}

export default function UnlockTab(): JSX.Element {
  const [state, setState] = createSignal<UnlockState | null>(null);
  const [loadError, setLoadError] = createSignal<string | null>(null);
  const [busy, setBusy] = createSignal<"" | "setup" | "remove" | "lock" | "phone">("");
  const [note, setNote] = createSignal<Note | null>(null);
  let disposed = false;

  async function load() {
    const res = await Unlock.state();
    if (disposed || busy()) return;
    if (res.status === "ok") {
      setState(res.data);
      setLoadError(null);
    } else {
      setLoadError(res.error.message?.trim() || "Could not read Wake and unlock on this PC.");
    }
  }

  onMount(() => {
    void load();
    const timer = window.setInterval(() => void load(), REFRESH_MS);
    onCleanup(() => window.clearInterval(timer));
  });
  onCleanup(() => {
    disposed = true;
  });

  async function change(kind: "setup" | "remove" | "phone", run: typeof Unlock.setUp, doneText: string) {
    if (busy()) return;
    setBusy(kind);
    setNote(null);
    const res = await run();
    if (disposed) return;
    setBusy("");
    if (res.status === "error") {
      setNote({
        kind: "bad",
        text: res.error.message?.trim() || "That did not work. Try again.",
      });
      return;
    }
    const reply: UnlockChange = res.data;
    setState(reply.state);
    if (!reply.done) setNote({ kind: "bad", text: reply.message });
    else if (doneText) setNote({ kind: "ok", text: doneText });
  }

  const setUp = () => void change("setup", Unlock.setUp, "Wake and unlock is on.");
  const remove = () => void change("remove", Unlock.remove, "Wake and unlock is off and the saved password is gone.");

  const allow = (phone: UnlockPhone, allowed: boolean) =>
    void change("phone", () => Unlock.allowPhone(phone.id, allowed, phone.checkNumber), "");
  const powerOn = (phone: UnlockPhone, on: boolean) =>
    void change("phone", () => Unlock.powerOn(phone.id, on), on ? `${phone.name} can now unlock after power-on.` : "");
  const powerOnAway = (on: boolean) => void change("phone", () => Unlock.powerOnAway(on), "");
  const powerOnTidy = () => void change("phone", Unlock.powerOnTidy, "");

  async function lockNow() {
    if (busy()) return;
    setBusy("lock");
    setNote(null);
    const res = await Unlock.lockNow();
    if (disposed) return;
    setBusy("");
    if (res.status === "error") {
      setNote({
        kind: "bad",
        text: res.error.message?.trim() || "The PC did not lock. Try again.",
      });
    }
    void load();
  }

  return (
    <Show
      when={state()}
      fallback={
        <div class="shl-state-card" role="status">
          {loadError() ?? "Reading Wake and unlock..."}
        </div>
      }
    >
      {(s) => (
        <>
          <section class="shl-card">
            <div class="shl-card-head">
              <h2>Wake and unlock</h2>
              <span
                class={`shl-pill ${s().needsNewPassword || s().partial ? "problem" : s().setUp ? "ready" : "optional"}`}
              >
                {s().needsNewPassword
                  ? "Needs a new password"
                  : s().partial
                    ? "Not finished"
                    : s().setUp
                      ? "On"
                      : "Off"}
              </span>
            </div>
            <p class="shl-purpose">Let trusted phones wake this PC and sign in to Windows safely.</p>
            <ol class="shl-steps">
              <li>
                <b>One-time 2-minute pass.</b> When your phone taps Wake and unlock, Kynthos makes a pass that works once
                and expires after 2 minutes.
              </li>
              <li>
                <b>Password stays on Windows.</b> Your Windows password is stored by Windows, never sent to or kept on
                your phone.
              </li>
              <li>
                <b>Normal power-on stays locked.</b> Pressing the power button still stops at the Windows lock screen.
                Only a phone with Also after power-on can open it from there.
              </li>
            </ol>

            <Show when={note()}>
              {(n) => (
                <div class={`shl-note ${n().kind}`} role={n().kind === "bad" ? "alert" : "status"}>
                  {n().text}
                </div>
              )}
            </Show>

            <Switch>
              <Match when={s().needsNewPassword}>
                <div class="shl-line">
                  <div>
                    <b>Your Windows password changed</b>
                    <span>
                      Windows did not take the saved one, so phones cannot unlock until you enter the new one.
                    </span>
                  </div>
                  <button type="button" class="d-btn primary sm" disabled={!!busy()} onClick={setUp}>
                    {busy() === "setup" ? "Waiting for Windows..." : "Enter new password"}
                  </button>
                </div>
              </Match>
              <Match when={!s().setUp && s().folderProblem}>{(why) => <div class="shl-note warn">{why()}</div>}</Match>
              <Match when={!s().setUp}>
                <div class="shl-line">
                  <div>
                    <b>{s().partial ? "Finish turning on Wake and unlock" : "Turn on Wake and unlock"}</b>
                    <span>
                      Windows will ask for your password once and save it safely. New phones stay off until you allow
                      them.
                    </span>
                  </div>
                  <button type="button" class="d-btn primary sm" disabled={!!busy()} onClick={setUp}>
                    {busy() === "setup" ? "Waiting for Windows..." : "Turn on"}
                  </button>
                </div>
              </Match>
            </Switch>
          </section>

          <Show when={s().setUp}>
            <section class="shl-card">
              <h2>Phones that can unlock this PC</h2>
              <p class="shl-purpose">
                New phones are off by default until you turn their switch on here. First check that the phone shows the
                same number.
              </p>
              <For
                each={s().phones}
                fallback={<p class="shl-purpose">No phone is paired yet. Pair one under Devices.</p>}
              >
                {(phone) => (
                  <>
                    <div class="shl-line">
                      <div>
                        <b>{phone.name} can unlock this PC</b>
                        <span>{phoneHint(phone)}</span>
                        <Show when={phone.checkNumber && !phone.allowed}>
                          <span>
                            Number on the phone: <b class="shl-number">{phone.checkNumber}</b>
                          </span>
                        </Show>
                      </div>
                      <Toggle
                        on={phone.allowed}
                        disabled={!!busy() || (!phone.allowed && !phone.checkNumber)}
                        label={`${phone.name} can unlock this PC`}
                        onChange={(on) => allow(phone, on)}
                      />
                    </div>
                    <Show when={phone.allowed}>
                      <div class="shl-line shl-nested">
                        <div>
                          <b>Also after power-on</b>
                          <span>
                            {phone.powerOn
                              ? "This phone can do the first sign-in after the PC starts. It still needs your fingerprint."
                              : "Off: after the PC starts, the first sign-in needs your PIN or password."}
                          </span>
                        </div>
                        <Toggle
                          on={phone.powerOn}
                          disabled={!!busy()}
                          label={`${phone.name} also after power-on`}
                          onChange={(on) => powerOn(phone, on)}
                        />
                      </div>
                    </Show>
                  </>
                )}
              </For>
              <Show when={s().powerOnLeft.length}>
                <div class="shl-line">
                  <div>
                    <b>{s().powerOnLeft.join(", ")} can still do the first sign-in</b>
                    <span>It is not allowed any more, but it is still on the power-on list.</span>
                  </div>
                  <button type="button" class="d-btn primary sm" disabled={!!busy()} onClick={powerOnTidy}>
                    Remove
                  </button>
                </div>
              </Show>
            </section>
            <Show when={s().phones.some((phone) => phone.powerOn)}>
              <section class="shl-card">
                <div class="shl-line">
                  <div>
                    <b>After power-on, also away from home</b>
                    <span>
                      Keeps Tailscale connected before anyone signs in, so it works outside your home Wi-Fi too.
                    </span>
                  </div>
                  <Toggle
                    on={s().powerOnAway}
                    disabled={!!busy()}
                    label="After power-on, also away from home"
                    onChange={powerOnAway}
                  />
                </div>
              </section>
            </Show>
          </Show>

          <Show when={s().setUp || s().partial}>
            <section class="shl-card">
              <div class="shl-line">
                <div>
                  <b>Remove Wake and unlock</b>
                  <span>Removes the saved Windows password completely and turns off all phone unlocks.</span>
                </div>
                <button type="button" class="d-btn ghost sm" disabled={!!busy()} onClick={remove}>
                  {busy() === "remove" ? "Waiting for Windows..." : "Turn off"}
                </button>
              </div>
            </section>
          </Show>

          <section class="shl-card">
            <div class="shl-line">
              <div>
                <b>Lock this PC</b>
                <span>Locks the PC screen right away.</span>
              </div>
              <button type="button" class="d-btn ghost sm" disabled={!!busy()} onClick={() => void lockNow()}>
                Lock now
              </button>
            </div>
          </section>

          <section class="shl-card">
            <h2>Recent activity</h2>
            <For each={s().log.slice(0, LOG_ROWS)} fallback={<p class="shl-purpose">Nothing yet.</p>}>
              {(entry) => (
                <div class="shl-line shl-log">
                  <i class={`shl-dot ${entry.kind}`} aria-hidden="true" />
                  <div>
                    <b>
                      {clock(entry.at)} {entry.text}
                    </b>
                    <span>
                      {day(entry.at)}: {entry.detail}
                    </span>
                  </div>
                </div>
              )}
            </For>
          </section>
        </>
      )}
    </Show>
  );
}
