import { getTauriVersion, getVersion } from "@tauri-apps/api/app";
import { invoke } from "@tauri-apps/api/core";
import { open } from "@tauri-apps/plugin-shell";
import { Code2 } from "lucide-solid";
import { createMemo, createSignal, JSX, onMount, Show } from "solid-js";
import { useToast } from "solid-notifications";
import { About, ago, formatSize, recentDevices, type AboutInfo } from "../../../../../api/about/api";
import { Connect } from "../../../../../api/setup/api";
import { commands } from "../../../../../bindings";
import { homeNetworkLine, remoteApiReach } from "../../../../../stores/setupLogic";
import { Licences } from "./Licences";
import { AboutCard, DeviceList, Fact, HeroCard } from "./AboutParts";

/** Where the developer's own tracker lives; unset on a family install, so the link is hidden. */
const DASHBOARD_SETTING = "kynthos.dashboardUrl";
const NOT_SHOWN = "unknown";

function dashboardUrl(): string | null {
  try {
    const url = localStorage.getItem(DASHBOARD_SETTING)?.trim() ?? "";
    return /^https?:\/\//.test(url) ? url : null;
  } catch {
    return null;
  }
}

/** Settings > About: Kynthos itself, the streaming host, this PC, the phone and TV apps, installs. */
export default function AppInfoSettings(): JSX.Element {
  const { notify } = useToast();
  const [info, setInfo] = createSignal<AboutInfo | null>(null);
  const [version, setVersion] = createSignal("");
  const [tauri, setTauri] = createSignal("");
  const [lanOn, setLanOn] = createSignal<boolean | null>(null);

  onMount(async () => {
    // The home Wi-Fi status loads on its own so a slow call never delays the rest.
    void (async () => {
      const lan = await Connect.lanStatus();
      if (lan.status === "ok") setLanOn(lan.data.enabled);
    })();
    const r = await About.info();
    if (r.status === "ok") setInfo(r.data);
    try {
      setVersion(await getVersion());
      setTauri(await getTauriVersion());
    } catch (e) {
      console.warn("App version:", e);
    }
  });

  async function openTarget(target: string | null | undefined) {
    if (!target) return;
    try {
      await open(target);
    } catch (e) {
      notify(`Could not open ${target}: ${String(e)}`, { type: "error" });
    }
  }

  async function openFolder(kind: "data" | "logs" | "cache" | "backups") {
    try {
      await invoke("open_folder", { kind });
    } catch (e) {
      notify(String(e), { type: "error" });
    }
  }

  const host = () => info()?.host;
  const hostName = () => host()?.label || "Streaming host";
  const devices = createMemo(() => recentDevices(info()?.devices ?? []));
  const published = () => info()?.publishedBuild;
  const allCurrent = () => devices().length > 0 && !!published() && devices().every((d) => d.appVersion === published());

  return (
    <div style={{ display: "flex", "flex-direction": "column", gap: "12px" }}>
      <div class="d-h">About Kynthos</div>
      <HeroCard info={info()} tauriFallback={tauri()} versionFallback={version()} />

      <AboutCard
        title={`${hostName()} (streaming host)`}
        aside={
          <span class={`d-chip ${host()?.online ? "ok" : "warn"}`}>
            {host()?.online ? "online" : info() ? "not reachable" : "checking"}
          </span>
        }
      >
        <div class="d-kv">
          <Fact label="Host" value={`${hostName()} ${host()?.version ?? ""}`.trim()} />
          <Fact
            label="Service"
            value={host()?.serviceRunning === undefined ? NOT_SHOWN : host()!.serviceRunning ? "running" : "not running"}
          />
          <Fact
            label="Web page"
            mono
            value={host()?.webUrl ?? NOT_SHOWN}
            action={
              <Show when={host()?.webUrl}>
                <button class="d-btn sm ghost" onClick={() => void openTarget(host()!.webUrl)}>
                  Open
                </button>
              </Show>
            }
          />
          <Fact
            label="Paired devices"
            value={
              devices().length
                ? `${devices().length} (${devices().map((d) => d.name).join(", ")})`
                : String(host()?.pairedDevices ?? 0)
            }
          />
        </div>
      </AboutCard>

      <AboutCard title="This PC on your network">
        <div class="d-kv">
          <Fact label="Away connection" mono value={info()?.tailscaleIp ?? "not connected"} />
          <Fact
            label="Remote API"
            value={info()?.remoteApiPort ? `:${info()!.remoteApiPort}, ${remoteApiReach(lanOn())}` : NOT_SHOWN}
          />
          <Fact label="Home network" mono value={homeNetworkLine(info()?.lanIp, lanOn())} />
        </div>
      </AboutCard>

      <AboutCard
        title="Phone and TV apps"
        aside={
          <Show when={published()}>
            <span class={`d-chip ${allCurrent() ? "ok" : "warn"}`}>{allCurrent() ? "all current" : "update published"}</span>
          </Show>
        }
      >
        <DeviceList
          rows={devices().map((d) => ({ name: d.name, seen: ago(d.lastSeen), version: d.appVersion || "version unknown" }))}
        />
        <Show when={published()}>
          <div class="d-tiny" style={{ "margin-top": "8px" }}>
            Published build {published()}
          </div>
        </Show>
      </AboutCard>

      <AboutCard title="Installs and backups">
        <div class="d-kv">
          <Fact
            label="Install approval"
            value={
              info()?.installApproval?.enabled
                ? info()!.installApproval!.stale
                  ? "On, needs refreshing after the update"
                  : "On: installs start without a prompt"
                : "Off: Windows asks each time"
            }
          />
          <Fact label="Last backup" value={info()?.lastBackup ?? "none yet"} />
          <Fact
            label="Free for games"
            value={info()?.freeBytesGames == null ? NOT_SHOWN : formatSize(info()!.freeBytesGames)}
          />
        </div>
      </AboutCard>

      <AboutCard title="Helpful places">
        <div class="d-row" style={{ gap: "8px", "flex-wrap": "wrap" }}>
          <PlaceButton label="Open data folder" show={!!info()?.dataDir} onClick={() => void openFolder("data")} />
          <PlaceButton label="Open logs" show onClick={() => void openFolder("logs")} />
          <PlaceButton
            label={`Open art cache${info()?.cacheBytes != null ? ` · ${formatSize(info()!.cacheBytes)}` : ""}`}
            show={!!info()?.cacheDir}
            onClick={() => void openFolder("cache")}
          />
          <PlaceButton label="Open backups folder" show={!!info()?.backupsDir} onClick={() => void openFolder("backups")} />
          <PlaceButton label="Open the Kynthos dashboard" show={!!dashboardUrl()} onClick={() => void openTarget(dashboardUrl())} />
          <button class="d-btn sm ghost" onClick={() => void commands.openDevtools()}>
            <Code2 size={13} /> Developer tools
          </button>
        </div>
      </AboutCard>

      <Licences />
    </div>
  );
}

function PlaceButton(props: { label: string; show: boolean; onClick: () => void }) {
  return (
    <Show when={props.show}>
      <button class="d-btn sm ghost" onClick={props.onClick}>
        {props.label}
      </button>
    </Show>
  );
}
