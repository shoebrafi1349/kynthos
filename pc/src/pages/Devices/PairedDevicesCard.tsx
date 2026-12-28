import { createEffect, createSignal, For, on, onCleanup, onMount, Show, type JSX } from "solid-js";
import { Check, Plus, Smartphone, Trash2, Tv } from "lucide-solid";
import { listen, type UnlistenFn } from "@tauri-apps/api/event";
import { useToast } from "solid-notifications";
import { Remote, type DeviceAccess, type PairedDevice } from "../../api/remote/api";
import { Connect } from "../../api/setup/api";
import type { DeviceConnectedEvent, GuestEndedEvent, PairRequestEvent } from "../../api/setup/types";
import { SetupStore } from "../../stores/setup";
import { PlainWords } from "../../helpers/plainWords";
import {
  clock24,
  formatMatchNumber,
  friendlyDeviceName,
  guestLeftMs,
  guestLeftWords,
  isAwayAddress,
  isDeviceExpired,
  isDeviceOnline,
  isGuest,
  readMatchNumber,
  seenWhen,
  validDeviceName,
} from "../../stores/setupLogic";

const w = PlainWords.devices;
const TICK_MS = 30_000;
/** From here on a guest's tag turns amber, so there is time to add an hour. */
const GUEST_WARN_MS = 10 * 60_000;

export function permissionWord(d: PairedDevice): string {
  if (d.role === "tv") return "TV";
  return d.access === "full" ? w.fullControl : w.playOnly;
}

function deviceLine(d: PairedDevice, now: number): string {
  if (isGuest(d)) {
    const left = guestLeftMs(d.expires_at, now);
    return left > 0 ? w.guestEnds(clock24(d.expires_at), guestLeftWords(left)) : w.guestOver;
  }
  if (isDeviceExpired(d, now)) return w.expired;
  if (isDeviceOnline(d, now)) return isAwayAddress(d.last_ip) ? w.onAway : w.onHome;
  const line = d.last_seen ? w.lastSeen(seenWhen(d.last_seen, new Date(now))) : w.neverSeen;
  return line.charAt(0).toUpperCase() + line.slice(1);
}

export default function PairedDevicesCard(props: { onAddDevice: () => void; onLook: (requestId: string) => void }): JSX.Element {
  const { notify } = useToast();
  const [devices, setDevices] = createSignal<PairedDevice[]>([]);
  const [requests, setRequests] = createSignal<PairRequestEvent[]>([]);
  const [editingId, setEditingId] = createSignal<string | null>(null);
  const [renameText, setRenameText] = createSignal("");
  const [renameBusy, setRenameBusy] = createSignal(false);
  const [activeMenuId, setActiveMenuId] = createSignal<string | null>(null);
  const [unpairId, setUnpairId] = createSignal<string | null>(null);
  const [removingAll, setRemovingAll] = createSignal(false);
  const [busy, setBusy] = createSignal(false);
  const [now, setNow] = createSignal(Date.now());

  let unlisteners: UnlistenFn[] = [];

  async function loadDevices() {
    const r = await Remote.devices();
    if (r.status === "ok") {
      setDevices(r.data);
    }
  }

  async function loadRequests() {
    const r = await Connect.pairRequests();
    if (r.status === "ok") {
      setRequests(r.data);
    }
  }

  onMount(() => {
    void loadDevices();
    void loadRequests();

    const onDocClick = (e: MouseEvent) => {
      const target = e.target as HTMLElement | null;
      if (!target?.closest(".dev-menu-wrap")) {
        setActiveMenuId(null);
      }
    };

    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        setActiveMenuId(null);
        setEditingId(null);
        setUnpairId(null);
        setRemovingAll(false);
      }
    };

    const tick = window.setInterval(() => setNow(Date.now()), TICK_MS);

    document.addEventListener("click", onDocClick);
    document.addEventListener("keydown", onKey);

    void Promise.all([
      listen<PairRequestEvent>("remote::pairRequest", (e) => {
        setRequests((list) => [...list.filter((q) => q.requestId !== e.payload.requestId), e.payload]);
      }),
      listen<DeviceConnectedEvent>("remote::deviceConnected", () => {
        void loadDevices();
        void loadRequests();
      }),
      listen<GuestEndedEvent>("remote::guestEnded", (e) => {
        notify(w.guestEnded(e.payload.name, clock24(e.payload.endedAt)), { type: "info" });
        void loadDevices();
        void loadRequests();
      }),
      listen<string>("remote::paired", () => {
        void loadDevices();
        void loadRequests();
      }),
    ]).then((fns) => {
      unlisteners = fns;
    });

    onCleanup(() => {
      window.clearInterval(tick);
      document.removeEventListener("click", onDocClick);
      document.removeEventListener("keydown", onKey);
      unlisteners.forEach((u) => u());
    });
  });

  createEffect(on(() => SetupStore.peers(), () => void loadDevices(), { defer: true }));
  createEffect(
    on(
      () => SetupStore.pendingRequests(),
      (reqs) => {
        if (reqs) setRequests(reqs);
      },
      { defer: true },
    ),
  );

  function toggleMenu(id: string) {
    setActiveMenuId((curr) => (curr === id ? null : id));
  }

  function startRename(device: PairedDevice) {
    setRenameText(device.name);
    setEditingId(device.id);
  }

  async function handleRenameSave(device: PairedDevice) {
    const target = validDeviceName(renameText());
    if (!target) {
      notify(PlainWords.connect.nameInvalid, { type: "error" });
      return;
    }
    if (target === device.name) {
      setEditingId(null);
      return;
    }
    setRenameBusy(true);
    const r = await Connect.renameDevice(device.id, target);
    setRenameBusy(false);
    if (r.status === "error") {
      notify(r.error.message || "Failed to rename device", { type: "error" });
      return;
    }
    notify(`Renamed to ${target}`, { type: "success" });
    setEditingId(null);
    await loadDevices();
  }

  async function handleChangeAccess(device: PairedDevice, access: DeviceAccess) {
    setActiveMenuId(null);
    if (device.access === access) return;
    const r = await Remote.setAccess(device.id, access);
    if (r.status === "error" || !r.data) {
      notify(w.changeFailed, { type: "error" });
    } else {
      notify(w.accessChanged(device.name, access === "full"), { type: "success" });
    }
    await loadDevices();
  }

  async function handleMoreHour(device: PairedDevice) {
    setBusy(true);
    const r = await Remote.extendGuest(device.id);
    setBusy(false);
    if (r.status === "error") notify(r.error || w.changeFailed, { type: "error" });
    else notify(w.guestExtended(device.name, clock24(r.data)), { type: "success" });
    setNow(Date.now());
    await loadDevices();
  }

  async function handleUnpair(device: PairedDevice) {
    setBusy(true);
    const r = await Remote.revoke(device.id);
    setBusy(false);
    setUnpairId(null);
    if (r.status === "error") notify(w.changeFailed, { type: "error" });
    else notify(w.removed(device.name), { type: "success" });
    await loadDevices();
  }

  async function handleRemoveAll() {
    setBusy(true);
    const r = await Remote.revokeAll();
    await loadDevices();
    setBusy(false);
    setRemovingAll(false);
    const left = devices().length;
    if (r.status === "error") notify(w.changeFailed, { type: "error" });
    else if (left > 0) notify(w.removeAllSome(left), { type: "error" });
    else notify(w.removeAllDone, { type: "success" });
  }

  return (
    <div class="d-card dev-card">
      <div class="dev-card-h">
        <h3>Paired</h3>
      </div>

      <Show
        when={devices().length > 0 || requests().length > 0}
        fallback={
          <div class="dev-empty">
            <p class="d-tiny">{w.empty}</p>
            <button class="d-btn primary sm" onClick={props.onAddDevice}>
              <Plus size={14} /> {w.add}
            </button>
          </div>
        }
      >
        <Show when={requests().length > 0}>
          <For each={requests()}>
            {(req) => (
              <div class="dev-item dev-asking">
                <div class="dev-ico">
                  {req.deviceKind === "tv" ? <Tv size={20} /> : <Smartphone size={20} />}
                </div>
                <div class="dev-meta">
                  <b class="dev-name">
                    {(req.guestUntil ? w.guestAskingTitle : w.askingTitle)(friendlyDeviceName(req.deviceName, req.deviceKind))}
                  </b>
                  <div class="d-tiny dev-sub">
                    {req.fromIp ? w.askingFrom(req.fromIp) : PlainWords.connect.allowBody}
                    <Show when={readMatchNumber(req)}>
                      {(n) => (
                        <>
                          {" · "}
                          {w.askingNumber} <b>{formatMatchNumber(n())}</b>
                        </>
                      )}
                    </Show>
                  </div>
                </div>
                <button class="d-btn sm primary" onClick={() => props.onLook(req.requestId)}>
                  {w.look}
                </button>
              </div>
            )}
          </For>
        </Show>

        <For each={devices()}>
          {(d) => (
            <Show
              when={unpairId() !== d.id}
              fallback={
                <div class="dev-item">
                  <div class="dev-meta">
                    <b class="dev-name">{w.unpairTitle(d.name)}</b>
                    <div class="d-tiny dev-sub">{w.unpairBody}</div>
                  </div>
                  <div class="d-row" style={{ flex: "none", gap: "6px" }}>
                    <button class="d-btn sm danger" disabled={busy()} onClick={() => void handleUnpair(d)}>
                      Unpair
                    </button>
                    <button class="d-btn sm ghost" disabled={busy()} onClick={() => setUnpairId(null)}>
                      {w.cancel}
                    </button>
                  </div>
                </div>
              }
            >
            <div class="dev-item" classList={{ "dev-guest": isGuest(d) }}>
              <div class="dev-ico">
                {d.role === "tv" ? <Tv size={20} /> : <Smartphone size={20} />}
              </div>
              <div class="dev-meta">
                <Show
                  when={editingId() === d.id}
                  fallback={
                    <>
                      <b class="dev-name">{d.name}</b>
                      <div class="d-tiny dev-sub" classList={{ stale: isGuest(d) ? guestLeftMs(d.expires_at, now()) <= GUEST_WARN_MS : isDeviceExpired(d, now()) }}>
                        {deviceLine(d, now())}
                      </div>
                    </>
                  }
                >
                  <div class="dev-rename-form">
                    <input
                      type="text"
                      class="d-input dev-rename-input"
                      maxLength={40}
                      value={renameText()}
                      onInput={(e) => setRenameText(e.currentTarget.value)}
                      onKeyDown={(e) => {
                        if (e.key === "Enter") void handleRenameSave(d);
                        if (e.key === "Escape") setEditingId(null);
                      }}
                      autofocus
                    />
                    <div class="d-row" style={{ gap: "6px" }}>
                      <button
                        class="d-btn sm primary"
                        disabled={renameBusy()}
                        onClick={() => void handleRenameSave(d)}
                      >
                        Save
                      </button>
                      <button
                        class="d-btn sm ghost"
                        disabled={renameBusy()}
                        onClick={() => setEditingId(null)}
                      >
                        Cancel
                      </button>
                    </div>
                  </div>
                </Show>
              </div>

              <Show when={isGuest(d)}>
                <span class="dev-perm" classList={{ warn: guestLeftMs(d.expires_at, now()) <= GUEST_WARN_MS }}>
                  {w.guestTag}
                </span>
                <div class="dev-guest-acts">
                  <button
                    class="d-btn sm"
                    disabled={busy() || guestLeftMs(d.expires_at, now()) === 0}
                    onClick={() => void handleMoreHour(d)}
                  >
                    {w.guestMoreHour}
                  </button>
                  <button class="d-btn sm danger" disabled={busy()} onClick={() => void handleUnpair(d)}>
                    {w.guestEndNow}
                  </button>
                </div>
              </Show>
              <Show when={!isGuest(d) && editingId() !== d.id}>
                <span
                  class="dev-perm"
                  classList={{ full: d.role === "phone" && d.access === "full", ok: isDeviceOnline(d, now()) }}
                >
                  {permissionWord(d)}
                </span>
                <div class="dev-menu-wrap">
                  <button
                    class="d-btn sm ghost dev-menu-btn"
                    onClick={(e) => {
                      e.stopPropagation();
                      toggleMenu(d.id);
                    }}
                    aria-label={`Options for ${d.name}`}
                  >
                    ...
                  </button>
                  <Show when={activeMenuId() === d.id}>
                    <div class="dev-menu" onClick={(e) => e.stopPropagation()}>
                      <button
                        class="dev-menu-item"
                        onClick={() => {
                          setActiveMenuId(null);
                          startRename(d);
                        }}
                      >
                        Rename
                      </button>
                      <div class="dev-menu-divider" />
                      <div class="dev-menu-section-label">Permissions</div>
                      <Show
                        when={d.role === "phone"}
                        fallback={
                          <button class="dev-menu-item active" disabled>
                            <span>{w.tvOnlyPlay}</span>
                            <Check size={14} />
                          </button>
                        }
                      >
                        <For each={["player", "full"] as DeviceAccess[]}>
                          {(access) => (
                            <button
                              class={`dev-menu-item ${d.access === access ? "active" : ""}`}
                              onClick={() => void handleChangeAccess(d, access)}
                            >
                              <span>{access === "full" ? w.fullControl : w.playOnly}</span>
                              <Show when={d.access === access}>
                                <Check size={14} />
                              </Show>
                            </button>
                          )}
                        </For>
                      </Show>
                      <div class="dev-menu-divider" />
                      <button
                        class="dev-menu-item dev-menu-danger"
                        onClick={() => {
                          setActiveMenuId(null);
                          setUnpairId(d.id);
                        }}
                      >
                        <span>Unpair</span>
                        <Trash2 size={13} />
                      </button>
                    </div>
                  </Show>
                </div>
              </Show>
            </div>
            </Show>
          )}
        </For>
      </Show>

      <Show when={devices().length > 0}>
        <div class="dev-foot">
          <Show
            when={removingAll()}
            fallback={
              <button class="dev-quiet" onClick={() => setRemovingAll(true)}>
                {w.removeAll}
              </button>
            }
          >
            <p>{w.removeAllBody(devices().length)}</p>
            <div class="d-row" style={{ gap: "8px" }}>
              <button class="d-btn sm danger" disabled={busy()} onClick={() => void handleRemoveAll()}>
                {w.removeAllYes}
              </button>
              <button class="d-btn sm ghost" disabled={busy()} onClick={() => setRemovingAll(false)}>
                {w.cancel}
              </button>
            </div>
          </Show>
        </div>
      </Show>
    </div>
  );
}
