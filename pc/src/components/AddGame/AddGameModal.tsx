import { createSignal, Switch, Match, type JSX } from "solid-js";
import type { Navigator } from "@solidjs/router";
import { Folder, Search, X } from "lucide-solid";
import { useDialogKeys } from "../Kynthos/Parts";
import LocalWay from "./LocalWay";
import ScanWay from "./ScanWay";
import "../../styles/add-game.css";

export interface AddGameModalProps {
  onClose: () => void;
  navigate?: Navigator;
}

export type WayKind = "local" | "scan";

export default function AddGameModal(props: AddGameModalProps): JSX.Element {
  // The first way shown is "A game on this PC".
  const [way, setWay] = createSignal<WayKind>("local");
  const focusBox = useDialogKeys(() => props.onClose());

  return (
    <div
      class="ag-modal"
      role="dialog"
      aria-modal="true"
      aria-label="Add a game"
      onClick={(e) => {
        if (e.target === e.currentTarget) props.onClose();
      }}
    >
      <div class="ag-box" tabindex="-1" ref={focusBox} onClick={(e) => e.stopPropagation()}>
        <div class="ag-header">
          <div>
            <h3 class="ag-title">Add a game</h3>
            <p class="ag-subline">
              Any game, from anywhere. Kynthos adds it to your library and the streaming host, and fetches its pictures.
            </p>
          </div>
          <button type="button" class="ag-close-btn" onClick={props.onClose} aria-label="Close">
            <X size={18} />
          </button>
        </div>

        <div class="ag-ways">
          <button
            type="button"
            class={`ag-way ${way() === "local" ? "on" : ""}`}
            onClick={() => setWay("local")}
          >
            <span class="ag-glyph">
              <Folder size={20} />
            </span>
            <b>A game on this PC</b>
            <small>Pick its folder or program: Steam, other stores, PC ports, emulators</small>
          </button>

          <button
            type="button"
            class={`ag-way ${way() === "scan" ? "on" : ""}`}
            onClick={() => setWay("scan")}
          >
            <span class="ag-glyph">
              <Search size={20} />
            </span>
            <b>Find my games</b>
            <small>Looks in Steam, Epic, GOG and emulator folders</small>
          </button>
        </div>

        <div class="ag-body">
          <Switch>
            <Match when={way() === "local"}>
              <LocalWay onClose={props.onClose} />
            </Match>
            <Match when={way() === "scan"}>
              <ScanWay onClose={props.onClose} />
            </Match>
          </Switch>
        </div>
      </div>
    </div>
  );
}
