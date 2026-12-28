import type { JSX } from "solid-js";
import ConnectFlow from "../../components/Setup/ConnectFlow";

/** Screens 4 and 4b in the assistant: the footer buttons move the assistant on, so nothing closes here by itself. */
export default function Connect(): JSX.Element {
  return <ConnectFlow variant="wizard" onDone={() => undefined} />;
}
