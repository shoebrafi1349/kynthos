//! Windows command lines as the streaming host stores them (`"C:\x\game.exe" -flag`), split into a program and its
//! arguments, and back. One splitter for the migration, the launcher and host sync, so they never disagree.

/// File types that end a program path in an unquoted command (`D:\Games\My Game\game.exe -x`).
const PROGRAM_ENDINGS: &[&str] = &[".exe", ".bat", ".cmd", ".com", ".lnk", ".url"];

/// The program and its arguments, or `None` for an empty command (the desktop has none).
///
/// A quoted program is taken whole. An unquoted one runs to the first known file ending (so spaces in the path
/// survive), else to the first space.
pub fn split_command(cmd: &str) -> Option<(String, String)> {
    let cmd = cmd.trim();
    if cmd.is_empty() {
        return None;
    }
    if let Some(rest) = cmd.strip_prefix('"') {
        let (program, after) = match rest.find('"') {
            Some(end) => (&rest[..end], &rest[end + 1..]),
            None => (rest, ""),
        };
        return Some((program.trim().to_string(), after.trim().to_string()));
    }
    let lower = cmd.to_ascii_lowercase();
    let mut cut: Option<usize> = None;
    for ending in PROGRAM_ENDINGS {
        let mut from = 0;
        while let Some(pos) = lower[from..].find(ending) {
            let end = from + pos + ending.len();
            let boundary = lower[end..].chars().next().is_none_or(char::is_whitespace);
            if boundary {
                cut = Some(cut.map_or(end, |c| c.min(end)));
                break;
            }
            from = end;
        }
    }
    let end = cut.unwrap_or_else(|| cmd.find(char::is_whitespace).unwrap_or(cmd.len()));
    Some((cmd[..end].trim().to_string(), cmd[end..].trim().to_string()))
}

/// A path with surrounding quotes and spaces removed (`"D:\Games\X"` and `D:\Games\X` are the same folder).
pub fn unquote(path: &str) -> String {
    path.trim().trim_matches('"').trim().to_string()
}

/// Joins a program and its arguments into one command line, quoting the program.
pub fn join_command(program: &str, arguments: &str) -> String {
    let program = unquote(program);
    let arguments = arguments.trim();
    if arguments.is_empty() {
        format!("\"{program}\"")
    } else {
        format!("\"{program}\" {arguments}")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn split(cmd: &str) -> (String, String) {
        split_command(cmd).unwrap()
    }

    #[test]
    fn a_quoted_program_alone() {
        assert_eq!(
            split(r#""D:\Games\God of War\GoW.exe""#),
            (r"D:\Games\God of War\GoW.exe".into(), String::new())
        );
    }

    #[test]
    fn a_quoted_program_with_arguments() {
        assert_eq!(
            split(
                r#""C:\Users\Example\AppData\Local\Programs\garyttierney\me3\bin\me3.exe" launch -g eldenring -p eldenring-def"#
            ),
            (
                r"C:\Users\Example\AppData\Local\Programs\garyttierney\me3\bin\me3.exe".into(),
                "launch -g eldenring -p eldenring-def".into()
            )
        );
        assert_eq!(
            split(r#""C:\Users\Example\AppData\Roaming\Crystal-Launcher\launcher.exe" /nosetup"#).1,
            "/nosetup"
        );
    }

    #[test]
    fn an_unquoted_path_with_spaces_ends_at_the_program() {
        assert_eq!(
            split(r"D:\Games\My Game\game.exe -windowed"),
            (r"D:\Games\My Game\game.exe".into(), "-windowed".into())
        );
    }

    #[test]
    fn a_folder_named_like_a_program_does_not_end_the_path() {
        assert_eq!(
            split(r"D:\Games\setup.exe tools\run.exe -x"),
            (r"D:\Games\setup.exe".into(), r"tools\run.exe -x".into())
        );
        assert_eq!(split(r"D:\x.exes\game.exe").0, r"D:\x.exes\game.exe");
    }

    #[test]
    fn an_unquoted_command_without_a_known_ending_splits_at_the_first_space() {
        assert_eq!(
            split("ping -t 127.0.0.1"),
            ("ping".into(), "-t 127.0.0.1".into())
        );
    }

    #[test]
    fn upper_case_endings_count_too() {
        assert_eq!(
            split(r#""C:\Windows\System32\PING.EXE" -t 127.0.0.1"#).1,
            "-t 127.0.0.1"
        );
        assert_eq!(
            split(r"C:\Windows\System32\PING.EXE -t").0,
            r"C:\Windows\System32\PING.EXE"
        );
    }

    #[test]
    fn an_empty_command_has_no_program() {
        assert!(split_command("   ").is_none());
    }

    #[test]
    fn an_unclosed_quote_takes_the_rest_as_the_program() {
        assert_eq!(split(r#""D:\Games\x.exe"#).0, r"D:\Games\x.exe");
    }

    #[test]
    fn quotes_around_folders_are_removed() {
        assert_eq!(
            unquote(r#" "D:\Games\God of War" "#),
            r"D:\Games\God of War"
        );
        assert_eq!(unquote(r"D:\Games\TotK"), r"D:\Games\TotK");
    }

    #[test]
    fn joining_quotes_the_program_and_splitting_gives_it_back() {
        let line = join_command(
            r"D:\Games\ERRv2.2.9.6\internals\launcher\ReforgedLauncher.exe",
            "--alt-save-profile-1",
        );
        assert_eq!(
            line,
            r#""D:\Games\ERRv2.2.9.6\internals\launcher\ReforgedLauncher.exe" --alt-save-profile-1"#
        );
        assert_eq!(
            split(&line),
            (
                r"D:\Games\ERRv2.2.9.6\internals\launcher\ReforgedLauncher.exe".into(),
                "--alt-save-profile-1".into()
            )
        );
        assert_eq!(join_command(r#""D:\a\b.exe""#, ""), r#""D:\a\b.exe""#);
    }
}
