import { createSignal } from "solid-js";
import { commands, type PcExtra } from "../bindings";

const [pcExtra, setPcExtra] = createSignal<PcExtra | null>(null);

async function refreshPcExtra(): Promise<void> {
  try {
    const res = await commands.kynthosPcExtra();
    if (res.status === "ok") setPcExtra(res.data);
  } catch {
    // Memory and boot time are extras; the rows stay hidden when unreadable.
  }
}

export const PcExtraStore = { pcExtra, refreshPcExtra };
