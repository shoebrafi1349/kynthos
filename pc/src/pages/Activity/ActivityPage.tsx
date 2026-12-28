import PageHead from "../../components/Kynthos/PageHead";
import { createMemo, createSignal, For, onCleanup, onMount, Show, type JSX } from "solid-js";
import { useNavigate } from "@solidjs/router";
import { listen, type UnlistenFn } from "@tauri-apps/api/event";
import {
  AlertTriangle,
  Gamepad2,
  Image as ImageIcon,
  MessageSquare,
  MonitorSmartphone,
  Play,
} from "lucide-solid";
import { useToast } from "solid-notifications";
import { activityFix, activityList } from "../../api/activity/api";
import type { ActivityEntry, ActivityKind } from "../../api/activity/types";
import { Seg } from "../../components/Kynthos/Parts";
import { formatActivityTime, formatActivityTooltip } from "../../helpers/liveActivityHelpers";
import { KynthosStore } from "../../stores/kynthos";
import { openGamePage } from "../Library-01/libraryView";
import "../../styles/activity.css";

type ActivityFilter = "all" | "stream" | "game" | "problem" | "message";

const ACTIVITY_LIMIT = 200;

function KindIcon(props: { kind: ActivityKind }): JSX.Element {
  return (
    <span class={`act-icon act-kind-${props.kind}`} aria-hidden="true">
      {props.kind === "stream" ? (
        <Play size={15} />
      ) : props.kind === "game" ? (
        <Gamepad2 size={15} />
      ) : props.kind === "problem" ? (
        <AlertTriangle size={15} />
      ) : props.kind === "message" ? (
        <MessageSquare size={15} />
      ) : props.kind === "art" ? (
        <ImageIcon size={15} />
      ) : (
        <MonitorSmartphone size={15} />
      )}
    </span>
  );
}

export default function ActivityPage(): JSX.Element {
  const navigate = useNavigate();
  const { notify } = useToast();

  const [entries, setEntries] = createSignal<ActivityEntry[]>([]);
  const [filter, setFilter] = createSignal<ActivityFilter>("all");
  const [loading, setLoading] = createSignal(true);
  const [error, setError] = createSignal<string | null>(null);
  const [fixingId, setFixingId] = createSignal<string | null>(null);

  async function refresh() {
    const res = await activityList(ACTIVITY_LIMIT);
    setLoading(false);
    if (res.status === "ok") {
      setEntries(res.data);
      setError(null);
    } else {
      setError(res.error.message);
    }
  }

  onMount(() => {
    void refresh();
    let unlisten: UnlistenFn | null = null;
    void listen("activity::changed", () => {
      void refresh();
    }).then((fn) => {
      unlisten = fn;
    });
    onCleanup(() => {
      unlisten?.();
    });
  });

  const libGameByKey = createMemo(() => new Map(KynthosStore.games().map((g) => [g.key, g])));

  const filteredEntries = createMemo(() => {
    const f = filter();
    if (f === "all") return entries();
    return entries().filter((e) => e.kind === f);
  });

  function coverFor(gameKey: string | null | undefined): string | null {
    if (!gameKey) return null;
    return (
      KynthosStore.artFor(gameKey, "portrait")() ||
      libGameByKey().get(gameKey)?.fallback ||
      null
    );
  }

  async function handleFix(entry: ActivityEntry) {
    if (fixingId()) return;
    setFixingId(entry.id);
    const res = await activityFix(entry.id);
    setFixingId(null);

    if (res.status !== "ok") {
      notify(res.error.message, { type: "error" });
      return;
    }

    const reply = res.data;
    if (reply.state === "done") {
      setEntries((prev) => prev.map((e) => (e.id === entry.id ? reply.entry : e)));
      notify(`${entry.title} fixed`, { type: "success" });
    } else if (reply.state === "waitingOnPc") {
      notify(reply.message || "Waiting on Windows permission prompt.", { type: "info" });
    } else {
      notify(reply.message || "Could not fix this item automatically.", { type: "error" });
    }
  }

  const now = () => new Date();

  return (
    <div class="d-body act-page">
      <PageHead title="Activity" sub="Streams, new games, messages, and setup checks on this PC" time="dusk">
        <Seg<ActivityFilter>
          value={filter()}
          onChange={setFilter}
          options={[
            { value: "all", label: "All" },
            { value: "stream", label: "Streams" },
            { value: "game", label: "Games" },
            { value: "problem", label: "Problems" },
            { value: "message", label: "Messages" },
          ]}
        />
      </PageHead>

      <Show when={error()}>
        {(msg) => <div class="d-banner">{msg()}</div>}
      </Show>

      <Show
        when={!loading() && filteredEntries().length > 0}
        fallback={
          <div class="d-card d-empty">
            <div>{loading() ? "Loading activity..." : "No activity yet"}</div>
          </div>
        }
      >
        <div class="act-list">
          <For each={filteredEntries()}>
            {(entry) => {
              const cover = () => coverFor(entry.game_key);
              const canOpen = () => !!entry.game_key && libGameByKey().has(entry.game_key);
              return (
                <div class="act-row">
                  <KindIcon kind={entry.kind} />
                  <div class="act-main">
                    <div class="act-title">{entry.title}</div>
                    <Show when={entry.detail}>
                      <div class="act-detail">{entry.detail}</div>
                    </Show>
                  </div>
                  <div class="act-right">
                    <Show when={cover()}>
                      {(src) => (
                        <Show
                          when={canOpen()}
                          fallback={<img class="act-thumb" src={src()} alt="" />}
                        >
                          <button
                            type="button"
                            class="act-thumb-btn"
                            title="Open game"
                            onClick={() => openGamePage(navigate, entry.game_key!)}
                          >
                            <img class="act-thumb" src={src()} alt="" />
                          </button>
                        </Show>
                      )}
                    </Show>

                    <Show when={entry.kind === "problem" && entry.fix_id}>
                      <Show
                        when={!entry.fixed}
                        fallback={<span class="d-chip ok">Fixed</span>}
                      >
                        <button
                          type="button"
                          class="d-btn sm primary"
                          disabled={fixingId() === entry.id}
                          onClick={() => void handleFix(entry)}
                        >
                          {fixingId() === entry.id ? "Fixing..." : "Fix"}
                        </button>
                      </Show>
                    </Show>

                    <span class="act-time" title={formatActivityTooltip(entry.at)}>
                      {formatActivityTime(entry.at, now())}
                    </span>
                  </div>
                </div>
              );
            }}
          </For>
        </div>
      </Show>
    </div>
  );
}
