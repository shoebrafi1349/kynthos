import { createSignal, For, Show } from "solid-js";
import { Cast, X } from "lucide-solid";
import { useToast } from "solid-notifications";
import { Apollo, type PendingExe } from "../../../api/apollo/api";
import { StreamingStore } from "../../../stores/streaming";

const fileName = (p: string) => p.split(/[\\/]/).pop() ?? p;

/** Games held back from auto-add to the host because more than one exe looked like the game. */
export default function PendingExeBanner() {
    const { notify } = useToast();
    const [working, setWorking] = createSignal<string | null>(null);

    async function choose(p: PendingExe, exe: string) {
        setWorking(p.game_key);
        const r = await Apollo.addGame({ game_key: p.game_key, title: p.title, exe });
        setWorking(null);
        if (r.status === "error") return notify(r.error, { type: "error" });
        notify(`${p.title} added to the streaming host`, { type: "success" });
        await StreamingStore.refresh();
    }

    async function dismiss(p: PendingExe) {
        await Apollo.dismissPending(p.game_key);
        await StreamingStore.refresh();
    }

    return (
        <Show when={StreamingStore.pending().length > 0}>
            <div class="flex flex-col gap-3 mb-6">
                <For each={StreamingStore.pending()}>
                    {(p) => (
                        <div class="rounded-xl border border-accent/40 bg-accent/5 p-4 flex flex-col gap-3">
                            <div class="flex items-start justify-between gap-3">
                                <p class="flex items-center gap-2 text-sm text-text">
                                    <Cast class="w-4 h-4 text-accent" />
                                    <span>
                                        Which file starts <strong>{p.title}</strong>? It will be added to your streaming host once you pick.
                                    </span>
                                </p>
                                <button class="text-muted hover:text-text" title="Not now" aria-label="Dismiss" onClick={() => dismiss(p)}>
                                    <X class="w-4 h-4" />
                                </button>
                            </div>
                            <div class="flex flex-wrap gap-2">
                                <For each={p.candidates}>
                                    {(exe) => (
                                        <button
                                            class="px-3 py-1.5 rounded-lg text-sm border border-secondary-20 hover:border-accent hover:text-accent transition-colors disabled:opacity-50"
                                            title={exe}
                                            disabled={working() === p.game_key}
                                            onClick={() => choose(p, exe)}
                                        >
                                            {fileName(exe)}
                                        </button>
                                    )}
                                </For>
                            </div>
                        </div>
                    )}
                </For>
            </div>
        </Show>
    );
}
