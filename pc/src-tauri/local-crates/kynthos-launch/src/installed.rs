//! The apps offered for "Open an app" and "Close an app": everything with a shortcut in the Start menu or on the
//! desktop, plus whatever is open now. Shortcuts are read with Windows' own shortcut object and only ever used to
//! find the program they point to.

use crate::process::{running_programs, windows_of};
use crate::steps::{App, Protected, is_protected, protected_here};
use base64::Engine;
use serde::Serialize;
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, OnceLock, PoisonError};
use windows::Win32::Graphics::Gdi::{
    BI_RGB, BITMAP, BITMAPINFO, BITMAPINFOHEADER, DIB_RGB_COLORS, DeleteObject, GetDC, GetDIBits,
    GetObjectW, HBITMAP, HDC, ReleaseDC,
};
use windows::Win32::Storage::FileSystem::{FILE_FLAGS_AND_ATTRIBUTES, WIN32_FIND_DATAW};
use windows::Win32::System::Com::{
    CLSCTX_INPROC_SERVER, COINIT_APARTMENTTHREADED, CoCreateInstance, CoInitializeEx,
    CoUninitialize, IPersistFile, STGM_READ,
};
use windows::Win32::UI::Shell::{
    IShellLinkW, SHFILEINFOW, SHGFI_ICON, SHGFI_LARGEICON, SHGetFileInfoW, ShellLink,
};
use windows::Win32::UI::WindowsAndMessaging::{DestroyIcon, GetIconInfo, HICON, ICONINFO};
use windows::core::{Interface, PCWSTR};

/// Folders inside the Start menu are a few deep; anything deeper is not worth a look.
const MAX_DEPTH: usize = 4;
const ICON_THREADS: usize = 6;
/// Longest path or argument text read from a shortcut.
const TEXT_LEN: usize = 2048;

/// Apps known to stay near the clock when their window is closed.
const NEAR_CLOCK: &[&str] = &[
    "steam.exe",
    "epicgameslauncher.exe",
    "discord.exe",
    "qbittorrent.exe",
    "telegram.exe",
    "whatsapp.exe",
    "stremio.exe",
    "rainmeter.exe",
    "windhawk.exe",
    "rtss.exe",
    "msiafterburner.exe",
    "powertoys.exe",
    "teams.exe",
    "slack.exe",
    "obs64.exe",
];

/// One app in the picker.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, specta::Type)]
pub struct AppChoice {
    pub name: String,
    pub path: String,
    /// A PNG as a data address, when the program has a picture.
    pub icon: Option<String>,
    /// Has a window open now.
    pub open: bool,
    /// Keeps running near the clock after its window closes.
    pub near_clock: bool,
}

/// What a shortcut says.
#[derive(Debug, Clone, PartialEq, Eq)]
struct Link {
    name: String,
    target: PathBuf,
    args: String,
}

/// Every app to choose from: the open ones first, then A to Z.
pub fn apps_to_choose() -> Vec<AppChoice> {
    let _com = Com::start();
    let protected = protected_here();
    let links = start_folders()
        .iter()
        .flat_map(|f| shortcuts_in(f, 0))
        .filter_map(|p| read_link(&p))
        .collect();
    let running = running_programs();
    let pids: Vec<u32> = running.iter().map(|(pid, _)| *pid).collect();
    let windows = windows_of(&pids);
    let open: Vec<PathBuf> = running
        .iter()
        .filter(|(pid, _)| windows.iter().any(|(p, _)| p == pid))
        .map(|(_, path)| steam_itself(path, &running))
        .collect();
    let mut out = merge(from_links(links, &protected), &open, &protected);
    // Pictures are read from the disk, a few at a time.
    let share = out.len().div_ceil(ICON_THREADS).max(1);
    std::thread::scope(|s| {
        for part in out.chunks_mut(share) {
            s.spawn(|| {
                let _com = Com::start();
                for choice in part {
                    choice.icon = icon_of(Path::new(&choice.path));
                }
            });
        }
    });
    out
}

/// The program behind a file someone picked: the file itself, or what a shortcut points to.
pub fn picked(path: &Path) -> Result<AppChoice, String> {
    let _com = Com::start();
    let (name, program) = if is_link(path) {
        let link = read_link(path).ok_or("That shortcut could not be read. Choose the program.")?;
        let program = program_of(&link);
        (link.name, program)
    } else {
        (app_name(path), path.to_path_buf())
    };
    if !is_exe(&program) || !program.is_file() {
        return Err("That does not lead to a program (.exe). Choose another.".into());
    }
    Ok(AppChoice {
        icon: icon_of(&program),
        open: false,
        near_clock: stays_near_clock(&program),
        path: program.to_string_lossy().to_string(),
        name,
    })
}

/// Where a step's program is now. Follows a shortcut saved by an older version, and an app whose folder carries
/// its version (`app-1.2.3`) after an update.
pub(crate) fn current(path: &Path) -> PathBuf {
    if is_link(path) {
        let _com = Com::start();
        return read_link(path)
            .map(|l| program_of(&l))
            .unwrap_or_else(|| path.to_path_buf());
    }
    if path.is_file() {
        return path.to_path_buf();
    }
    let versioned = path.parent().filter(|dir| version_of(dir).is_some());
    versioned
        .and_then(|dir| newest_version(dir.parent()?, path.file_name()?.to_str()?))
        .unwrap_or_else(|| path.to_path_buf())
}

/// The picture for a saved step.
pub(crate) fn step_icon(path: &Path) -> Option<String> {
    let _com = Com::start();
    let program = current(path);
    program.is_file().then(|| icon_of(&program)).flatten()
}

/// A program's name for the list of apps: its file name, first letter capital.
pub(crate) fn app_name(path: &Path) -> String {
    let stem = path
        .file_stem()
        .map(|s| s.to_string_lossy().to_string())
        .unwrap_or_default();
    let mut c = stem.chars();
    c.next()
        .map(|f| f.to_uppercase().chain(c).collect())
        .unwrap_or(stem)
}

pub(crate) fn file_name(path: &Path) -> String {
    path.file_name()
        .map(|n| n.to_string_lossy().to_ascii_lowercase())
        .unwrap_or_default()
}

fn has_extension(path: &Path, ext: &str) -> bool {
    path.extension()
        .is_some_and(|e| e.eq_ignore_ascii_case(ext))
}

fn is_link(path: &Path) -> bool {
    has_extension(path, "lnk")
}

fn is_exe(path: &Path) -> bool {
    has_extension(path, "exe")
}

fn stays_near_clock(path: &Path) -> bool {
    NEAR_CLOCK.contains(&file_name(path).as_str())
}

/// Steam's windows belong to a helper program: show Steam instead.
fn steam_itself(path: &Path, running: &[(u32, PathBuf)]) -> PathBuf {
    if file_name(path) != "steamwebhelper.exe" {
        return path.to_path_buf();
    }
    running
        .iter()
        .map(|(_, p)| p)
        .find(|p| file_name(p) == "steam.exe")
        .unwrap_or(&path.to_path_buf())
        .clone()
}

fn start_folders() -> Vec<PathBuf> {
    [
        ("ProgramData", r"Microsoft\Windows\Start Menu\Programs"),
        ("APPDATA", r"Microsoft\Windows\Start Menu\Programs"),
        ("PUBLIC", "Desktop"),
        ("USERPROFILE", "Desktop"),
    ]
    .iter()
    .filter_map(|(var, rest)| Some(PathBuf::from(std::env::var_os(var)?).join(rest)))
    .collect()
}

fn shortcuts_in(folder: &Path, depth: usize) -> Vec<PathBuf> {
    let Ok(entries) = std::fs::read_dir(folder) else {
        return Vec::new();
    };
    entries
        .flatten()
        .flat_map(|e| {
            let path = e.path();
            // `file_type` does not follow links, so a folder linking to its parent is not entered.
            match e.file_type() {
                Ok(t) if t.is_dir() && depth < MAX_DEPTH => shortcuts_in(&path, depth + 1),
                Ok(t) if t.is_file() && is_link(&path) => vec![path],
                _ => Vec::new(),
            }
        })
        .collect()
}

/// The program a shortcut starts. Some apps point to their updater (Discord) or to a small starter, with
/// the real program in a folder named after its version.
fn program_of(link: &Link) -> PathBuf {
    let mut words = link.args.split_whitespace();
    let started = words
        .find(|w| w.eq_ignore_ascii_case("--processStart"))
        .and_then(|_| words.next())
        .map(|w| w.trim_matches('"'))
        .filter(|w| !w.contains(['\\', '/']));
    started
        .or_else(|| link.target.file_name()?.to_str())
        .and_then(|name| newest_version(link.target.parent()?, name))
        .unwrap_or_else(|| link.target.clone())
}

/// The version in a folder name such as `app-1.0.9180`.
fn version_of(dir: &Path) -> Option<Vec<u32>> {
    let name = dir.file_name()?.to_str()?;
    name.strip_prefix("app-")?
        .split('.')
        .map(|n| n.parse().ok())
        .collect()
}

fn newest_version(folder: &Path, program: &str) -> Option<PathBuf> {
    std::fs::read_dir(folder)
        .ok()?
        .flatten()
        .map(|e| e.path())
        .filter_map(|dir| Some((version_of(&dir)?, dir)))
        .filter(|(_, dir)| dir.join(program).is_file())
        .max()
        .map(|(_, dir)| dir.join(program))
}

fn letters(s: &str) -> String {
    s.chars()
        .filter(|c| c.is_alphanumeric())
        .flat_map(char::to_lowercase)
        .collect()
}

/// Whether a shortcut stands for the app itself, and not for a special way to start some other program
/// ("Python Docs", "Reset VLC"). `args` it needs would be lost, so only the plain ones count.
fn is_the_app(link: &Link) -> bool {
    let name = link.name.to_lowercase();
    if name.contains("uninstall") || name.starts_with("reset ") {
        return false;
    }
    let stem = letters(&app_name(&link.target));
    link.args.is_empty()
        || link.args.starts_with("--source-shortcut")
        || link.args.to_lowercase().contains("--processstart")
        || (!stem.is_empty() && letters(&link.name).contains(&stem))
}

fn from_links(mut links: Vec<Link>, protected: &Protected) -> Vec<App> {
    // The plainest shortcut with the fullest name wins when several lead to one app.
    links.sort_by_key(|l| {
        let special = !l.args.is_empty() || l.name.to_lowercase().contains("(admin");
        (special, std::cmp::Reverse(l.name.len()), l.name.clone())
    });
    let mut out: Vec<App> = Vec::new();
    for link in links.iter().filter(|l| is_the_app(l)) {
        let path = program_of(link);
        let developer_kit = path
            .to_string_lossy()
            .to_lowercase()
            .contains(r"\windows kits\");
        if !is_exe(&path) || developer_kit || is_protected(&path, protected) || !path.is_file() {
            continue;
        }
        if !out.iter().any(|a| same_program(Path::new(&a.path), &path)) {
            out.push(App {
                name: link.name.clone(),
                path: path.to_string_lossy().to_string(),
            });
        }
    }
    out
}

fn merge(installed: Vec<App>, open: &[PathBuf], protected: &Protected) -> Vec<AppChoice> {
    let choice = |a: App, open: bool| AppChoice {
        near_clock: stays_near_clock(Path::new(&a.path)),
        icon: None,
        name: a.name,
        path: a.path,
        open,
    };
    let mut out: Vec<AppChoice> = installed
        .into_iter()
        .map(|a| {
            let is_open = open.iter().any(|p| same_program(p, Path::new(&a.path)));
            choice(a, is_open)
        })
        .collect();
    for path in open {
        if is_protected(path, protected)
            || out.iter().any(|a| same_program(Path::new(&a.path), path))
        {
            continue;
        }
        let app = App {
            name: app_name(path),
            path: path.to_string_lossy().to_string(),
        };
        out.push(choice(app, true));
    }
    out.sort_by_key(|a| (!a.open, a.name.to_lowercase()));
    out
}

/// Whether two paths are the same program, also when one goes through a drive letter standing for a folder
/// (`subst`) or a linked folder.
pub(crate) fn same_program(a: &Path, b: &Path) -> bool {
    if crate::plan::norm(a) == crate::plan::norm(b) {
        return true;
    }
    file_name(a) == file_name(b)
        && matches!((a.canonicalize(), b.canonicalize()), (Ok(a), Ok(b)) if a == b)
}

/// Windows' component system on this thread, for reading shortcuts.
struct Com(bool);

impl Com {
    fn start() -> Self {
        // SAFETY: no requirements; every success is paired with the CoUninitialize in `drop`. A thread already set
        // up the other way answers with an error, still works, and must not be paired.
        Com(unsafe { CoInitializeEx(None, COINIT_APARTMENTTHREADED) }.is_ok())
    }
}

impl Drop for Com {
    fn drop(&mut self) {
        if self.0 {
            // SAFETY: pairs the successful CoInitializeEx above, on the same thread.
            unsafe { CoUninitialize() }
        }
    }
}

fn text(buf: &[u16]) -> String {
    let end = buf.iter().position(|c| *c == 0).unwrap_or(buf.len());
    String::from_utf16_lossy(&buf[..end])
}

/// Reads a shortcut. Needs [`Com`] on this thread. `None` for one without a program (a Store app, a web page).
fn read_link(path: &Path) -> Option<Link> {
    let file = crate::process::wide(&path.to_string_lossy());
    let mut target = vec![0u16; TEXT_LEN];
    let mut args = vec![0u16; TEXT_LEN];
    // SAFETY: COM is set up on this thread; `file` is null-terminated and every buffer outlives its call, which
    // is told the buffer's length. Loading only reads the file: `Resolve` (which may search or ask) is not called.
    unsafe {
        let link: IShellLinkW = CoCreateInstance(&ShellLink, None, CLSCTX_INPROC_SERVER).ok()?;
        link.cast::<IPersistFile>()
            .ok()?
            .Load(PCWSTR(file.as_ptr()), STGM_READ)
            .ok()?;
        let mut found = WIN32_FIND_DATAW::default();
        link.GetPath(&mut target, &mut found, 0).ok()?;
        link.GetArguments(&mut args).ok()?;
    }
    let target = text(&target);
    (!target.is_empty()).then(|| Link {
        name: path
            .file_stem()
            .map(|s| s.to_string_lossy().to_string())
            .unwrap_or_default(),
        target: target.into(),
        args: text(&args).trim().to_string(),
    })
}

/// A program's picture. Kept for as long as Kynthos runs, so the list opens at once the next time.
fn icon_of(path: &Path) -> Option<String> {
    static KEPT: OnceLock<Mutex<HashMap<PathBuf, Option<String>>>> = OnceLock::new();
    let kept = KEPT.get_or_init(Mutex::default);
    if let Some(icon) = kept
        .lock()
        .unwrap_or_else(PoisonError::into_inner)
        .get(path)
    {
        return icon.clone();
    }
    let icon = read_icon(path);
    kept.lock()
        .unwrap_or_else(PoisonError::into_inner)
        .insert(path.to_path_buf(), icon.clone());
    icon
}

fn read_icon(path: &Path) -> Option<String> {
    let file = crate::process::wide(&path.to_string_lossy());
    let mut info = SHFILEINFOW::default();
    // SAFETY: `file` is null-terminated and `info` has the size given.
    let ok = unsafe {
        SHGetFileInfoW(
            PCWSTR(file.as_ptr()),
            FILE_FLAGS_AND_ATTRIBUTES(0),
            Some(&mut info),
            std::mem::size_of::<SHFILEINFOW>() as u32,
            SHGFI_ICON | SHGFI_LARGEICON,
        )
    };
    if ok == 0 || info.hIcon.is_invalid() {
        return None;
    }
    let picture = pixels_of(info.hIcon);
    // SAFETY: the icon belongs to this function.
    let _ = unsafe { DestroyIcon(info.hIcon) };
    let (width, height, rgba) = picture?;
    let mut png = std::io::Cursor::new(Vec::new());
    image::RgbaImage::from_raw(width, height, rgba)?
        .write_to(&mut png, image::ImageFormat::Png)
        .ok()?;
    let data = base64::engine::general_purpose::STANDARD.encode(png.into_inner());
    Some(format!("data:image/png;base64,{data}"))
}

/// An icon as width, height and RGBA bytes.
fn pixels_of(icon: HICON) -> Option<(u32, u32, Vec<u8>)> {
    let mut parts = ICONINFO::default();
    // SAFETY: a valid icon; the two bitmaps handed out are deleted below.
    unsafe { GetIconInfo(icon, &mut parts) }.ok()?;
    // SAFETY: the screen's device context, released below.
    let screen = unsafe { GetDC(None) };
    let color = bitmap_pixels(screen, parts.hbmColor);
    let mask = bitmap_pixels(screen, parts.hbmMask);
    // SAFETY: handles from GetDC and GetIconInfo, no longer used after this.
    unsafe {
        ReleaseDC(None, screen);
        let _ = DeleteObject(parts.hbmColor.into());
        let _ = DeleteObject(parts.hbmMask.into());
    }
    let (width, height, mut px) = color?;
    // Old icons have no see-through values of their own: their mask says what to leave out.
    let no_alpha = px.as_chunks::<4>().0.iter().all(|p| p[3] == 0);
    for (i, p) in px.as_chunks_mut::<4>().0.iter_mut().enumerate() {
        p.swap(0, 2);
        if no_alpha {
            let hidden = mask
                .as_ref()
                .is_some_and(|(_, _, m)| m.get(i * 4).is_some_and(|v| *v != 0));
            p[3] = if hidden { 0 } else { 255 };
        }
    }
    Some((width, height, px))
}

/// A bitmap as width, height and BGRA bytes, top row first.
fn bitmap_pixels(screen: HDC, bitmap: HBITMAP) -> Option<(u32, u32, Vec<u8>)> {
    if bitmap.is_invalid() {
        return None;
    }
    let mut about = BITMAP::default();
    // SAFETY: `about` has the size given.
    let read = unsafe {
        GetObjectW(
            bitmap.into(),
            std::mem::size_of::<BITMAP>() as i32,
            Some(&mut about as *mut _ as *mut _),
        )
    };
    if read == 0 || !(1..=256).contains(&about.bmWidth) || !(1..=512).contains(&about.bmHeight) {
        return None;
    }
    let mut info = BITMAPINFO {
        bmiHeader: BITMAPINFOHEADER {
            biSize: std::mem::size_of::<BITMAPINFOHEADER>() as u32,
            biWidth: about.bmWidth,
            // Negative: top row first.
            biHeight: -about.bmHeight,
            biPlanes: 1,
            biBitCount: 32,
            biCompression: BI_RGB.0,
            ..Default::default()
        },
        ..Default::default()
    };
    let mut px = vec![0u8; about.bmWidth as usize * about.bmHeight as usize * 4];
    // SAFETY: `px` holds every row at 32 bits a pixel, as `info` asks for.
    let rows = unsafe {
        GetDIBits(
            screen,
            bitmap,
            0,
            about.bmHeight as u32,
            Some(px.as_mut_ptr() as *mut _),
            &mut info,
            DIB_RGB_COLORS,
        )
    };
    (rows == about.bmHeight).then_some((about.bmWidth as u32, about.bmHeight as u32, px))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::TempDir;

    fn link(name: &str, target: &Path, args: &str) -> Link {
        Link {
            name: name.into(),
            target: target.into(),
            args: args.into(),
        }
    }

    fn program(t: &TempDir, rest: &str) -> PathBuf {
        let path = t.path().join(rest);
        std::fs::create_dir_all(path.parent().unwrap()).unwrap();
        std::fs::write(&path, b"x").unwrap();
        path
    }

    #[test]
    fn the_plain_shortcut_names_an_app_once() {
        let t = TempDir::new("links");
        let player = program(&t, r"Player\player.exe");
        let python = program(&t, r"Py\pythonw.exe");
        let links = vec![
            link("Reset Player settings", &player, "--reset"),
            link("Player skinned", &player, "-skin"),
            link("Player", &player, ""),
            link("Player (Admin)", &player, ""),
            link("Uninstall Player", &program(&t, r"Player\unins.exe"), ""),
            link("IDLE", &python, "idle.pyw"),
            link("Gone", &t.path().join("gone.exe"), ""),
        ];
        let names: Vec<String> = from_links(links, &Protected::default())
            .into_iter()
            .map(|a| a.name)
            .collect();
        assert_eq!(names, ["Player"]);
    }

    #[test]
    fn an_updater_shortcut_leads_to_the_newest_program() {
        let t = TempDir::new("squirrel");
        let updater = program(&t, r"Chat\Update.exe");
        let old = program(&t, r"Chat\app-1.0.9\Chat.exe");
        let new = program(&t, r"Chat\app-1.0.10\Chat.exe");
        let l = link("Chat", &updater, "--processStart Chat.exe");
        assert_eq!(program_of(&l), new);
        let starter = program(&t, r"Chat\Chat.exe");
        assert_eq!(program_of(&link("Chat", &starter, "")), new);
        // A step saved before an update finds the new version once the old one is gone.
        assert_eq!(current(&old), old);
        std::fs::remove_file(&old).unwrap();
        assert_eq!(current(&old), new);
    }

    #[test]
    fn an_updater_cannot_point_outside_its_folder() {
        let t = TempDir::new("outside");
        let updater = program(&t, r"Chat\Update.exe");
        program(&t, r"Chat\app-1.0\Chat.exe");
        program(&t, "Other.exe");
        let l = link("Chat", &updater, r"--processStart ..\..\Other.exe");
        assert_eq!(program_of(&l), updater);
    }

    #[test]
    fn open_apps_come_first_and_are_not_listed_twice() {
        let apps = ["Zed", "Alpha"].map(|n| App {
            name: n.into(),
            path: format!(r"C:\Apps\{n}.exe"),
        });
        let open = [r"c:\apps\ZED.exe", r"C:\Apps\loose.exe"].map(PathBuf::from);
        let out = merge(apps.into(), &open, &Protected::default());
        let seen: Vec<(&str, bool)> = out.iter().map(|a| (a.name.as_str(), a.open)).collect();
        assert_eq!(seen, [("Loose", true), ("Zed", true), ("Alpha", false)]);
    }

    /// Reads this PC's real shortcuts: `cargo test -p kynthos-launch real_list -- --ignored --nocapture`.
    #[test]
    #[ignore = "needs a real Start menu"]
    fn real_list() {
        let started = std::time::Instant::now();
        let out = apps_to_choose();
        for a in &out {
            println!(
                "{} {} icon:{} clock:{} {}",
                if a.open { "*" } else { " " },
                a.name,
                a.icon.as_ref().map_or(0, String::len),
                a.near_clock,
                a.path
            );
        }
        println!("{} apps in {:?}", out.len(), started.elapsed());
        assert!(out.iter().any(|a| a.icon.is_some()));
    }
}
