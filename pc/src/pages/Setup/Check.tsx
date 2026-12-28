import { createSignal, For, onMount, Show, type JSX } from "solid-js";
import { open } from "@tauri-apps/plugin-dialog";
import Callout from "../../components/Setup/Callout";
import CheckRow from "../../components/Setup/CheckRow";
import Wiz, { Spacer } from "../../components/Setup/Wiz";
import { PlainWords, scrub } from "../../helpers/plainWords";
import { SetupStore } from "../../stores/setup";
import {
  checkDiskBad,
  checkEngineWillInstall,
  checkHasOtherHost,
  checkHideStartButton,
  checkMarkFor,
  checkNeedsAttention,
  checkResultWord,
  drivePrefix,
  isNotImplemented,
} from "../../stores/setupLogic";

/** Screens 2a and 2b: what Kynthos found on this PC, and what it will set up. */
export default function Check(): JSX.Element {
  const w = PlainWords.check;
  const [driveError, setDriveError] = createSignal(false);
  const [chosenDrive, setChosenDrive] = createSignal<string | null>(null);

  onMount(() => {
    if (!SetupStore.report()) void SetupStore.runCheck();
  });

  const items = () => SetupStore.report()?.items ?? [];
  const attention = () => checkNeedsAttention(items());
  const diskBad = () => checkDiskBad(items());
  const hasOtherHost = () => checkHasOtherHost(items());
  const canGo = () => SetupStore.report()?.canContinue ?? false;
  const engineWillInstall = () => checkEngineWillInstall(items());
  const hideStart = () => checkHideStartButton(items(), canGo());
  /** Only freeing space helps: the engine cannot go on another drive. */
  const systemShort = () => diskBad() && SetupStore.report()?.disk.systemShort === true;
  const currentDrive = () => SetupStore.report()?.disk.drive || "C:";

  async function pickDrive() {
    setDriveError(false);
    try {
      const folder = await open({ directory: true, multiple: false, title: w.chooseDrive });
      const drive = drivePrefix(typeof folder === "string" ? folder : null);
      if (!drive) return;
      if (await SetupStore.chooseDrive(drive)) setChosenDrive(drive);
      else setDriveError(true);
    } catch {
      setDriveError(true);
    }
  }

  return (
    <Wiz
      step={1}
      title={w.title}
      sub={attention() ? w.subAttention : w.sub}
      practice={SetupStore.isPractice()}
      footer={
        <>
          <button class="d-btn ghost" onClick={() => SetupStore.setView("welcome")}>
            {w.back}
          </button>
          <Spacer />
          <button
            class={systemShort() && hideStart() ? "d-btn primary big" : "d-link"}
            onClick={() => void SetupStore.runCheck()}
            disabled={SetupStore.checking()}
          >
            {w.recheck}
          </button>
          <Show when={diskBad() && !systemShort()}>
            <button
              class={hideStart() ? "d-btn primary big" : "d-btn"}
              disabled={SetupStore.checking()}
              onClick={() => void pickDrive()}
            >
              {w.chooseDrive}
            </button>
          </Show>
          <Show when={!hideStart()}>
            <button
              class={`d-btn ${canGo() ? "primary " : ""}big`}
              disabled={!canGo() || SetupStore.checking()}
              onClick={() => void SetupStore.start()}
            >
              {attention() && !hasOtherHost() ? w.anyway : w.setItUp}
            </button>
          </Show>
        </>
      }
    >
      <Show when={SetupStore.checking() && items().length === 0}>
        <div class="s-chk">
          <CheckRow mark={{ symbol: "", tone: "wait" }} working title={w.working} />
        </div>
      </Show>
      <Show when={SetupStore.error() && !SetupStore.checking()}>
        <Callout tone="bad" title={PlainWords.generic.wentWrong}>
          {isNotImplemented(SetupStore.error()) ? PlainWords.generic.notReady : scrub(SetupStore.error()?.message)}
        </Callout>
      </Show>
      <Show when={items().length > 0}>
        <div class="s-chk">
          <For each={items()}>
            {(item) => {
              const title = () =>
                item.id === "otherHost"
                  ? w.otherHostRowTitle
                  : scrub(item.title) || PlainWords.health.unknownItems[item.id] || item.id;
              const hint = () => {
                if (item.id === "otherHost") return w.otherHostRowDetail;
                if (item.id === "engine" && item.detail.includes("replace Sunshine")) {
                  return w.engineReplaceDetail;
                }
                return scrub(item.detail);
              };
              return (
                <CheckRow
                  mark={checkMarkFor(item)}
                  title={title()}
                  hint={hint()}
                  result={checkResultWord(item)}
                >
                  <Show when={item.id === "otherHost"}>
                    <div class="s-rowacts">
                      <button
                        class="d-btn sm ghost"
                        disabled={SetupStore.checking()}
                        onClick={() => SetupStore.stopForOtherHost()}
                      >
                        {w.keepMine}
                      </button>
                      <button
                        class="d-btn sm primary"
                        disabled={SetupStore.checking()}
                        onClick={() => void SetupStore.useOwnEngine()}
                      >
                        {w.useKynthos}
                      </button>
                    </div>
                  </Show>
                </CheckRow>
              );
            }}
          </For>
        </div>
      </Show>
      <Show when={chosenDrive() && !driveError()}>
        <Callout tone="info">{w.driveChosen(chosenDrive()!)}</Callout>
      </Show>
      <Show when={driveError()}>
        <Callout tone="bad">{w.driveFailed}</Callout>
      </Show>
      <Show when={hasOtherHost()}>
        <Callout title={w.otherHostTitle}>{w.otherHostBody}</Callout>
      </Show>
      <Show when={systemShort()}>
        <Callout title={w.systemShortTitle}>{w.systemShortBody}</Callout>
      </Show>
      <Show when={diskBad() && !systemShort()}>
        <Callout title={w.spaceTitle}>{w.spaceBody(currentDrive())}</Callout>
      </Show>
      <Show when={attention() && !hasOtherHost() && !diskBad()}>
        <Callout title={w.anywayTitle}>{w.anywayBody}</Callout>
      </Show>
      <Show when={!attention() && engineWillInstall()}>
        <Callout tone="info" title={w.permissionTitle}>
          {w.permissionBody}
        </Callout>
      </Show>
    </Wiz>
  );
}
