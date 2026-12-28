import type { JSX } from "solid-js";
import { PlainWords } from "../../../helpers/plainWords";
import { tapRow } from "../../../helpers/tapRow";

export default function HelpCard(props: {
  onOpen: (drawer: "help" | "report") => void;
}): JSX.Element {
  const w = PlainWords.help;
  return (
    <div class="sp-card sp-card-full">
      <div class="sp-card-title">
        <h3>{w.cardTitle}</h3>
      </div>
      <div class="sp-row sp-tap" {...tapRow(() => props.onOpen("help"))}>
        <div>
          {w.cardRow}
          <small>{w.cardRowSub}</small>
        </div>
        <span class="sp-v">{w.cardValue}</span>
      </div>
      <div class="sp-row sp-tap" {...tapRow(() => props.onOpen("report"))}>
        <div>
          {w.reportRow}
          <small>{w.reportRowSub}</small>
        </div>
        <span class="sp-v">{w.cardValue}</span>
      </div>
    </div>
  );
}
