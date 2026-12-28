import { createSignal, For, Show, type JSX } from "solid-js";
import { SetupHealth } from "../../api/setupHealth/api";
import type { Item } from "../../api/setupHealth/types";

export type Guide = {
  /** The check this guide belongs to. */
  id: "wol" | "tailscale";
  title: string;
  text: string;
  steps: string[];
  link?: { label: string; url: string };
};

export const GUIDES: Record<Guide["id"], Guide> = {
  tailscale: {
    id: "tailscale",
    link: { label: "Download Tailscale", url: "https://tailscale.com/download" },
    steps: [
      "Download and install Tailscale on this PC and on your phone.",
      "Sign in with the same account on both devices.",
      "Leave Tailscale running in the Windows system tray.",
    ],
    text: "Tailscale is free personal software that creates a private encrypted connection between your phone and this PC when you leave home.",
    title: "Away setup with Tailscale",
  },
  wol: {
    id: "wol",
    steps: [
      "Plug this PC into your router with a network cable.",
      "In Windows Device Manager, open your network adapter properties and tick Allow this device to wake the computer and Wake on Magic Packet.",
      "In the motherboard's BIOS, turn on Resume by PCI-E Device (or Wake-on-LAN).",
    ],
    text: "Your phone sends a small wake signal over your home network. This PC needs Wake-on-LAN turned on to listen while asleep.",
    title: "Wake from sleep (Wake-on-LAN)",
  },
};

/** Steps to follow and one Check, with what Kynthos really found. */
export default function GuideTab(props: { guide: Guide; onOpenLink: (url: string) => void }): JSX.Element {
  const [busy, setBusy] = createSignal(false);
  const [found, setFound] = createSignal<Pick<Item, "status" | "summary"> | null>(null);

  async function check() {
    setBusy(true);
    const id = props.guide.id;
    const res = await SetupHealth.check(id);
    setBusy(false);
    const item = res.status === "ok" ? res.data.items.find((i) => i.id === id) : undefined;
    setFound(item ?? { status: "problem", summary: "Could not check this right now. Try again." });
  }

  return (
    <section class="shl-card">
      <h2>{props.guide.title}</h2>
      <p class="shl-purpose">{props.guide.text}</p>
      <ol class="shl-steps">
        <For each={props.guide.steps}>{(step) => <li>{step}</li>}</For>
      </ol>
      <Show when={found()}>
        {(f) => (
          <div class={`shl-note ${f().status === "ready" ? "ok" : "warn"}`} role="status">
            {f().summary}
          </div>
        )}
      </Show>
      <div class="shl-actions">
        <Show when={props.guide.link}>
          {(link) => (
            <button type="button" class="d-btn ghost sm" onClick={() => props.onOpenLink(link().url)}>
              {link().label}
            </button>
          )}
        </Show>
        <button type="button" class="d-btn primary sm" disabled={busy()} onClick={() => void check()}>
          {busy() ? "Checking..." : "Check"}
        </button>
      </div>
    </section>
  );
}
