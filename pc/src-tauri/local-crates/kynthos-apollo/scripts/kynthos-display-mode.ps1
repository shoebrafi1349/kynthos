param(
    [Parameter(Mandatory = $true)][ValidateSet("portrait", "landscape", "status", "set", "json")][string]$Mode,
    # "set": scale for every active display (0 = recommended, -1 = leave as is)...
    [int]$Scale = -1,
    # ...and the taskbar: "visible", "autohide" or "" to leave it.
    [string]$Taskbar = "",
    [int]$PortraitScale = 175,
    # 0 = whatever Windows recommends for each display.
    [int]$LandscapeScale = 0,
    # Apollo's default when no phone screen sets the size (e.g. its web UI);
    # only this resolution keeps its own scale.
    [int]$DefaultWidth = 1600,
    [int]$DefaultHeight = 900,
    [int]$DefaultScale = 100
)
# Written by Kynthos. Apollo runs it before and after a stream:
#   portrait  - Windows scaling to $PortraitScale on every active display, taskbar always shown;
#               only when a display is actually portrait-shaped (a phone stream), else as landscape
#   landscape - each display back to Windows' recommended scaling (a ${DefaultWidth}x${DefaultHeight}
#               display gets $DefaultScale), taskbar auto-hide as it was before
#   status    - print the current scaling and taskbar state, change nothing
#   json      - the same as JSON, for the phone's PC tab
#   set       - apply -Scale and/or -Taskbar now (the phone's PC tab)
$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$stateFile = Join-Path $here "taskbar-before-portrait.txt"
$logFile = Join-Path $here "kynthos-display-mode.log"
function Log($text) { "{0:yyyy-MM-dd HH:mm:ss} [{1}] {2}" -f (Get-Date), $Mode, $text | Add-Content -LiteralPath $logFile }

Add-Type @"
using System;
using System.Runtime.InteropServices;
public static class KynthosDisplay {
    [StructLayout(LayoutKind.Sequential)] public struct LUID { public uint Low; public int High; }
    [StructLayout(LayoutKind.Sequential)] public struct PathSource { public LUID adapter; public uint id; public uint modeIdx; public uint status; }
    [StructLayout(LayoutKind.Sequential)] public struct PathTarget { public LUID adapter; public uint id; public uint modeIdx; public uint tech; public uint rotation; public uint scaling; public uint refreshNum; public uint refreshDen; public uint scanline; public int available; public uint status; }
    [StructLayout(LayoutKind.Sequential)] public struct PathInfo { public PathSource source; public PathTarget target; public uint flags; }
    [StructLayout(LayoutKind.Sequential)] public struct Header { public int type; public uint size; public LUID adapter; public uint id; }
    [StructLayout(LayoutKind.Sequential)] public struct DpiGet { public Header header; public int minRel; public int curRel; public int maxRel; }
    [StructLayout(LayoutKind.Sequential)] public struct DpiSet { public Header header; public int rel; }
    [StructLayout(LayoutKind.Sequential)] public struct RECT { public int l, t, r, b; }
    [StructLayout(LayoutKind.Sequential)] public struct AppBarData { public uint cbSize; public IntPtr hWnd; public uint callback; public uint edge; public RECT rc; public IntPtr lParam; }

    [DllImport("user32.dll")] static extern int GetDisplayConfigBufferSizes(uint flags, out uint paths, out uint modes);
    [DllImport("user32.dll")] static extern int QueryDisplayConfig(uint flags, ref uint numPaths, [Out] PathInfo[] paths, ref uint numModes, IntPtr modes, IntPtr topology);
    [DllImport("user32.dll")] static extern int DisplayConfigGetDeviceInfo(ref DpiGet info);
    [DllImport("user32.dll")] static extern int DisplayConfigSetDeviceInfo(ref DpiSet info);
    [DllImport("shell32.dll")] static extern IntPtr SHAppBarMessage(uint msg, ref AppBarData data);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern IntPtr FindWindow(string cls, string title);

    // Windows' scaling steps; DisplayConfig addresses them relative to the display's recommended step.
    static readonly int[] Steps = { 100, 125, 150, 175, 200, 225, 250, 300, 350, 400, 450, 500 };
    const uint OnlyActivePaths = 2;

    /// An active display source and its size in real pixels.
    public struct Display { public PathSource source; public int width; public int height; }

    // DISPLAYCONFIG_MODE_INFO is 64 bytes; a source mode's width and height
    // follow the 16-byte header (type, id, adapter).
    const int ModeInfoSize = 64, ModeWidthOffset = 16, ModeHeightOffset = 20;

    static Display[] ActiveDisplays() {
        uint np, nm;
        if (GetDisplayConfigBufferSizes(OnlyActivePaths, out np, out nm) != 0) return new Display[0];
        PathInfo[] paths = new PathInfo[np];
        IntPtr modes = Marshal.AllocHGlobal((int)(nm * ModeInfoSize));
        try {
            if (QueryDisplayConfig(OnlyActivePaths, ref np, paths, ref nm, modes, IntPtr.Zero) != 0) return new Display[0];
            Display[] list = new Display[np];
            for (int i = 0; i < np; i++) {
                list[i].source = paths[i].source;
                uint idx = paths[i].source.modeIdx;
                if (idx < nm) {
                    list[i].width = Marshal.ReadInt32(modes, (int)idx * ModeInfoSize + ModeWidthOffset);
                    list[i].height = Marshal.ReadInt32(modes, (int)idx * ModeInfoSize + ModeHeightOffset);
                }
            }
            return list;
        } finally { Marshal.FreeHGlobal(modes); }
    }

    public static bool AnyPortrait() {
        foreach (Display d in ActiveDisplays()) if (d.height > d.width) return true;
        return false;
    }

    static DpiGet Query(PathSource s) {
        DpiGet g = new DpiGet();
        g.header.type = -3; g.header.size = (uint)Marshal.SizeOf(typeof(DpiGet));
        g.header.adapter = s.adapter; g.header.id = s.id;
        DisplayConfigGetDeviceInfo(ref g);
        return g;
    }

    static int Current(DpiGet g) {
        int cur = -g.minRel + g.curRel;
        return cur >= 0 && cur < Steps.Length ? Steps[cur] : -1;
    }

    /// The state as JSON: displays (size, current and recommended scale) and taskbar.
    public static string Json() {
        Display[] list = ActiveDisplays();
        var parts = new System.Collections.Generic.List<string>();
        foreach (Display d in list) {
            DpiGet g = Query(d.source);
            int rec = -g.minRel;
            parts.Add(string.Format("{{\"width\":{0},\"height\":{1},\"scale\":{2},\"recommended\":{3}}}",
                d.width, d.height, Current(g), rec < Steps.Length ? Steps[rec] : -1));
        }
        bool autoHide = (TaskbarState() & AutoHide) != 0;
        return "{\"displays\":[" + string.Join(",", parts) + "],\"taskbar_autohide\":" + (autoHide ? "true" : "false") + "}";
    }

    /// One line per display: "WxH scale N% (recommended M%)".
    public static string[] Describe() {
        Display[] list = ActiveDisplays();
        string[] lines = new string[list.Length];
        for (int i = 0; i < list.Length; i++) {
            DpiGet g = Query(list[i].source);
            int rec = -g.minRel;
            lines[i] = string.Format("{0}x{1} scale {2}% (recommended {3}%)", list[i].width, list[i].height,
                Current(g), rec < Steps.Length ? Steps[rec] : -1);
        }
        return lines;
    }

    public const int Recommended = 0;

    /// `percent` of 0 means the display's recommended step.
    static bool SetOne(Display d, int percent) {
        DpiGet g = Query(d.source);
        int rel = 0;
        if (percent != Recommended) {
            int target = Array.IndexOf(Steps, percent);
            if (target < 0) throw new ArgumentException("Unsupported scale " + percent);
            rel = Math.Max(g.minRel, Math.Min(g.maxRel, target - (-g.minRel)));
        }
        if (rel == g.curRel) return false;
        DpiSet s = new DpiSet();
        s.header.type = -4; s.header.size = (uint)Marshal.SizeOf(typeof(DpiSet));
        s.header.adapter = d.source.adapter; s.header.id = d.source.id; s.rel = rel;
        return DisplayConfigSetDeviceInfo(ref s) == 0;
    }

    /// Sets each active display to `percent`, except a `specialW`x`specialH`
    /// display, which gets `specialPercent`. Returns a summary per display.
    public static string Apply(int percent, int specialW, int specialH, int specialPercent) {
        string summary = "";
        foreach (Display d in ActiveDisplays()) {
            int want = d.width == specialW && d.height == specialH ? specialPercent : percent;
            bool changed = SetOne(d, want);
            summary += string.Format("{0}{1}x{2} {3}{4}", summary.Length > 0 ? ", " : "", d.width, d.height,
                want == Recommended ? "recommended" : want + "%", changed ? "" : " (already)");
        }
        return summary;
    }

    const uint GetState = 4, SetState = 10;
    public const int AutoHide = 1, AlwaysOnTop = 2;

    public static int TaskbarState() {
        AppBarData d = new AppBarData(); d.cbSize = (uint)Marshal.SizeOf(typeof(AppBarData));
        d.hWnd = FindWindow("Shell_TrayWnd", null);
        return (int)SHAppBarMessage(GetState, ref d);
    }

    public static void SetTaskbarState(int state) {
        AppBarData d = new AppBarData(); d.cbSize = (uint)Marshal.SizeOf(typeof(AppBarData));
        d.hWnd = FindWindow("Shell_TrayWnd", null); d.lParam = (IntPtr)state;
        SHAppBarMessage(SetState, ref d);
    }
}
"@

try {
    if ($Mode -eq "portrait" -and -not [KynthosDisplay]::AnyPortrait()) {
        Log "no portrait-shaped display; applying landscape settings instead"
        $Mode = "landscape"
    }
    switch ($Mode) {
        "json" {
            [KynthosDisplay]::Json()
        }
        "set" {
            if ($Scale -ge 0) {
                $done = [KynthosDisplay]::Apply($Scale, 0, 0, $Scale)
                Log "phone set scale: $done"
            }
            if ($Taskbar -eq "visible") {
                [KynthosDisplay]::SetTaskbarState([KynthosDisplay]::AlwaysOnTop)
                Log "phone set taskbar always shown"
            } elseif ($Taskbar -eq "autohide") {
                [KynthosDisplay]::SetTaskbarState([KynthosDisplay]::AutoHide)
                Log "phone set taskbar auto-hide"
            }
            [KynthosDisplay]::Json()
        }
        "status" {
            [KynthosDisplay]::Describe()
            $s = [KynthosDisplay]::TaskbarState()
            "taskbar auto-hide: {0}" -f [bool]($s -band [KynthosDisplay]::AutoHide)
        }
        "portrait" {
            if (-not (Test-Path -LiteralPath $stateFile)) {
                [KynthosDisplay]::TaskbarState() | Set-Content -LiteralPath $stateFile
            }
            [KynthosDisplay]::SetTaskbarState([KynthosDisplay]::AlwaysOnTop)
            $done = [KynthosDisplay]::Apply($PortraitScale, 0, 0, $PortraitScale)
            Log "scale: $done; taskbar always shown"
        }
        "landscape" {
            $done = [KynthosDisplay]::Apply($LandscapeScale, $DefaultWidth, $DefaultHeight, $DefaultScale)
            if (Test-Path -LiteralPath $stateFile) {
                [KynthosDisplay]::SetTaskbarState([int](Get-Content -LiteralPath $stateFile -Raw))
                Remove-Item -LiteralPath $stateFile -Force
                Log "scale: $done; taskbar restored"
            } else {
                Log "scale: $done"
            }
        }
    }
} catch {
    Log "failed: $($_.Exception.Message)"
    throw
}
