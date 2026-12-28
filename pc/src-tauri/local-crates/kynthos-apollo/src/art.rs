//! Stream client `.art` launch files: one `[key] value` per line (the stream client
//! `ShortcutTrampoline.parseArtFileData`). Matching is by `app_uuid`, so the
//! file keeps working when the cover changes.

pub fn art_file(host_uuid: &str, host_name: &str, app_uuid: &str, app_name: &str) -> String {
    let one_line = |s: &str| s.replace(['\r', '\n'], " ");
    format!(
        "# Kynthos launch file\n\
         [host_uuid] {}\n\
         [host_name] {}\n\
         [app_uuid] {}\n\
         [app_name] {}\n",
        one_line(host_uuid),
        one_line(host_name),
        one_line(app_uuid),
        one_line(app_name)
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_line_is_a_bracketed_key_or_comment() {
        let f = art_file("H-1", "EXAMPLE-PC", "A-2", "Elden Ring");
        for line in f.lines() {
            assert!(line.starts_with('#') || line.starts_with('['), "{line}");
        }
        assert!(f.contains("[app_uuid] A-2\n"));
        assert!(f.contains("[host_name] EXAMPLE-PC\n"));
    }

    #[test]
    fn newlines_in_names_cannot_inject_keys() {
        let f = art_file("H", "PC", "A", "Evil\n[app_uuid] other");
        let key_lines = f.lines().filter(|l| l.starts_with("[app_uuid]")).count();
        assert_eq!(key_lines, 1);
    }
}
