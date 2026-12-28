import PageHead from "../../components/Kynthos/PageHead";
import { createSignal, Show, type JSX } from "solid-js";
import { Clock, Plus } from "lucide-solid";
import ConnectFlow from "../../components/Setup/ConnectFlow";
import { PlainWords } from "../../helpers/plainWords";
import PairedDevicesCard from "./PairedDevicesCard";
import ReachPcCard from "./ReachPcCard";
import "../../styles/devices.css";

export default function Devices(): JSX.Element {
  const [openAdd, setOpenAdd] = createSignal(false);
  /** Set when "Look at it" was pressed: the dialog opens on that device's question. */
  const [lookAt, setLookAt] = createSignal<string | undefined>();

  const [guest, setGuest] = createSignal(false);

  function openDialog(requestId?: string, asGuest = false) {
    setGuest(asGuest);
    setLookAt(requestId);
    setOpenAdd(true);
  }

  return (
    <div class="d-body">
      <PageHead title="Devices" time="dusk">
        <button class="d-btn" onClick={() => openDialog(undefined, true)}>
          <Clock size={16} /> {PlainWords.devices.guestButton}
        </button>
        <button class="d-btn primary" onClick={() => openDialog()}>
          <Plus size={16} /> Add a phone or TV
        </button>
      </PageHead>

      <div class="dev-cols">
        <PairedDevicesCard onAddDevice={() => openDialog()} onLook={(id) => openDialog(id)} />
        <ReachPcCard />
      </div>

      <Show when={openAdd()}>
        <ConnectFlow variant="dialog" requestId={lookAt()} guest={guest()} onDone={() => setOpenAdd(false)} />
      </Show>
    </div>
  );
}
