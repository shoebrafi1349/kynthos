import { createSignal, For, onMount, Show } from "solid-js";
import type { JSX } from "solid-js";
import { CheckCircle, Cast, Key, Loader2, RefreshCw, Shield, Smartphone, Trash2, User, XCircle } from "lucide-solid";
import { useToast } from "solid-notifications";
import Button from "../../../../components/UI/Button/Button";
import { Apollo, type ApolloStatus } from "../../../../api/apollo/api";
import HostAccess from "./HostAccess";
import HostCertCard from "./HostCertCard";
import TravelModeCard from "./TravelModeCard";

type PairedClient = { name: string; uuid: string };

/** The host's client list returns `named_certs`: one entry per paired device. */
function readClients(raw: unknown): PairedClient[] {
    const certs = (raw as { named_certs?: unknown[] } | null)?.named_certs ?? [];
    return certs
        .map((c) => c as { name?: string; uuid?: string })
        .filter((c) => !!c.uuid)
        .map((c) => ({ name: c.name || "Unnamed device", uuid: c.uuid! }));
}

const inputClass =
    "w-full pl-10 pr-3 py-2.5 bg-background border border-secondary-20 rounded-lg text-text placeholder:text-muted focus:border-accent focus:outline-none transition-colors";

function ApolloSettingsPage(): JSX.Element {
    const { notify } = useToast();
    const [status, setStatus] = createSignal<ApolloStatus | null>(null);
    const [checking, setChecking] = createSignal(false);
    const [username, setUsername] = createSignal("");
    const [password, setPassword] = createSignal("");
    const [syncing, setSyncing] = createSignal(false);
    const [clients, setClients] = createSignal<PairedClient[]>([]);

    async function refresh() {
        setChecking(true);
        const s = await Apollo.status();
        setChecking(false);
        if (s.status === "ok") {
            setStatus(s.data);
            if (s.data.reachable) {
                const c = await Apollo.clients();
                if (c.status === "ok") setClients(readClients(c.data));
            }
        }
    }

    onMount(refresh);

    async function saveLogin() {
        const r = await Apollo.setLogin(username().trim(), password());
        if (r.status === "error") return notify(r.error, { type: "error" });
        setPassword("");
        notify("Login saved", { type: "success" });
        await refresh();
    }

    async function syncNow() {
        setSyncing(true);
        const pulled = await Apollo.sync();
        const imported = await Apollo.importUnlinked();
        setSyncing(false);
        if (pulled.status === "error") return notify(pulled.error, { type: "error" });
        const added = imported.status === "ok" ? imported.data.length : 0;
        notify(
            `Synced with the host: ${added} imported, ${pulled.data.adopted.length} updated, ${pulled.data.unlinked.length} removed`,
            { type: "success" }
        );
    }

    async function unpair(client: PairedClient) {
        const r = await Apollo.unpair(client.uuid);
        if (r.status === "error") return notify(r.error, { type: "error" });
        setClients(clients().filter((c) => c.uuid !== client.uuid));
        notify(`Unpaired ${client.name}`, { type: "success" });
    }

    return (
        <div class="flex flex-col gap-6 h-full w-auto p-3">
            <div class="flex items-center gap-3">
                <div class="p-2 bg-accent/10 rounded-lg">
                    <Cast class="w-6 h-6 text-accent" />
                </div>
                <div>
                    <h1 class="text-2xl font-bold text-text">Streaming host</h1>
                    <p class="text-sm text-muted">
                        Installed games are added to the streaming host automatically, with a cover.
                    </p>
                </div>
            </div>

            {/* Connection */}
            <div class="bg-background-30 border border-secondary-20 rounded-xl p-5 flex items-center justify-between gap-4">
                <div class="flex items-center gap-3">
                    <Show
                        when={status()?.reachable}
                        fallback={<XCircle class="w-5 h-5 text-red-400" />}
                    >
                        <CheckCircle class="w-5 h-5 text-green-500" />
                    </Show>
                    <div>
                        <p class="text-text font-medium">
                            {status()?.reachable
                                ? `Connected to ${status()!.host_name || (status()?.host_label ?? "the streaming host")}`
                                : status()?.apollo_login_saved
                                    ? `Cannot reach ${status()?.host_label ?? "the streaming host"}`
                                    : `${status()?.host_label ?? "the streaming host"} login not saved`}
                        </p>
                        <Show when={status()?.error}>
                            <p class="text-sm text-red-300/80">{status()!.error}</p>
                        </Show>
                        <Show when={status()}>
                            <p class="text-sm text-muted" title={status()!.host_config_dir}>
                                Host: {status()!.host_label} (service {status()!.host_service_name})
                            </p>
                        </Show>
                    </div>
                </div>
                <div class="flex gap-2">
                    <Button
                        variant="bordered"
                        onClick={refresh}
                        label={checking() ? "Checking..." : "Check"}
                        icon={checking() ? <Loader2 class="w-4 h-4 animate-spin" /> : <RefreshCw class="w-4 h-4" />}
                    />
                    <Button
                        variant="solid"
                        onClick={syncNow}
                        disabled={!status()?.reachable || syncing()}
                        label={syncing() ? "Syncing..." : "Sync now"}
                    />
                </div>
            </div>

            {/* Apollo login */}
            <div class="bg-background-30 border border-secondary-20 rounded-xl p-5 flex flex-col gap-3">
                <h3 class="text-lg font-semibold text-text">Host web login</h3>
                <p class="text-sm text-muted">
                    The username and password you use at https://localhost:47990.
                </p>
                <div class="grid grid-cols-1 md:grid-cols-[1fr_1fr_auto] gap-2">
                    <div class="relative">
                        <User class="absolute left-3 top-1/2 -translate-y-1/2 w-4 h-4 text-muted" />
                        <input
                            class={inputClass}
                            placeholder="Username"
                            autocomplete="off"
                            value={username()}
                            onInput={(e) => setUsername(e.currentTarget.value)}
                        />
                    </div>
                    <div class="relative">
                        <Key class="absolute left-3 top-1/2 -translate-y-1/2 w-4 h-4 text-muted" />
                        <input
                            class={inputClass}
                            type="password"
                            placeholder={status()?.apollo_login_saved ? "Saved (enter to replace)" : "Password"}
                            value={password()}
                            onInput={(e) => setPassword(e.currentTarget.value)}
                        />
                    </div>
                    <Button
                        variant="solid"
                        onClick={saveLogin}
                        disabled={!username().trim() || !password()}
                        label="Save"
                    />
                </div>
            </div>

            <TravelModeCard />

            <HostAccess />

            <HostCertCard notify={notify} />

            {/* Devices */}
            <div class="bg-background-30 border border-secondary-20 rounded-xl p-5 flex flex-col gap-3">
                <h3 class="text-lg font-semibold text-text">Paired devices</h3>
                <Show
                    when={clients().length > 0}
                    fallback={<p class="text-sm text-muted">No paired phones or TVs found.</p>}
                >
                    <ul class="flex flex-col divide-y divide-secondary-20">
                        <For each={clients()}>
                            {(client) => (
                                <li class="flex items-center justify-between py-2.5">
                                    <span class="flex items-center gap-2 text-text">
                                        <Smartphone class="w-4 h-4 text-muted" />
                                        {client.name}
                                    </span>
                                    <button
                                        onClick={() => unpair(client)}
                                        class="flex items-center gap-2 px-3 py-1.5 text-sm text-red-400 hover:text-red-300 hover:bg-red-500/10 rounded-lg transition-colors"
                                    >
                                        <Trash2 class="w-4 h-4" />
                                        Unpair
                                    </button>
                                </li>
                            )}
                        </For>
                    </ul>
                </Show>
            </div>

            <div class="bg-emerald-500/10 border border-emerald-500/30 rounded-lg p-4 flex items-start gap-3">
                <Shield class="w-5 h-5 text-emerald-500 flex-shrink-0 mt-0.5" />
                <p class="text-sm text-emerald-200">
                    The login and API key are stored in Windows Credential Manager, not in Kynthos's settings files.
                </p>
            </div>
        </div>
    );
}

export default ApolloSettingsPage;
