import { createEffect, createSignal, on, Show, type JSX } from "solid-js";
import type { DeviceAccess } from "../../api/remote/api";
import type { PairRequestEvent } from "../../api/setup/types";
import { PlainWords } from "../../helpers/plainWords";
import { SetupStore } from "../../stores/setup";
import { clock24, formatMatchNumber, friendlyDeviceName, matchPairs, readMatchNumber, roleForKind, validDeviceName } from "../../stores/setupLogic";
import Callout from "./Callout";
import ConnectFrame, { type Variant } from "./ConnectFrame";
import PhoneAccess from "./PhoneAccess";

/**
 * Screen 4b, Allow this device? (round-16-audit-fixes.html, 1b): the requesting address in the amber
 * box, the number to compare (six digits shown as "293 680"), what a phone may
 * do (round 109: Play only comes first), a name for the device, and Don't allow or Allow. A click outside
 * the dialog never answers; Esc denies (see `onClose`).
 */
export default function AllowDevice(props: {
  variant: Variant;
  request: PairRequestEvent;
  others: number;
  lookalike: boolean;
  onClose: () => void;
  /** The answer for the device before this one did not reach the PC. */
  previousFailed: boolean;
  /** After the PC took the answer, or did not. This dialog may already be gone by then. */
  onAnswered: (ok: boolean) => void;
}): JSX.Element {
  const w = PlainWords.connect;
  const [access, setAccess] = createSignal<DeviceAccess>("player");
  const startName = () => friendlyDeviceName(props.request.deviceName, props.request.deviceKind);
  const [name, setName] = createSignal(startName());

  // The same dialog stays up for the next device that asks: it starts with that device's own name.
  createEffect(
    on(
      () => props.request.requestId,
      () => {
        setName(startName());
        setAccess("player");
      },
      { defer: true },
    ),
  );

  const number = () => readMatchNumber(props.request);
  const pairs = () => matchPairs(number());
  const nameOk = () => validDeviceName(name()) !== null;

  /** Set for a guest pass. The PC decides that, and gives a guest play only whatever is sent from here. */
  const guestUntil = () => props.request.guestUntil || null;
  const isTv = () => roleForKind(props.request.deviceKind) === "tv";

  async function answer(approve: boolean) {
    const answered = props.onAnswered;
    const ok = approve
      ? await SetupStore.allowWithName(props.request, number(), name(), guestUntil() ? "player" : access())
      : await SetupStore.denyRequest(props.request.requestId);
    answered(ok);
  }

  const footer = (
    <>
      <button class="d-btn ghost big" disabled={SetupStore.answering()} onClick={() => void answer(false)}>
        {w.dontAllow}
      </button>
      <span class="s-sp" />
      <button class="d-btn primary big" disabled={SetupStore.answering() || !number() || !nameOk()} onClick={() => void answer(true)}>
        {w.allow}
      </button>
    </>
  );

  return (
    <ConnectFrame narrow variant={props.variant} title={guestUntil() ? w.guestAllowTitle : w.allowThis} sub={guestUntil() ? w.guestAllowSub : w.allowSub} footer={footer} onClose={props.onClose} onBackdrop={() => {}}>
      <div class="s-allow">
        <Show when={props.previousFailed}>
          <Callout tone="bad">{w.previousFailed}</Callout>
        </Show>
        <div class="s-ipbox">
          <span>{w.addressLabel}</span>
          <b>{props.request.fromIp || w.addressUnknown}</b>
        </div>
        <Show when={number()} fallback={<Callout tone="bad">{w.matchMissing}</Callout>}>
          <div class="s-bignum" role="img" aria-label={`Number ${pairs()[0]} ${pairs()[1]}`}>
            {formatMatchNumber(number())}
          </div>
          <div class="s-sub s-center">{w.matchHint}</div>
        </Show>
        <Show
          when={guestUntil()}
          fallback={
            <Show when={!isTv()} fallback={<p class="s-tvonly">{w.tvCanOnlyPlay}</p>}>
              <PhoneAccess value={access()} onChange={setAccess} />
            </Show>
          }
        >
          {(until) => (
            <div class="s-guest">
              <b>{w.guestBoxTitle}</b>
              <span>{w.guestBoxBody(clock24(until()))}</span>
              <span>{w.playNote}</span>
            </div>
          )}
        </Show>
        <label class="s-field">
          {w.nameLabel}
          <input
            class="d-input"
            type="text"
            maxLength={40}
            value={name()}
            aria-invalid={!nameOk()}
            onInput={(e) => setName(e.currentTarget.value)}
          />
        </label>
        <Show when={!nameOk()}>
          <div class="d-tiny s-bad">{w.nameInvalid}</div>
        </Show>
        <Show when={props.lookalike}>
          <Callout>{w.lookalike}</Callout>
        </Show>
        <Show when={props.others > 0}>
          <Callout tone="info">{w.moreWaiting(props.others)}</Callout>
        </Show>
        <div class="s-warnline">{guestUntil() ? w.guestOnlyIfHere : w.onlyIfYou}</div>
      </div>
    </ConnectFrame>
  );
}
