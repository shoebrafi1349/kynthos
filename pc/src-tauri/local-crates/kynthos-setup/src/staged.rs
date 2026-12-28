//! Running an installer as administrator without trusting any folder a normal user can write to.
//!
//! The elevated script (given on the command line, no file on disk to tamper with) does this
//! AFTER the Windows permission question was answered:
//!
//! 1. makes a new folder under `%ProgramFiles%\Kynthos\staging` that only administrators and SYSTEM
//!    can write to,
//! 2. copies the downloaded installer into it,
//! 3. checks the SHA-256 of the COPY against the pinned value,
//! 4. checks the Authenticode signature of the COPY (valid, and signed by an allowed publisher),
//! 5. runs the COPY, never the original,
//! 6. removes the folder again.
//!
//! A program running as the same Windows user can swap the original any time it likes; it can no
//! longer change what gets run.

use crate::elevate::{EXIT_BAD_SIGNATURE, EXIT_HASH_CHANGED, ps_quote};

/// How the staged file is started.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Kind {
    /// An .exe installer, started directly.
    Exe,
    /// An .msi, started through `msiexec /i`.
    Msi,
}

pub struct StagedRun<'a> {
    /// The downloaded installer (untrusted until copied and checked).
    pub source: &'a std::path::Path,
    pub sha256: &'a str,
    /// Allowed signers: the Authenticode subject must name one as its organisation or common name.
    pub signers: &'a [&'a str],
    pub kind: Kind,
    /// Arguments after the installer (`/qn`, `/norestart`, ...). For an MSI they follow `/i <file>`.
    pub args: &'a [&'a str],
    /// PowerShell lines to run when the installer exits 0 or 3010 (already quoted).
    pub after_success: &'a str,
    /// Random hex, names the staging folder.
    pub stage_id: &'a str,
}

/// Optional PowerShell snippets around the installer invocation itself (after hash and signature
/// verification have passed).
#[derive(Debug, Clone, Copy, Default)]
pub struct StagedHooks<'a> {
    /// Runs right before the installer starts.
    pub before_install: &'a str,
    /// Runs when the installer exits with anything other than 0 or 3010 (or fails to launch).
    pub after_failure: &'a str,
}

fn is_hex(s: &str, len: usize) -> bool {
    s.len() == len && s.chars().all(|c| c.is_ascii_hexdigit())
}

/// 16 random hex characters for the staging folder name.
pub fn new_stage_id() -> String {
    let mut b = [0u8; 8];
    // The system has a random generator or Windows is not running; fall back to the clock.
    if getrandom::fill(&mut b).is_err() {
        let t = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_nanos())
            .unwrap_or(0);
        b = (t as u64).to_le_bytes();
    }
    b.iter().map(|x| format!("{x:02x}")).collect()
}

pub fn build_script(run: &StagedRun<'_>) -> Result<String, String> {
    build_script_with_hooks(run, &StagedHooks::default())
}

pub fn build_script_with_hooks(
    run: &StagedRun<'_>,
    hooks: &StagedHooks<'_>,
) -> Result<String, String> {
    if !is_hex(run.sha256, 64) {
        return Err("the pinned hash is not 64 hex characters".into());
    }
    if !is_hex(run.stage_id, 16) {
        return Err("the staging id is not 16 hex characters".into());
    }
    if run.signers.is_empty() {
        return Err("no allowed signer was given".into());
    }
    let source = ps_quote(&run.source.to_string_lossy())?;
    let signers = run
        .signers
        .iter()
        .map(|s| ps_quote(s))
        .collect::<Result<Vec<_>, _>>()?
        .join(",");
    let args = run
        .args
        .iter()
        .map(|a| ps_quote(a))
        .collect::<Result<Vec<_>, _>>()?
        .join(",");
    let (file_name, start) = match run.kind {
        Kind::Exe => (
            "installer.exe",
            if args.is_empty() {
                "$p = Start-Process -FilePath $file -Wait -PassThru".to_string()
            } else {
                format!(
                    "$p = Start-Process -FilePath $file -ArgumentList @({args}) -Wait -PassThru"
                )
            },
        ),
        Kind::Msi => (
            "installer.msi",
            format!(
                "$p = Start-Process -FilePath (Join-Path ([Environment]::SystemDirectory) 'msiexec.exe') \
                 -ArgumentList @('/i', ('\"' + $file + '\"'){}) -Wait -PassThru",
                if args.is_empty() {
                    String::new()
                } else {
                    format!(",{args}")
                }
            ),
        ),
    };
    let mut s = String::new();
    s.push_str("$ErrorActionPreference = 'Stop'\n");
    s.push_str(&format!("$src = {source}\n"));
    s.push_str(&format!(
        "$stage = Join-Path (Join-Path ([Environment]::GetFolderPath('ProgramFiles')) 'Kynthos\\staging') '{}'\n",
        run.stage_id
    ));
    s.push_str("$code = 1\n");
    s.push_str("try {\n");
    s.push_str("  New-Item -ItemType Directory -Force -Path $stage | Out-Null\n");
    s.push_str(
        "  & icacls.exe $stage /inheritance:r /grant:r '*S-1-5-32-544:(OI)(CI)F' '*S-1-5-18:(OI)(CI)F' | Out-Null\n",
    );
    s.push_str(&format!("  $file = Join-Path $stage '{file_name}'\n"));
    s.push_str("  Copy-Item -LiteralPath $src -Destination $file -Force\n");
    s.push_str("  $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $file).Hash.ToLower()\n");
    s.push_str(&format!(
        "  if ($hash -ne '{}') {{ $code = {EXIT_HASH_CHANGED} }}\n",
        run.sha256.to_ascii_lowercase()
    ));
    s.push_str("  else {\n");
    s.push_str("    $sig = Get-AuthenticodeSignature -LiteralPath $file\n");
    s.push_str("    $signed = $false\n");
    s.push_str(&format!(
        "    if ($sig.Status -eq 'Valid' -and $sig.SignerCertificate) {{\n      $subject = $sig.SignerCertificate.Subject\n      \
         foreach ($who in @({signers})) {{\n        if ($subject -match ('(^|, )(O|CN)=' + [regex]::Escape($who) + '(,|$)')) {{ $signed = $true }}\n      }}\n    }}\n"
    ));
    s.push_str(&format!(
        "    if (-not $signed) {{ $code = {EXIT_BAD_SIGNATURE} }}\n"
    ));
    s.push_str("    else {\n");
    if !hooks.before_install.trim().is_empty() {
        s.push_str("      $beforeOk = $true\n");
        s.push_str(hooks.before_install);
        s.push_str("      if ($beforeOk) {\n");
        s.push_str("        try {\n");
        s.push_str(&format!("          {start}\n"));
        s.push_str("          $code = $p.ExitCode\n");
        s.push_str("        } catch {\n          $code = 1\n        }\n");
        s.push_str("      }\n");
    } else {
        s.push_str("      try {\n");
        s.push_str(&format!("        {start}\n"));
        s.push_str("        $code = $p.ExitCode\n");
        s.push_str("      } catch {\n        $code = 1\n      }\n");
    }
    if !run.after_success.trim().is_empty() || !hooks.after_failure.trim().is_empty() {
        s.push_str("      if ($code -eq 0 -or $code -eq 3010) {\n");
        s.push_str(run.after_success);
        s.push_str("      }");
        if !hooks.after_failure.trim().is_empty() {
            s.push_str(" else {\n");
            s.push_str(hooks.after_failure);
            s.push_str("      }");
        }
        s.push('\n');
    }
    s.push_str("    }\n  }\n");
    s.push_str(
        "} finally {\n  Remove-Item -LiteralPath $stage -Recurse -Force -ErrorAction SilentlyContinue\n}\n",
    );
    s.push_str("exit $code\n");
    Ok(s)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;

    const SHA: &str = "7b3500ec0c774644ce5a435a48f61c046c48494d0f18b67afa0b3561931794b7";
    const ID: &str = "0123456789abcdef";

    fn run<'a>(src: &'a PathBuf, kind: Kind, after: &'a str) -> StagedRun<'a> {
        StagedRun {
            source: src,
            sha256: SHA,
            signers: &["SignPath Foundation"],
            kind,
            args: &["/qn", "/norestart"],
            after_success: after,
            stage_id: ID,
        }
    }

    #[test]
    fn the_copy_is_hashed_and_signature_checked_and_only_the_copy_is_run() {
        let src = PathBuf::from(r"C:\ProgramData\Kynthos\engine\2.0.0\setup.exe");
        let s = build_script(&run(&src, Kind::Exe, "")).unwrap();
        let copy = s.find("Copy-Item").unwrap();
        let hash = s.find("Get-FileHash").unwrap();
        let sig = s.find("Get-AuthenticodeSignature").unwrap();
        let start = s.find("Start-Process").unwrap();
        assert!(copy < hash && hash < sig && sig < start);
        assert!(s.contains("Get-FileHash -Algorithm SHA256 -LiteralPath $file"));
        assert!(s.contains("Start-Process -FilePath $file"));
        assert!(!s.contains("Start-Process -FilePath $src"));
        assert!(
            !s.contains("-LiteralPath $src)"),
            "the original is never hashed or run"
        );
        assert!(s.contains(SHA));
        assert!(s.contains("'SignPath Foundation'"));
        assert!(s.contains("$code = 9001") && s.contains("$code = 9002"));
        assert!(s.contains("'/qn','/norestart'"));
        assert!(s.contains("icacls.exe $stage /inheritance:r"));
        assert!(s.contains("Remove-Item -LiteralPath $stage -Recurse"));
        assert!(s.trim_end().ends_with("exit $code"));
        assert!(s.contains(&format!("'{ID}'")));
    }

    #[test]
    fn an_msi_runs_through_the_system_msiexec_with_the_staged_copy() {
        let src = PathBuf::from("a.msi");
        let s = build_script(&StagedRun {
            args: &["/qn", "TS_NOLAUNCH=1"],
            signers: &["Tailscale Inc."],
            ..run(&src, Kind::Msi, "")
        })
        .unwrap();
        assert!(s.contains("[Environment]::SystemDirectory"));
        assert!(s.contains("'/i', ('\"' + $file + '\"'),'/qn','TS_NOLAUNCH=1'"));
        assert!(s.contains("installer.msi"));
    }

    #[test]
    fn extras_only_run_after_a_good_install() {
        let src = PathBuf::from("a.exe");
        let s = build_script(&run(&src, Kind::Exe, "        Write-Output 'extras'\n")).unwrap();
        let gate = s.find("if ($code -eq 0 -or $code -eq 3010)").unwrap();
        assert!(s.find("extras").unwrap() > gate);
        assert!(s.find("Start-Process").unwrap() < gate);
    }

    #[test]
    fn a_curly_quote_in_the_path_cannot_break_out_of_the_literal() {
        for q in ['\u{2018}', '\u{2019}', '\u{201A}', '\u{201B}', '\''] {
            let src = PathBuf::from(format!("C:\\x{q};Start-Process cmd;{q}\\a.exe"));
            let s = build_script(&run(&src, Kind::Exe, "")).unwrap();
            let line = s.lines().find(|l| l.starts_with("$src = ")).unwrap();
            // Inside the literal every quote character comes in pairs.
            let inner = &line["$src = '".len()..line.len() - 1];
            let mut chars = inner.chars().peekable();
            while let Some(c) = chars.next() {
                if matches!(c, '\'' | '\u{2018}' | '\u{2019}' | '\u{201A}' | '\u{201B}') {
                    assert_eq!(chars.next(), Some(c), "unpaired quote in {line}");
                }
            }
        }
    }

    #[test]
    fn bad_input_is_refused() {
        let src = PathBuf::from("a.exe");
        assert!(
            build_script(&StagedRun {
                sha256: "abc",
                ..run(&src, Kind::Exe, "")
            })
            .is_err()
        );
        assert!(
            build_script(&StagedRun {
                stage_id: "x",
                ..run(&src, Kind::Exe, "")
            })
            .is_err()
        );
        assert!(
            build_script(&StagedRun {
                signers: &[],
                ..run(&src, Kind::Exe, "")
            })
            .is_err()
        );
        let bad = PathBuf::from("a\nb.exe");
        assert!(build_script(&run(&bad, Kind::Exe, "")).is_err());
    }

    #[test]
    fn stage_ids_are_random_hex() {
        let a = new_stage_id();
        assert!(is_hex(&a, 16));
        assert_ne!(a, new_stage_id());
    }

    #[test]
    fn hooks_run_before_install_and_on_failure_after_verification() {
        let src = PathBuf::from("a.exe");
        let s = build_script_with_hooks(
            &run(&src, Kind::Exe, "        Write-Output 'ok'\n"),
            &StagedHooks {
                before_install: "      Write-Output 'before'\n",
                after_failure: "        Write-Output 'rollback'\n",
            },
        )
        .unwrap();
        let sig = s.find("Get-AuthenticodeSignature").unwrap();
        let before = s.find("Write-Output 'before'").unwrap();
        let start = s.find("Start-Process").unwrap();
        let gate = s.find("if ($code -eq 0 -or $code -eq 3010)").unwrap();
        let ok = s.find("Write-Output 'ok'").unwrap();
        let rollback = s.find("Write-Output 'rollback'").unwrap();
        assert!(sig < before && before < start && start < gate);
        assert!(gate < ok && ok < rollback);
        assert!(s.contains("$beforeOk = $true"));
        assert!(s.contains("if ($beforeOk)"));
    }
}
