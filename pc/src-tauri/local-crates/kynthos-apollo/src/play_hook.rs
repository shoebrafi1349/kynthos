//! The host's pre-launch step for games with settings to swap or steps to run: the host runs it before a
//! streamed game starts (and again after it ends), and it tells Kynthos on this PC, which does the work. The game
//! waits for the "before" half; if Kynthos is closed, the game starts as usual.

use crate::error::ApolloError;
use crate::extras::backup_script_path;
use serde_json::{Value, json};
use std::path::{Path, PathBuf};

pub const SCRIPT_NAME: &str = "kynthos-play-hook.ps1";
const KEY_NAME: &str = "kynthos-play-hook.key";

const SCRIPT: &str = r#"param(
    [Parameter(Mandatory = $true)][ValidateSet('before', 'after')][string]$Phase,
    [Parameter(Mandatory = $true)][string]$Game,
    [Parameter(Mandatory = $true)][string]$KeyFile
)
# Written by Kynthos. Never stops the game: every failure is only noted.
try {
    $key = (Get-Content -LiteralPath $KeyFile -Raw).Trim()
    $body = @{ phase = $Phase; game = $Game; client = "$env:APOLLO_CLIENT_NAME" } | ConvertTo-Json -Compress
    Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:47112/play/hook' -Headers @{ 'X-Kynthos-Play' = $key } `
        -ContentType 'application/json' -Body ([System.Text.Encoding]::UTF8.GetBytes($body)) -TimeoutSec 300 | Out-Null
} catch {
    Write-Output "[kynthos-play-hook] $Phase did not reach Kynthos: $($_.Exception.Message)"
}
exit 0
"#;

fn file(name: &str) -> PathBuf {
    backup_script_path().with_file_name(name)
}

/// The secret the hook sends, made once. It only lets a program on this PC say that a game starts or ended.
pub fn key() -> std::io::Result<String> {
    let path = file(KEY_NAME);
    if let Ok(k) = std::fs::read_to_string(&path)
        && !k.trim().is_empty()
    {
        return Ok(k.trim().to_string());
    }
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir)?;
    }
    let key = format!(
        "{}{}",
        uuid::Uuid::new_v4().simple(),
        uuid::Uuid::new_v4().simple()
    );
    std::fs::write(&path, &key)?;
    Ok(key)
}

/// Writes the script and the key; `(script, key file)`.
pub fn install() -> Result<(PathBuf, PathBuf), ApolloError> {
    key()?;
    let script = file(SCRIPT_NAME);
    std::fs::write(&script, SCRIPT)?;
    Ok((script, file(KEY_NAME)))
}

/// The prep-cmd entry for one game.
pub fn prep_cmd(script: &Path, key_file: &Path, game: &str) -> Value {
    let cmd = |phase: &str| {
        format!(
            "powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File \"{}\" -Phase {phase} -Game \"{game}\" -KeyFile \"{}\"",
            script.display(),
            key_file.display()
        )
    };
    json!({ "do": cmd("before"), "undo": cmd("after"), "elevated": false })
}
