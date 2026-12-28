import { createSignal, onMount, Show } from "solid-js";
import { useToast } from "solid-notifications";
import Button from "../../../../components/UI/Button/Button";
import { About } from "../../../../api/about/api";

/** Who may do what on the streaming host: automatic permissions for new devices, read-only token. */
export default function HostAccess() {
  const { notify } = useToast();
  const [enabled, setEnabled] = createSignal(false);
  const [known, setKnown] = createSignal(false);
  const [tokenNote, setTokenNote] = createSignal<string | null>(null);
  const [busy, setBusy] = createSignal(false);

  onMount(async () => {
    const r = await About.autoGrantStatus();
    if (r.status === "ok") {
      setEnabled(!!r.data?.auto_grant_permissions);
      setKnown(true);
    }
  });

  async function toggle() {
    const next = !enabled();
    const r = await About.setAutoGrant(next);
    if (r.status === "error") return notify(r.error, { type: "error" });
    setEnabled(next);
    notify(next ? "New phones and TVs get full permissions" : "New phones and TVs stay restricted", { type: "success" });
  }

  async function createToken() {
    setBusy(true);
    const r = await About.createScopedToken();
    setBusy(false);
    if (r.status === "error") return notify(r.error, { type: "error" });
    const note = r.data?.note ?? (r.data?.created ? "Read-only API token created." : "No token was created.");
    setTokenNote(note);
    notify(note, { type: r.data?.created ? "success" : "info" });
  }

  return (
    <div class="bg-background-30 border border-secondary-20 rounded-xl p-5 flex flex-col gap-4">
      <h3 class="text-lg font-semibold text-text">Access</h3>
      <div class="flex items-center justify-between gap-4">
        <div>
          <p class="text-text">Give new phones and TVs full permissions automatically</p>
          <p class="text-sm text-muted">
            Without this, a newly paired device can browse but cannot launch apps until its permissions are copied.
          </p>
        </div>
        <button
          type="button"
          role="switch"
          aria-checked={enabled()}
          aria-label="Give new phones and TVs full permissions automatically"
          class={`d-toggle ${enabled() ? "on" : ""}`}
          disabled={!known()}
          onClick={() => void toggle()}
        />
      </div>
      <div class="flex items-center justify-between gap-4">
        <div>
          <p class="text-text">Read-only API token</p>
          <p class="text-sm text-muted">For tools that only need to look at the host, never change it.</p>
          <Show when={tokenNote()}>
            <p class="text-sm text-muted">{tokenNote()}</p>
          </Show>
        </div>
        <Button
          variant="bordered"
          onClick={createToken}
          disabled={busy()}
          label={busy() ? "Creating..." : "Create read-only API token"}
        />
      </div>
    </div>
  );
}
