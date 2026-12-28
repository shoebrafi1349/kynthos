import { Match, Switch, type JSX } from "solid-js";
import { SetupStore } from "../../stores/setup";
import "./setup.css";
import AwayFromHome from "./AwayFromHome";
import AwayWaiting from "./AwayWaiting";
import Check from "./Check";
import Connect from "./Connect";
import Failure from "./Failure";
import Install from "./Install";
import PlayNow from "./PlayNow";
import Ready from "./Ready";
import Stopped from "./Stopped";
import Welcome from "./Welcome";

/** Picks the assistant screen: the away-from-home screens when open, else what the setup engine's state says. */
export default function SetupRoot(): JSX.Element {
  return (
    <Switch fallback={<Welcome />}>
      <Match when={SetupStore.awayOpen() && SetupStore.away()?.state === "waiting"}>
        <AwayWaiting />
      </Match>
      <Match when={SetupStore.awayOpen()}>
        <AwayFromHome />
      </Match>
      <Match when={SetupStore.screen() === "check"}>
        <Check />
      </Match>
      <Match when={SetupStore.screen() === "stopped"}>
        <Stopped />
      </Match>
      <Match when={SetupStore.screen() === "install"}>
        <Install />
      </Match>
      <Match when={SetupStore.screen() === "failure"}>
        <Failure />
      </Match>
      <Match when={SetupStore.screen() === "connect"}>
        <Connect />
      </Match>
      <Match when={SetupStore.screen() === "ready"}>
        <Ready />
      </Match>
      <Match when={SetupStore.screen() === "done"}>
        <PlayNow />
      </Match>
    </Switch>
  );
}
