import { createSignal, For, onCleanup, onMount, Show, type JSX } from "solid-js";
import { useLocation, useNavigate } from "@solidjs/router";
import { Play, MonitorSmartphone, Laptop, Activity, Lightbulb, ShieldCheck, Settings } from "lucide-solid";
import { KynthosStore } from "../../stores/kynthos";
import { StreamingStore } from "../../stores/streaming";
import { Remote } from "../../api/remote/api";
import { About, recentDevices, type AboutInfo } from "../../api/about/api";
import { open as openUrl } from "@tauri-apps/plugin-shell";
import { HealthStore } from "../../stores/health";
import { SetupStore } from "../../stores/setup";
import { PlainWords } from "../../helpers/plainWords";
import { SetupHealth } from "../../api/setupHealth/api";
import type { Report } from "../../api/setupHealth/types";
import "../../styles/shell-search.css";

const DEVICES_POLL_MS = 60_000;
const RETRY_MS = 10_000;
const CONNECTING_GRACE_MS = 8_000;
const HOST_PAGE_FALLBACK = "https://localhost:47990";

type Item = {
  path: string;
  label: string;
  icon: JSX.Element;
  count?: () => number | undefined;
  hot?: boolean;
  warn?: boolean;
  match?: string[];
};

/** The left sidebar: navigation items, now-running game, and device status. */
export default function Sidebar() {
  const navigate = useNavigate();
  const location = useLocation();
  const [names, setNames] = createSignal<string[] | null>(null);
  const [info, setInfo] = createSignal<AboutInfo | null>(null);
  const [grace, setGrace] = createSignal(true);
  const [setupReport, setSetupReport] = createSignal<Report | null>(null);

  onMount(() => {
    const load = async () => {
      const about = await About.info();
      if (about.status === "ok") setInfo(about.data);
      const aboutNames = recentDevices(about.status === "ok" ? (about.data.devices ?? []) : []).map((d) => d.name);
      if (aboutNames.length > 0 || (about.status === "ok" && about.data.devices)) return setNames(aboutNames);
      const r = await Remote.devices();
      if (r.status !== "ok") return;
      const seen = recentDevices(r.data.map((d) => ({ lastSeen: d.last_seen, name: d.name })));
      setNames(seen.map((d) => d.name));
    };
    const loadSetup = async () => {
      const res = await SetupHealth.list();
      if (res.status === "ok") setSetupReport(res.data);
    };
    void load();
    void loadSetup();
    const poll = setInterval(() => {
      void load();
      void loadSetup();
    }, DEVICES_POLL_MS);
    const retry = setInterval(() => {
      if (!StreamingStore.configured() && StreamingStore.checked()) void StreamingStore.refresh();
    }, RETRY_MS);
    const settle = setTimeout(() => setGrace(false), CONNECTING_GRACE_MS);
    onCleanup(() => {
      clearInterval(poll);
      clearInterval(retry);
      clearTimeout(settle);
    });
  });

  const devicesCount = () => names()?.length || undefined;
  /** Required checks that need the user; optional extras never count. */
  const setupNeeds = () =>
    setupReport()?.items.filter((i) => !i.optional && (i.status === "needs" || i.status === "problem")).length ||
    undefined;

  const mainItems: Item[] = [
    {
      count: () => KynthosStore.games().length || undefined,
      icon: <Play size={16} />,
      label: "Play",
      match: ["/library/"],
      path: "/",
    },
    {
      count: devicesCount,
      icon: <MonitorSmartphone size={16} />,
      label: "Devices",
      path: "/devices",
    },
    {
      icon: <Laptop size={16} />,
      label: "This PC",
      path: "/this-pc",
    },
    {
      icon: (
        <svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
          <circle cx="12" cy="12" r="9" />
          <path d="M12 7v5l3 2" />
        </svg>
      ),
      label: "Playtime",
      path: "/playtime",
    },
    {
      icon: <Activity size={16} />,
      label: "Activity",
      path: "/activity",
    },
    {
      icon: <Lightbulb size={16} />,
      label: "Lights",
      path: "/lights",
    },
    {
      icon: <ShieldCheck size={16} />,
      count: setupNeeds,
      label: "Setup and health",
      path: "/setup-health",
      warn: true,
    },
  ];

  const settingsItem: Item = {
    icon: <Settings size={16} />,
    label: "Settings",
    path: "/settings",
  };

  const isOn = (it: Item) => {
    const p = location.pathname;
    if (it.path === "/") return p === "/" || p === "" || p.startsWith("/library");
    return p.startsWith(it.path) || (it.match ?? []).some((m) => p.startsWith(m));
  };

  const session = () => KynthosStore.session();
  const sessionKey = () => session()?.game_key ?? "";
  const sessionHero = () => (sessionKey() ? KynthosStore.artFor(sessionKey(), "hero")() : null);
  const sessionName = () => session()?.session.app_name ?? "";
  const sessionStatus = () => {
    const s = session()?.session;
    if (!s) return "";
    return s.connected ? `streaming to ${s.device}` : "running on this PC";
  };

  const streaming = () => {
    const s = KynthosStore.session()?.session;
    if (!s) return null;
    return s.connected ? `Streaming · ${s.app_name} on ${s.device}` : `${s.app_name} running on the PC`;
  };

  const state = (): "ok" | "connecting" | "off" => {
    if (StreamingStore.configured()) return "ok";
    return grace() || !StreamingStore.checked() ? "connecting" : "off";
  };

  const pairedLine = () => {
    const list = names();
    if (list === null) return "Checking your devices";
    if (list.length === 0) return "No phone or TV paired";
    return `${list.slice(0, 2).join(" · ")}${list.length > 2 ? ` +${list.length - 2}` : ""} paired`;
  };

  const tone = () => HealthStore.tone();
  const healthLine = () =>
    tone() === "bad" ? PlainWords.footer.broken : tone() === "warn" ? PlainWords.footer.attention : PlainWords.footer.allGood;
  const fixIt = () => {
    navigate("/");
    void HealthStore.startFix();
  };

  const hostPage = () => info()?.host?.webUrl || HOST_PAGE_FALLBACK;
  const openHostPage = () => void openUrl(hostPage()).catch((e) => console.warn("Host page:", e));

  return (
    <nav class="d-side" aria-label="Kynthos">
      <For each={mainItems}>
        {(it) => (
          <button class={`d-nav ${isOn(it) ? "on" : ""}`} onClick={() => navigate(it.path)} aria-current={isOn(it) ? "page" : undefined}>
            <span class="d-ic">{it.icon}</span>
            {it.label}
            <Show when={it.count?.()}>
              {(n) => <span class={`d-n ${it.hot ? "hot" : ""} ${it.warn ? "warn" : ""}`}>{n()}</span>}
            </Show>
          </button>
        )}
      </For>

      <div class="d-nav-gap" />

      <button
        class={`d-nav ${isOn(settingsItem) ? "on" : ""}`}
        onClick={() => navigate(settingsItem.path)}
        aria-current={isOn(settingsItem) ? "page" : undefined}
      >
        <span class="d-ic">{settingsItem.icon}</span>
        {settingsItem.label}
      </button>

      <Show when={session()}>
        <div
          class="sh-nowcard"
          onClick={() => navigate("/")}
          onKeyDown={(e) => {
            if (e.key === "Enter" || e.key === " ") navigate("/");
          }}
          role="button"
          tabindex={0}
          aria-label={`Now running: ${sessionName()}`}
        >
          <Show when={sessionHero()}>
            {(src) => <img src={src()} class="sh-nowcard-img" alt="" />}
          </Show>
          <div class="sh-nowcard-grad" />
          <span class="sh-nowcard-dot" />
          <div class="sh-nowcard-info">
            <b>{sessionName()}</b>
            <small>{sessionStatus()}</small>
          </div>
        </div>
      </Show>

      <div
        class="d-foot"
        onClick={() => navigate("/devices")}
        onKeyDown={(e) => {
          if (e.key === "Enter" || e.key === " ") navigate("/devices");
        }}
        role="button"
        tabindex={0}
        style={{ cursor: "pointer" }}
        aria-label="Device and host status"
      >
        <Show when={HealthStore.report()}>
          <div class="d-row" style={{ gap: "0" }}>
            <span class={`d-dot ${tone() === "bad" ? "bad" : tone() === "warn" ? "warn" : ""}`} />
            {healthLine()}
          </div>
          <Show when={tone() !== "ok" && HealthStore.canFix()}>
            <button
              class="d-link"
              onClick={(e) => {
                e.stopPropagation();
                fixIt();
              }}
            >
              {PlainWords.footer.fix}
            </button>
          </Show>
        </Show>
        <Show when={state() === "ok"}>
          <Show when={streaming()}>
            {(line) => (
              <div class="d-row" style={{ gap: "0" }}>
                <span class={`d-dot ${KynthosStore.session()?.session.connected ? "live" : ""}`} />
                <span class="d-grow" style={{ "white-space": "nowrap", overflow: "hidden", "text-overflow": "ellipsis" }}>
                  {line()}
                </span>
              </div>
            )}
          </Show>
          <div class="d-row" style={{ gap: "0" }}>
            <span class="d-dot" />
            Streaming host online
          </div>
          <Show when={!streaming()}>
            <div>{pairedLine()}</div>
          </Show>
          <Show when={info()?.tailscaleIp}>
            {(ip) => <div>{SetupStore.isFamily() ? PlainWords.footer.away : `Away ${ip()}`}</div>}
          </Show>
        </Show>
        <Show when={state() === "connecting"}>
          <div class="d-row" style={{ gap: "0" }}>
            <span class="d-dot off" />
            Connecting to the streaming host...
          </div>
          <div>Checking your devices</div>
        </Show>
        <Show when={state() === "off"}>
          <div class="d-row" style={{ gap: "0" }}>
            <span class="d-dot off" />
            Streaming host not reachable
          </div>
          <div>Trying again every 10 s</div>
          <button
            class="d-link"
            onClick={(e) => {
              e.stopPropagation();
              if (SetupStore.isFamily()) fixIt();
              else openHostPage();
            }}
          >
            {SetupStore.isFamily() ? PlainWords.footer.fix : "Show details"}
          </button>
        </Show>
      </div>
    </nav>
  );
}
