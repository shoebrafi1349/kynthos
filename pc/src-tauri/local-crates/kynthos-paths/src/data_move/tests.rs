use super::*;

const OLD: &str = "old.id";
const NEW: &str = "new.id";

/// A temp folder with a space in its name, holding the roaming and local roots.
struct Temp(PathBuf);

impl Temp {
    fn new(name: &str) -> Self {
        let dir = std::env::temp_dir().join(format!("kynthos move {name} {}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        for root in ["roaming", "local"] {
            fs::create_dir_all(dir.join(root)).unwrap();
        }
        Self(dir)
    }
    fn roots(&self) -> Vec<PathBuf> {
        vec![self.0.join("roaming"), self.0.join("local")]
    }
    fn put(&self, path: &str, text: &str) {
        let path = self.0.join(path);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(path, text).unwrap();
    }
    fn get(&self, path: &str) -> String {
        fs::read_to_string(self.0.join(path)).unwrap_or_default()
    }
    fn run(&self) -> Outcome {
        move_data_with(&self.roots(), OLD, NEW, 2, &link_dir)
    }
    fn is_link(&self, path: &str) -> bool {
        fs::symlink_metadata(self.0.join(path)).is_ok_and(|m| m.file_type().is_symlink())
    }
}

impl Drop for Temp {
    fn drop(&mut self) {
        // Junctions first, so removing the tree cannot follow one.
        for root in ["roaming", "local"] {
            let old = self.0.join(root).join(OLD);
            if fs::symlink_metadata(&old).is_ok_and(|m| m.file_type().is_symlink()) {
                let _ = fs::remove_dir(&old);
            }
        }
        let _ = fs::remove_dir_all(&self.0);
    }
}

#[test]
fn normal_move_keeps_old_paths_working() {
    let t = Temp::new("normal");
    t.put("roaming/old.id/apollo/links.json", "links");
    t.put("local/old.id/covers/a.png", "art");
    assert_eq!(t.run(), Outcome::UseNew { moved: 2 });
    assert_eq!(t.get("roaming/new.id/apollo/links.json"), "links");
    assert_eq!(t.get("roaming/old.id/apollo/links.json"), "links");
    assert_eq!(t.get("local/old.id/covers/a.png"), "art");
    assert!(t.is_link("roaming/old.id") && t.is_link("local/old.id"));
}

#[test]
fn second_start_changes_nothing() {
    let t = Temp::new("second");
    t.put("roaming/old.id/a", "1");
    t.run();
    assert_eq!(t.run(), Outcome::UseNew { moved: 0 });
    assert_eq!(t.get("roaming/old.id/a"), "1");
}

#[test]
fn a_fresh_pc_gets_no_folders() {
    let t = Temp::new("fresh");
    assert_eq!(t.run(), Outcome::UseNew { moved: 0 });
    assert!(!t.0.join("roaming/old.id").exists());
    assert!(!t.0.join("roaming/new.id").exists());
}

#[test]
fn when_both_hold_data_nothing_changes() {
    let t = Temp::new("both");
    t.put("roaming/old.id/a", "old");
    t.put("local/old.id/b", "old local");
    t.put("local/new.id/b", "new local");
    assert!(matches!(t.run(), Outcome::KeepOld(_)));
    assert!(!t.is_link("roaming/old.id"));
    assert!(!t.0.join("roaming/new.id").exists());
    assert_eq!(t.get("local/old.id/b"), "old local");
    assert_eq!(t.get("local/new.id/b"), "new local");
}

#[test]
fn an_empty_new_folder_is_not_data() {
    let t = Temp::new("empty");
    t.put("roaming/old.id/a", "1");
    fs::create_dir_all(t.0.join("roaming/new.id/logs")).unwrap();
    assert_eq!(t.run(), Outcome::UseNew { moved: 1 });
    assert_eq!(t.get("roaming/new.id/a"), "1");
}

#[cfg(windows)]
#[test]
fn a_locked_file_keeps_the_old_folder() {
    use std::os::windows::fs::OpenOptionsExt;
    let t = Temp::new("locked");
    t.put("roaming/old.id/a", "1");
    t.put("local/old.id/held", "2");
    let held = fs::OpenOptions::new()
        .read(true)
        .share_mode(0)
        .open(t.0.join("local/old.id/held"))
        .unwrap();
    assert!(matches!(t.run(), Outcome::KeepOld(_)));
    drop(held);
    // The first folder moved and its old name still leads to it; the held one never moved.
    assert_eq!(t.get("roaming/old.id/a"), "1");
    assert_eq!(t.get("local/old.id/held"), "2");
    assert_eq!(t.run(), Outcome::UseNew { moved: 1 });
    assert_eq!(t.get("local/new.id/held"), "2");
}

#[test]
fn a_move_cut_off_before_the_link_is_finished() {
    let t = Temp::new("cut");
    t.put("roaming/new.id/a", "1");
    t.put(&format!("roaming/new.id/{MARKER}"), "");
    t.put("local/old.id/b", "2");
    assert_eq!(t.run(), Outcome::UseNew { moved: 1 });
    assert!(t.is_link("roaming/old.id"));
    assert_eq!(t.get("roaming/old.id/a"), "1");
    assert_eq!(t.get("local/new.id/b"), "2");
}

#[test]
fn a_failed_link_puts_the_folder_back() {
    let t = Temp::new("nolink");
    t.put("roaming/old.id/a", "1");
    let fail = |_: &Path, _: &Path| Err(io::Error::other("no"));
    let out = move_data_with(&t.roots(), OLD, NEW, 1, &fail);
    assert!(matches!(out, Outcome::KeepOld(_)));
    assert_eq!(t.get("roaming/old.id/a"), "1");
    assert!(!t.0.join("roaming/new.id").exists());
}

#[test]
fn a_stray_old_folder_after_the_move_does_not_win() {
    let t = Temp::new("stray");
    t.put("roaming/old.id/a", "1");
    t.run();
    fs::remove_dir(t.0.join("roaming/old.id")).unwrap();
    t.put("roaming/old.id/junk", "x");
    assert_eq!(t.run(), Outcome::UseNew { moved: 0 });
    assert_eq!(t.get("roaming/new.id/a"), "1");
}

#[test]
fn an_inner_folder_is_renamed_and_still_found_by_its_old_name() {
    let t = Temp::new("inner");
    t.put("roaming/app/before/config.json", "c");
    let parent = t.0.join("roaming/app");
    rename_folder(&parent, "before", "after").unwrap();
    rename_folder(&parent, "before", "after").unwrap();
    assert_eq!(t.get("roaming/app/after/config.json"), "c");
    assert_eq!(t.get("roaming/app/before/config.json"), "c");
    assert!(t.is_link("roaming/app/before"));
    fs::remove_dir(parent.join("before")).unwrap();
}
