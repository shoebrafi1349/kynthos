use serde::{Deserialize, Serialize};
use std::path::{Path, PathBuf};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, specta::Type)]
#[serde(rename_all = "lowercase")]
pub enum HostKind {
    Apollo,
    Vibepollo,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, specta::Type)]
pub struct HostInfo {
    pub kind: HostKind,
    pub config_dir: PathBuf,
    pub service_name: String,
}

impl HostInfo {
    pub fn install_dir(&self) -> PathBuf {
        self.config_dir
            .parent()
            .map(|p| p.to_path_buf())
            .unwrap_or_else(|| self.config_dir.clone())
    }

    pub fn assets_dir(&self) -> PathBuf {
        self.install_dir().join("assets")
    }

    pub fn covers_dir(&self) -> PathBuf {
        self.config_dir.join("covers")
    }

    pub fn display_name(&self) -> &'static str {
        match self.kind {
            HostKind::Apollo => "Apollo",
            HostKind::Vibepollo => "Vibepollo",
        }
    }

    pub fn apollo_default() -> HostInfo {
        HostInfo {
            kind: HostKind::Apollo,
            config_dir: PathBuf::from(r"C:\Program Files\Apollo\config"),
            service_name: "ApolloService".to_string(),
        }
    }
}

pub trait HostProbe {
    /// Folder holding the service executable (parent of ImagePath), None if the service is not installed.
    fn service_dir(&self, service_name: &str) -> Option<PathBuf>;
    fn exists(&self, path: &Path) -> bool;
    /// Contents of the manual override file, None if absent or unreadable.
    fn read_override(&self) -> Option<String>;
}

pub struct SystemProbe;

impl HostProbe for SystemProbe {
    fn service_dir(&self, service_name: &str) -> Option<PathBuf> {
        #[cfg(windows)]
        {
            use std::os::windows::process::CommandExt;
            use std::process::Command;

            // By full path: never a `reg.exe` planted next to Kynthos or in the current folder.
            let system_root = std::env::var_os("SystemRoot")
                .map(PathBuf::from)
                .unwrap_or_else(|| PathBuf::from(r"C:\Windows"));
            let output = Command::new(system_root.join("System32").join("reg.exe"))
                .args([
                    "query",
                    &format!(r"HKLM\SYSTEM\CurrentControlSet\Services\{}", service_name),
                    "/v",
                    "ImagePath",
                ])
                .creation_flags(0x08000000)
                .output()
                .ok()?;

            let stdout = String::from_utf8_lossy(&output.stdout);
            parse_image_path(&stdout)
        }
        #[cfg(not(windows))]
        {
            let _ = service_name;
            None
        }
    }

    fn exists(&self, path: &Path) -> bool {
        path.exists()
    }

    fn read_override(&self) -> Option<String> {
        let path = directories::BaseDirs::new()?
            .config_dir()
            .join(kynthos_paths::app_id())
            .join("apollo")
            .join("host-override.json");
        std::fs::read_to_string(path).ok()
    }
}

pub fn parse_image_path(stdout: &str) -> Option<PathBuf> {
    for line in stdout.lines() {
        let line = line.trim();
        if line.starts_with("ImagePath") {
            let parts: Vec<&str> = line.split_whitespace().collect();
            if parts.len() >= 3 {
                let type_str = parts[1];
                if let Some(idx) = line.find(type_str) {
                    let rest = &line[idx + type_str.len()..].trim_start();
                    let mut path_str = rest.to_string();
                    if path_str.starts_with('"') {
                        if let Some(end) = path_str[1..].find('"') {
                            path_str = path_str[1..end + 1].to_string();
                        }
                    } else {
                        if let Some(idx) = path_str.to_lowercase().find(".exe") {
                            path_str = path_str[..idx + 4].to_string();
                        }
                    }
                    let path = PathBuf::from(path_str);
                    return path.parent().map(engine_folder);
                }
            }
        }
    }
    None
}

/// Apollo and Vibepollo run their service from a `tools` folder inside the engine's own folder, which
/// is where `config`, `assets` and `sunshine.exe` are.
fn engine_folder(service_dir: &Path) -> PathBuf {
    let in_tools = service_dir
        .file_name()
        .is_some_and(|n| n.eq_ignore_ascii_case("tools"));
    match service_dir.parent() {
        Some(parent) if in_tools => parent.to_path_buf(),
        _ => service_dir.to_path_buf(),
    }
}

static CACHE: std::sync::RwLock<Option<HostInfo>> = std::sync::RwLock::new(None);

pub fn current() -> HostInfo {
    {
        if let Ok(guard) = CACHE.read()
            && let Some(info) = guard.clone()
        {
            return info;
        }
    }
    refresh()
}

pub fn refresh() -> HostInfo {
    let info = detect(&SystemProbe);
    if let Ok(mut guard) = CACHE.write() {
        *guard = Some(info.clone());
    }
    info
}

#[derive(Deserialize)]
struct OverrideData {
    kind: Option<HostKind>,
    config_dir: Option<String>,
    service_name: Option<String>,
}

pub fn detect(probe: &dyn HostProbe) -> HostInfo {
    let mut ovr_kind = None;
    let mut ovr_config_dir = None;
    let mut ovr_service_name = None;

    if let Some(content) = probe.read_override() {
        match serde_json::from_str::<OverrideData>(&content) {
            Ok(data) => {
                ovr_kind = data.kind;
                ovr_config_dir = data.config_dir.map(PathBuf::from);
                ovr_service_name = data.service_name;
            }
            Err(e) => {
                tracing::warn!("Invalid host-override.json ignored: {}", e);
            }
        }
    }

    let sunshinesvc_dir = probe.service_dir("sunshinesvc");
    let apollo_dir = probe.service_dir("ApolloService");

    let mut detected_kind = HostKind::Apollo;
    let mut detected_config_dir = HostInfo::apollo_default().config_dir;
    let mut detected_service = HostInfo::apollo_default().service_name;

    if let Some(d) = sunshinesvc_dir {
        let is_vibepollo = {
            let marker = d.join("config").join("vibeshine_state.json");
            probe.exists(&marker)
                || d.to_string_lossy().to_lowercase().contains("vibepollo")
                || d.to_string_lossy().to_lowercase().contains("vibeshine")
                || apollo_dir.is_none()
        };

        if is_vibepollo {
            detected_kind = HostKind::Vibepollo;
            detected_config_dir = d.join("config");
            detected_service = "sunshinesvc".to_string();
        } else if let Some(ad) = apollo_dir {
            detected_kind = HostKind::Apollo;
            detected_config_dir = ad.join("config");
            detected_service = "ApolloService".to_string();
        }
    } else if let Some(ad) = apollo_dir {
        detected_config_dir = ad.join("config");
        // Vibepollo keeps Apollo's service name; its own state file tells them apart.
        if probe.exists(&detected_config_dir.join("vibeshine_state.json")) {
            detected_kind = HostKind::Vibepollo;
        }
        detected_service = "ApolloService".to_string();
    }

    let final_kind = ovr_kind.unwrap_or(detected_kind);
    let final_service = ovr_service_name.unwrap_or_else(|| {
        if let Some(kind) = ovr_kind {
            if kind != detected_kind {
                match kind {
                    HostKind::Apollo => "ApolloService".to_string(),
                    HostKind::Vibepollo => "sunshinesvc".to_string(),
                }
            } else {
                detected_service
            }
        } else {
            detected_service
        }
    });
    let final_config_dir = ovr_config_dir.unwrap_or(detected_config_dir);

    HostInfo {
        kind: final_kind,
        config_dir: final_config_dir,
        service_name: final_service,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::{HashMap, HashSet};

    struct FakeProbe {
        services: HashMap<String, PathBuf>,
        exists: HashSet<PathBuf>,
        override_file: Option<String>,
    }

    impl HostProbe for FakeProbe {
        fn service_dir(&self, service_name: &str) -> Option<PathBuf> {
            self.services.get(service_name).cloned()
        }
        fn exists(&self, path: &Path) -> bool {
            self.exists.contains(path)
        }
        fn read_override(&self) -> Option<String> {
            self.override_file.clone()
        }
    }

    #[test]
    fn test_only_apollo() {
        let mut probe = FakeProbe {
            services: HashMap::new(),
            exists: HashSet::new(),
            override_file: None,
        };
        probe
            .services
            .insert("ApolloService".into(), PathBuf::from(r"C:\A"));
        let info = detect(&probe);
        assert_eq!(info.kind, HostKind::Apollo);
        assert_eq!(info.config_dir, PathBuf::from(r"C:\A\config"));
    }

    #[test]
    fn test_only_sunshinesvc() {
        let mut probe = FakeProbe {
            services: HashMap::new(),
            exists: HashSet::new(),
            override_file: None,
        };
        probe
            .services
            .insert("sunshinesvc".into(), PathBuf::from(r"C:\V"));
        let info = detect(&probe);
        assert_eq!(info.kind, HostKind::Vibepollo);
        assert_eq!(info.config_dir, PathBuf::from(r"C:\V\config"));
    }

    #[test]
    fn test_both_no_marker() {
        let mut probe = FakeProbe {
            services: HashMap::new(),
            exists: HashSet::new(),
            override_file: None,
        };
        probe
            .services
            .insert("ApolloService".into(), PathBuf::from(r"C:\A"));
        probe
            .services
            .insert("sunshinesvc".into(), PathBuf::from(r"C:\V"));
        let info = detect(&probe);
        assert_eq!(info.kind, HostKind::Apollo);
        assert_eq!(info.config_dir, PathBuf::from(r"C:\A\config"));
    }

    #[test]
    fn test_both_with_marker() {
        let mut probe = FakeProbe {
            services: HashMap::new(),
            exists: HashSet::new(),
            override_file: None,
        };
        probe
            .services
            .insert("ApolloService".into(), PathBuf::from(r"C:\A"));
        probe
            .services
            .insert("sunshinesvc".into(), PathBuf::from(r"C:\V"));
        probe
            .exists
            .insert(PathBuf::from(r"C:\V\config\vibeshine_state.json"));
        let info = detect(&probe);
        assert_eq!(info.kind, HostKind::Vibepollo);
        assert_eq!(info.config_dir, PathBuf::from(r"C:\V\config"));
    }

    #[test]
    fn test_both_dir_contains_vibepollo() {
        let mut probe = FakeProbe {
            services: HashMap::new(),
            exists: HashSet::new(),
            override_file: None,
        };
        probe
            .services
            .insert("ApolloService".into(), PathBuf::from(r"C:\A"));
        probe
            .services
            .insert("sunshinesvc".into(), PathBuf::from(r"C:\Vibepollo"));
        let info = detect(&probe);
        assert_eq!(info.kind, HostKind::Vibepollo);
        assert_eq!(info.config_dir, PathBuf::from(r"C:\Vibepollo\config"));
    }

    #[test]
    fn test_fallback() {
        let probe = FakeProbe {
            services: HashMap::new(),
            exists: HashSet::new(),
            override_file: None,
        };
        let info = detect(&probe);
        assert_eq!(info, HostInfo::apollo_default());
    }

    #[test]
    fn test_override_config_dir_only() {
        let mut probe = FakeProbe {
            services: HashMap::new(),
            exists: HashSet::new(),
            override_file: None,
        };
        probe.override_file = Some(r#"{"config_dir": "D:\\conf"}"#.into());
        let info = detect(&probe);
        assert_eq!(info.kind, HostKind::Apollo);
        assert_eq!(info.config_dir, PathBuf::from(r"D:\conf"));
    }

    #[test]
    fn test_override_kind_only() {
        let mut probe = FakeProbe {
            services: HashMap::new(),
            exists: HashSet::new(),
            override_file: None,
        };
        probe.override_file = Some(r#"{"kind": "vibepollo"}"#.into());
        let info = detect(&probe);
        assert_eq!(info.kind, HostKind::Vibepollo);
        assert_eq!(info.service_name, "sunshinesvc");
    }

    #[test]
    fn test_override_invalid_json() {
        let mut probe = FakeProbe {
            services: HashMap::new(),
            exists: HashSet::new(),
            override_file: None,
        };
        probe.override_file = Some(r#"{"kind":"#.into()); // invalid json
        let info = detect(&probe);
        assert_eq!(info, HostInfo::apollo_default());
    }

    #[test]
    fn vibepollo_under_the_apollo_service_name_is_recognised() {
        let mut probe = FakeProbe {
            services: HashMap::new(),
            exists: HashSet::new(),
            override_file: None,
        };
        probe
            .services
            .insert("ApolloService".into(), PathBuf::from(r"C:\A"));
        probe
            .exists
            .insert(PathBuf::from(r"C:\A\config\vibeshine_state.json"));
        let info = detect(&probe);
        assert_eq!(info.kind, HostKind::Vibepollo);
        assert_eq!(info.service_name, "ApolloService");
        assert_eq!(info.install_dir(), PathBuf::from(r"C:\A"));
    }

    #[test]
    fn a_service_in_the_tools_folder_gives_the_engine_folder() {
        assert_eq!(
            parse_image_path(
                r#"  ImagePath    REG_EXPAND_SZ    "C:\Program Files\Apollo\tools\sunshinesvc.exe" --service"#
            ),
            Some(PathBuf::from(r"C:\Program Files\Apollo"))
        );
    }

    #[test]
    fn test_parse_image_path() {
        assert_eq!(
            parse_image_path(
                r#"  ImagePath    REG_SZ    "C:\Program Files\Apollo\apollo.exe" --service"#
            ),
            Some(PathBuf::from(r"C:\Program Files\Apollo"))
        );
        assert_eq!(
            parse_image_path(
                r#"  ImagePath    REG_EXPAND_SZ    "C:\Program Files\Apollo\apollo.exe""#
            ),
            Some(PathBuf::from(r"C:\Program Files\Apollo"))
        );
        assert_eq!(
            parse_image_path(
                r#"  ImagePath    REG_SZ    C:\Program Files\Apollo\apollo.exe --service"#
            ),
            Some(PathBuf::from(r"C:\Program Files\Apollo"))
        );
        assert_eq!(
            parse_image_path(r#"  ImagePath    REG_SZ    C:\A B\apollo.exe -a"#),
            Some(PathBuf::from(r"C:\A B"))
        );
    }
}
