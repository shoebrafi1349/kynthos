//! Closing real programs. They show small windows, so they run only when asked:
//! `cargo test -p kynthos-launch --test real_close -- --ignored`.
#![cfg(windows)]

use kynthos_launch::apps::WindowsApps;
use kynthos_launch::steps::Apps;
use std::path::PathBuf;
use std::process::{Child, Command};
use std::time::{Duration, Instant};

/// A copy of PowerShell under its own name, showing a window that does `on_close` when asked to close.
struct Sample {
    folder: PathBuf,
    program: PathBuf,
    child: Child,
}

impl Sample {
    fn start(name: &str, on_close: &str) -> Self {
        let folder =
            std::env::temp_dir().join(format!("kynthos-close-{name}-{}", std::process::id()));
        std::fs::create_dir_all(&folder).unwrap();
        let program = folder.join(format!("{name}.exe"));
        let root = std::env::var("SystemRoot").unwrap();
        std::fs::copy(
            format!(r"{root}\System32\WindowsPowerShell\v1.0\powershell.exe"),
            &program,
        )
        .unwrap();
        let ready = folder.join("ready");
        let script = format!(
            "Add-Type -AssemblyName System.Windows.Forms; $f = New-Object Windows.Forms.Form; \
             $f.Text = 'Kynthos test'; $f.Width = 220; $f.Height = 90; \
             $f.Add_Shown({{ Set-Content '{}' 1 }}); \
             $f.Add_FormClosing({{ param($s, $e) {on_close} }}); [Windows.Forms.Application]::Run($f)",
            ready.display()
        );
        let child = Command::new(&program)
            .args(["-NoProfile", "-WindowStyle", "Hidden", "-Command", &script])
            .spawn()
            .unwrap();
        let until = Instant::now() + Duration::from_secs(20);
        while !ready.exists() {
            assert!(Instant::now() < until, "the sample window did not open");
            std::thread::sleep(Duration::from_millis(100));
        }
        Self {
            folder,
            program,
            child,
        }
    }
}

impl Drop for Sample {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
        let _ = std::fs::remove_dir_all(&self.folder);
    }
}

#[test]
#[ignore = "shows windows"]
fn an_app_that_hides_near_the_clock_is_shut_down() {
    let s = Sample::start(
        "Hides",
        "if ($e.CloseReason -eq 'UserClosing') { $e.Cancel = $true; $s.Hide() }",
    );
    WindowsApps.close(&s.program, "Hides").unwrap();
    assert!(!WindowsApps.is_running(&s.program));
}

#[test]
#[ignore = "shows windows"]
fn an_app_with_a_question_open_is_left_alone() {
    let s = Sample::start("Asks", "$e.Cancel = $true");
    assert!(WindowsApps.close(&s.program, "Asks").is_err());
    assert!(WindowsApps.is_running(&s.program));
}

#[test]
#[ignore = "shows windows"]
fn an_app_that_refuses_to_end_while_hidden_is_left_alone() {
    let s = Sample::start("Refuses", "$e.Cancel = $true; $s.Hide()");
    assert!(WindowsApps.close(&s.program, "Refuses").is_err());
    assert!(WindowsApps.is_running(&s.program));
}

#[test]
#[ignore = "shows windows"]
fn an_ordinary_app_closes() {
    let s = Sample::start("Plain", "");
    WindowsApps.close(&s.program, "Plain").unwrap();
    assert!(!WindowsApps.is_running(&s.program));
}
