import { createSignal, onMount, type JSX } from "solid-js";
import { confirm } from "@tauri-apps/plugin-dialog";
import { useToast } from "solid-notifications";
import { Apollo, type ApolloStatus } from "../../../api/apollo/api";
import { About } from "../../../api/about/api";
import { tapRow } from "../../../helpers/tapRow";

export default function StreamingHostCard(props: { onOpenDrawer: (drawer: "host") => void }): JSX.Element {
  const { notify } = useToast();
  const [status, setStatus] = createSignal<ApolloStatus | null>(null);
  const [tokenBusy, setTokenBusy] = createSignal(false);
  const [certBusy, setCertBusy] = createSignal(false);
  const [tokenNote, setTokenNote] = createSignal<string | null>(null);

  async function refresh() {
    try {
      const s = await Apollo.status();
      if (s.status === "ok") setStatus(s.data);
    } catch (e) {
      console.warn("Apollo status:", e);
    }
  }

  onMount(() => void refresh());

  async function createToken() {
    setTokenBusy(true);
    const r = await About.createScopedToken();
    setTokenBusy(false);
    if (r.status === "error") return notify(r.error, { type: "error" });
    const note = r.data?.note ?? (r.data?.created ? "Read-only API token created." : "No token was created.");
    setTokenNote(note);
    notify(note, { type: r.data?.created ? "success" : "info" });
    await refresh();
  }

  async function resetCert() {
    const ok = await confirm(
      "Reset the host certificate pin? Only do this after reinstalling the host.",
      { title: "Kynthos", kind: "warning" }
    );
    if (!ok) return;
    setCertBusy(true);
    const r = await Apollo.resetHostCertPin();
    setCertBusy(false);
    if (r.status === "error") return notify(r.error, { type: "error" });
    notify(r.data, { type: "success" });
    await refresh();
  }

  return (
    <div class="sp-card">
      <div class="sp-card-title">
        <h3>Streaming host</h3>
      </div>

      <div class="sp-row sp-tap" {...tapRow(() => props.onOpenDrawer("host"))}>
        <div>Host login</div>
        <span class="sp-v">{status()?.apollo_login_saved ? "saved" : "not saved"} ›</span>
      </div>

      <div class="sp-row">
        <div>
          Read-only API token
          <small>{tokenNote() || "For tools that only look at the host"}</small>
        </div>
        <button class="d-btn sm ghost" onClick={() => void createToken()} disabled={tokenBusy()}>
          {tokenBusy() ? "Creating..." : status()?.token_saved ? "Recreate" : "Create"}
        </button>
      </div>

      <div class="sp-row">
        <div>
          Reset the host certificate
          <small>Only after a host reinstall</small>
        </div>
        <button class="d-btn sm ghost" onClick={() => void resetCert()} disabled={certBusy()}>
          {certBusy() ? "Resetting..." : "Reset"}
        </button>
      </div>

      <div class="sp-row sp-tap" {...tapRow(() => props.onOpenDrawer("host"))}>
        <div>
          More host settings
          <small>Connected clients, manual sync, web UI</small>
        </div>
        <span class="sp-v">›</span>
      </div>
    </div>
  );
}
