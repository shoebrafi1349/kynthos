import { createEffect, createSignal, For, onCleanup, onMount, Show, type JSX } from "solid-js";
import DOMPurify from "dompurify";
import { PlainWords } from "../../helpers/plainWords";
import { SetupStore } from "../../stores/setup";
import { cleanCode, clock24, hasLookalikes, isShortPass } from "../../stores/setupLogic";
import AllowDevice from "./AllowDevice";
import Callout from "./Callout";
import CodeBoxes from "./CodeBoxes";
import ConnectFrame, { type Variant } from "./ConnectFrame";
import DeviceRow from "./DeviceRow";
import { Spacer } from "./Wiz";

const CODE_LENGTH = 6;
/** After a code could not be made, wait this long before trying again (no tight retry loop). */
const RENEW_BACKOFF_MS = 5000;

/**
 * Screen 4 (a QR code, a one-time code, devices appearing as they connect) and, while a device is
 * asking, screen 4b (Allow this device?). Closing it throws the pairing code away. With `requestId` it opens
 * straight on that device's question ("Look at it" on Devices) and closes once it is answered. With `guest` the code
 * gives one friend a guest pass.
 */
export default function ConnectFlow(props: { variant: Variant; onDone: () => void; requestId?: string; guest?: boolean }): JSX.Element {
  const w = PlainWords.connect;
  const d = PlainWords.devices;
  const [typed, setTyped] = createSignal("");
  const [typedFailed, setTypedFailed] = createSignal(false);
  const [renewing, setRenewing] = createSignal(false);
  const [blockedUntil, setBlockedUntil] = createSignal(0);
  const [denyFailed, setDenyFailed] = createSignal(false);
  const [allowFailed, setAllowFailed] = createSignal(false);
  /** Opened for one device: the QR page stays away unless there is something to say, or that device is gone. */
  const [showPage, setShowPage] = createSignal(!props.requestId);
  let denyInFlight = false;

  onMount(() => void SetupStore.openConnect(props.variant === "wizard", props.guest).then(() => !first() && setShowPage(true)));
  onCleanup(() => void SetupStore.closeConnect());

  const asking = () => SetupStore.pendingRequests();
  const first = () => asking().find((q) => q.requestId === props.requestId) ?? asking()[0];
  const isDialog = () => props.variant === "dialog";

  // A code that ran out is replaced by a fresh one, so the screen never shows a dead code. A failed
  // attempt waits a few seconds before the next one, and nothing is renewed while a device is asking.
  createEffect(() => {
    if (!SetupStore.pairing() || SetupStore.secondsToExpiry() > 0 || renewing() || first()) return;
    if (Date.now() < blockedUntil()) return;
    setRenewing(true);
    void SetupStore.startPairing()
      .then((ok) => {
        if (!ok) setBlockedUntil(Date.now() + RENEW_BACKOFF_MS);
      })
      .finally(() => setRenewing(false));
  });

  const until = () => SetupStore.pairing()?.guestUntil ?? null;
  async function turnWifiOn() {
    if ((await SetupStore.setLanMode(true)) && props.guest) await SetupStore.startPairing();
  }

  const qr = () => {
    const svg = SetupStore.pairing()?.qrSvg ?? "";
    return svg ? DOMPurify.sanitize(svg, { USE_PROFILES: { svg: true, svgFilters: true } }) : "";
  };

  async function sendTypedCode() {
    setTypedFailed(false);
    const ok = await SetupStore.submitDeviceCode(typed());
    if (ok) setTyped("");
    else setTypedFailed(true);
  }

  /**
   * Esc during "Allow this device?": the PC still holds each request, so deny them explicitly (the
   * same command as Deny) before the dialog closes. Closing alone would drop only the local copy.
   * A click outside the dialog does nothing.
   */
  async function denyAllAndClose() {
    // Esc auto-repeat fires this many times: one run at a time, and never while an answer (maybe an
    // Allow) is already on its way to the PC.
    if (denyInFlight || SetupStore.answering()) return;
    denyInFlight = true;
    setDenyFailed(false);
    const open = [...asking()];
    const results = await Promise.all(open.map((q) => SetupStore.denyRequest(q.requestId)));
    denyInFlight = false;
    if (results.every(Boolean)) props.onDone();
    else {
      setDenyFailed(true);
      setShowPage(true);
    }
  }

  function afterAnswer(ok: boolean) {
    setAllowFailed(!ok);
    const somethingToSay = !ok || SetupStore.nameNotSaved() || SetupStore.hostNote() !== null;
    if (props.requestId && !somethingToSay && !first()) props.onDone();
    else setShowPage(true);
  }

  const wizardFooter = (
    <>
      <button class="d-link" onClick={() => void SetupStore.openAway()}>
        {w.awayLink}
      </button>
      <Spacer />
      <span class="d-tiny">{w.later}</span>
      <button class="d-btn primary big" onClick={() => void SetupStore.continueToReady()}>
        {w.continue}
      </button>
    </>
  );
  const dialogFooter = (
    <>
      <Spacer />
      <button class="d-btn ghost big" onClick={props.onDone}>
        {d.cancel}
      </button>
      <button class="d-btn primary big" onClick={props.onDone}>
        {d.close}
      </button>
    </>
  );

  return (
    <Show
      when={first()}
      fallback={
        <Show when={showPage()}>
        <ConnectFrame
          variant={props.variant}
          title={props.guest ? w.guestTitle : w.title}
          sub={props.guest ? w.guestSub : isDialog() ? w.dialogSub : w.sub}
          footer={isDialog() ? dialogFooter : wizardFooter}
          onClose={props.onDone}
        >
          <Show when={allowFailed()}>
            <Callout tone="bad">{w.allowFailed}</Callout>
          </Show>
          <Show when={denyFailed()}>
            <Callout tone="bad">{SetupStore.error()?.message ?? "The PC did not take the answer for a device that asked to connect."}</Callout>
          </Show>
          <Show when={SetupStore.abandoned()}>
            {(notice) => (
              <Callout
                tone="info"
                action={
                  <button class="d-btn sm" onClick={() => SetupStore.dismissAbandoned()}>
                    {w.dismiss}
                  </button>
                }
              >
                {w.abandoned(notice().address)}
              </Callout>
            )}
          </Show>
          <Show when={SetupStore.hostNote()}>{(note) => <Callout tone="info">{note()}</Callout>}</Show>
          <Show when={SetupStore.nameNotSaved()}>
            <Callout tone="info">{w.nameNotSaved}</Callout>
          </Show>
          <Show when={isDialog() && SetupStore.lan() && !SetupStore.lan()!.enabled}>
            <Callout
              tone="info"
              action={
                <button class="d-btn sm" onClick={() => void turnWifiOn()}>
                  {d.wifiTurnOn}
                </button>
              }
            >
              {props.guest ? w.guestWifiOff : d.wifiOffNote}
            </Callout>
          </Show>
          <Show when={props.guest && !SetupStore.pairing() && SetupStore.lan()?.enabled && SetupStore.error()}>
            {(e) => (
              <Callout
                tone="bad"
                action={
                  <button class="d-btn sm" onClick={() => void SetupStore.startPairing()}>
                    {w.newCode}
                  </button>
                }
              >
                {e().message}
              </Callout>
            )}
          </Show>
          <Show when={props.guest && until()}>
            {(end) => (
              <div class="s-guest">
                <b>{w.guestUntil(clock24(end()))}</b>
                <span>{isShortPass(end(), Date.now()) ? `${w.guestShort(clock24(end()))} ` : ""}{w.guestUntilBody}</span>
              </div>
            )}
          </Show>
          <Show when={!props.guest || SetupStore.pairing()}>
          <div class="s-pairrow">
            <div>
              <div class="s-qr" innerHTML={qr()} role="img" aria-label="QR code for the Kynthos app" />
              <div class="d-tiny" style={{ "margin-top": "8px", "text-align": "center" }}>
                {props.guest ? w.guestScanHint : w.scanHint}
              </div>
            </div>
            <div style={{ display: "grid", gap: "16px" }}>
              <div>
                <div class="d-eyebrow" style={{ "margin-bottom": "8px" }}>
                  {props.guest ? w.guestCodeTitle : w.codeTitle}
                </div>
                <CodeBoxes code={SetupStore.pairing()?.code} />
                <div class="d-tiny" style={{ "margin-top": "8px" }}>
                  {props.guest ? w.guestCodeHint : w.codeHint}{" "}
                  <button class="d-link" onClick={() => void SetupStore.startPairing()}>
                    {w.newCode}
                  </button>
                </div>
              </div>
              <div class="s-devs" aria-live="polite">
                <For each={props.guest ? SetupStore.peers().filter((p) => p.fresh) : SetupStore.peers()}>
                  {(p) => (
                    <DeviceRow
                      state="found"
                      name={p.name}
                      role={p.role}
                      fresh={p.fresh}
                      lastSeen={p.lastSeen}
                      onRemove={isDialog() ? () => void SetupStore.removeDevice(p.id) : undefined}
                    />
                  )}
                </For>
                <DeviceRow state="waiting" />
              </div>
              <Show when={!props.guest}>
              <div class="s-input">
                <input
                  class="d-input"
                  inputmode="numeric"
                  maxLength={CODE_LENGTH}
                  placeholder={w.tvCodePlaceholder}
                  aria-label={w.tvCodeHint}
                  value={typed()}
                  onInput={(e) => setTyped(cleanCode(e.currentTarget.value))}
                  onKeyDown={(e) => e.key === "Enter" && typed().length === CODE_LENGTH && void sendTypedCode()}
                />
                <button class="d-btn" disabled={typed().length !== CODE_LENGTH} onClick={() => void sendTypedCode()}>
                  {w.tvCodeButton}
                </button>
                <span class="d-tiny">{w.tvCodeHint}</span>
              </div>
              </Show>
              <Show when={typedFailed()}>
                <Callout tone="bad">{w.tvCodeError}</Callout>
              </Show>
              <div class="d-tiny">{props.guest ? w.guestAppHint : w.appHint}</div>
            </div>
          </div>
          </Show>
        </ConnectFrame>
        </Show>
      }
    >
      {(request) => (
        <AllowDevice
          variant={props.variant}
          request={request()}
          others={asking().length - 1}
          lookalike={hasLookalikes(asking())}
          onClose={() => void denyAllAndClose()}
          onAnswered={afterAnswer}
          previousFailed={allowFailed()}
        />
      )}
    </Show>
  );
}
