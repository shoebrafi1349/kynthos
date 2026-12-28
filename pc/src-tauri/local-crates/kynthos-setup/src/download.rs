//! Downloading the installer with a resumable transfer, then proving it is the
//! file we pinned (size and SHA-256) before anything runs it.

use sha2::{Digest, Sha256};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

/// What to download and what it must be.
#[derive(Debug, Clone)]
pub struct DownloadSpec {
    pub name: String,
    pub version: String,
    pub file: String,
    pub sha256: String,
    pub size: u64,
    pub url: String,
}

impl From<crate::pins::EnginePin> for DownloadSpec {
    fn from(p: crate::pins::EnginePin) -> Self {
        Self {
            name: p.name.to_string(),
            version: p.version.to_string(),
            file: p.file.to_string(),
            sha256: p.sha256.to_string(),
            size: p.size,
            url: p.url.to_string(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error)]
pub enum DownloadError {
    #[error("network: {0}")]
    Network(String),
    #[error("server answered {0}")]
    Status(u16),
    #[error("file error: {0}")]
    Io(String),
    #[error("the file is not the pinned one (size or hash differs)")]
    Mismatch,
    #[error("cancelled")]
    Cancelled,
}

pub fn sha256_file(path: &Path) -> std::io::Result<String> {
    let mut file = std::fs::File::open(path)?;
    let mut hasher = Sha256::new();
    let mut buf = vec![0u8; 64 * 1024];
    loop {
        let n = file.read(&mut buf)?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    Ok(hex(&hasher.finalize()))
}

pub fn sha256_bytes(bytes: &[u8]) -> String {
    hex(&Sha256::digest(bytes))
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

/// Size and hash must both match, compared without regard to letter case.
pub fn verify_file(path: &Path, sha256: &str, size: u64) -> Result<(), DownloadError> {
    let meta = std::fs::metadata(path).map_err(|e| DownloadError::Io(e.to_string()))?;
    if meta.len() != size {
        return Err(DownloadError::Mismatch);
    }
    let actual = sha256_file(path).map_err(|e| DownloadError::Io(e.to_string()))?;
    if actual.eq_ignore_ascii_case(sha256) {
        Ok(())
    } else {
        Err(DownloadError::Mismatch)
    }
}

fn io(e: std::io::Error) -> DownloadError {
    DownloadError::Io(e.to_string())
}

/// Downloads into `dir/<file>`, resuming `<file>.part` when one exists, and
/// returns the verified path. A file that is already there and verifies is
/// reused. A download that fails the check is deleted, never kept.
/// `progress(done, total)` is called as bytes arrive.
pub async fn download_verified(
    spec: &DownloadSpec,
    dir: &Path,
    cancel: &AtomicBool,
    mut progress: impl FnMut(u64, u64),
) -> Result<PathBuf, DownloadError> {
    std::fs::create_dir_all(dir).map_err(io)?;
    let target = dir.join(&spec.file);
    if target.exists() {
        if verify_file(&target, &spec.sha256, spec.size).is_ok() {
            progress(spec.size, spec.size);
            return Ok(target);
        }
        let _ = std::fs::remove_file(&target);
    }
    let part = dir.join(format!("{}.part", spec.file));
    let mut have = std::fs::metadata(&part).map(|m| m.len()).unwrap_or(0);
    if have > spec.size {
        let _ = std::fs::remove_file(&part);
        have = 0;
    }

    if have < spec.size {
        fetch_into(spec, &part, have, cancel, &mut progress).await?;
        let got = std::fs::metadata(&part).map(|m| m.len()).unwrap_or(0);
        if got < spec.size {
            // Keep the partial file: the next try resumes from it.
            return Err(DownloadError::Network("the connection ended early".into()));
        }
    }
    std::fs::rename(&part, &target).map_err(io)?;
    match verify_file(&target, &spec.sha256, spec.size) {
        Ok(()) => Ok(target),
        Err(e) => {
            let _ = std::fs::remove_file(&target);
            Err(e)
        }
    }
}

/// How long the connection may be silent before the download gives up (a stalled stream).
pub const READ_TIMEOUT: Duration = Duration::from_secs(30);
/// How often a silent connection is interrupted to look at Cancel.
const CANCEL_POLL: Duration = Duration::from_millis(250);

async fn fetch_into(
    spec: &DownloadSpec,
    part: &Path,
    have: u64,
    cancel: &AtomicBool,
    progress: &mut impl FnMut(u64, u64),
) -> Result<(), DownloadError> {
    fetch_with_timeout(spec, part, have, cancel, progress, READ_TIMEOUT).await
}

async fn fetch_with_timeout(
    spec: &DownloadSpec,
    part: &Path,
    mut have: u64,
    cancel: &AtomicBool,
    progress: &mut impl FnMut(u64, u64),
    read_timeout: Duration,
) -> Result<(), DownloadError> {
    let client = reqwest::Client::builder()
        .connect_timeout(Duration::from_secs(15))
        .read_timeout(read_timeout.max(Duration::from_secs(1)))
        .build()
        .map_err(|e| DownloadError::Network(e.to_string()))?;
    let mut req = client.get(&spec.url);
    if have > 0 {
        req = req.header(reqwest::header::RANGE, format!("bytes={have}-"));
    }
    let mut resp = req
        .send()
        .await
        .map_err(|e| DownloadError::Network(e.to_string()))?;
    let status = resp.status().as_u16();
    if status == 200 && have > 0 {
        have = 0; // the server ignored the range: start over
    } else if status != 200 && status != 206 {
        return Err(DownloadError::Status(status));
    }
    let mut file = std::fs::OpenOptions::new()
        .create(true)
        .write(true)
        .append(have > 0)
        .truncate(have == 0)
        .open(part)
        .map_err(io)?;
    let mut last_data = std::time::Instant::now();
    loop {
        // Look at Cancel several times a second, even while the connection is silent.
        if cancel.load(Ordering::SeqCst) {
            return Err(DownloadError::Cancelled);
        }
        match tokio::time::timeout(CANCEL_POLL, resp.chunk()).await {
            Ok(Ok(Some(chunk))) => {
                last_data = std::time::Instant::now();
                if have + chunk.len() as u64 > spec.size {
                    // More than the pinned file: a wrong or hostile file. Stop before the disk fills.
                    let _ = std::fs::remove_file(part);
                    return Err(DownloadError::Mismatch);
                }
                file.write_all(&chunk).map_err(io)?;
                have += chunk.len() as u64;
                progress(have.min(spec.size), spec.size);
            }
            Ok(Ok(None)) => break,
            Ok(Err(e)) => return Err(DownloadError::Network(e.to_string())),
            Err(_) if last_data.elapsed() >= read_timeout => {
                return Err(DownloadError::Network(format!(
                    "no data for {} seconds",
                    read_timeout.as_secs()
                )));
            }
            Err(_) => {}
        }
    }
    file.flush().map_err(io)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;

    /// A server that sends the start of a file and then says nothing.
    async fn stalled_server(total: usize, sent: usize) -> std::net::SocketAddr {
        use tokio::io::AsyncWriteExt;
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        tokio::spawn(async move {
            while let Ok((mut s, _)) = listener.accept().await {
                tokio::spawn(async move {
                    let head = format!("HTTP/1.1 200 OK\r\nContent-Length: {total}\r\n\r\n");
                    let _ = s.write_all(head.as_bytes()).await;
                    let _ = s.write_all(&vec![7u8; sent]).await;
                    tokio::time::sleep(Duration::from_secs(60)).await;
                });
            }
        });
        addr
    }

    fn spec_for(addr: std::net::SocketAddr, size: u64) -> DownloadSpec {
        DownloadSpec {
            name: "t".into(),
            version: "0".into(),
            file: "t.bin".into(),
            sha256: "0".repeat(64),
            size,
            url: format!("http://{addr}/t.bin"),
        }
    }

    #[tokio::test]
    async fn a_stalled_stream_gives_up_instead_of_hanging() {
        let addr = stalled_server(1000, 10).await;
        let dir = tempfile::tempdir().unwrap();
        let cancel = AtomicBool::new(false);
        let started = std::time::Instant::now();
        let r = fetch_with_timeout(
            &spec_for(addr, 1000),
            &dir.path().join("p.part"),
            0,
            &cancel,
            &mut |_, _| {},
            Duration::from_millis(700),
        )
        .await;
        assert!(matches!(r, Err(DownloadError::Network(_))), "{r:?}");
        assert!(started.elapsed() < Duration::from_secs(10));
    }

    #[tokio::test]
    async fn cancel_interrupts_a_silent_connection_quickly() {
        let addr = stalled_server(1000, 10).await;
        let dir = tempfile::tempdir().unwrap();
        let cancel = Arc::new(AtomicBool::new(false));
        let flag = cancel.clone();
        tokio::spawn(async move {
            tokio::time::sleep(Duration::from_millis(400)).await;
            flag.store(true, Ordering::SeqCst);
        });
        let started = std::time::Instant::now();
        let r = fetch_with_timeout(
            &spec_for(addr, 1000),
            &dir.path().join("p.part"),
            0,
            &cancel,
            &mut |_, _| {},
            Duration::from_secs(30),
        )
        .await;
        assert_eq!(r, Err(DownloadError::Cancelled));
        assert!(started.elapsed() < Duration::from_secs(5));
    }

    #[tokio::test]
    async fn a_server_that_sends_more_than_the_pinned_size_is_stopped() {
        let addr = stalled_server(5000, 5000).await;
        let dir = tempfile::tempdir().unwrap();
        let cancel = AtomicBool::new(false);
        let r = fetch_with_timeout(
            &spec_for(addr, 100),
            &dir.path().join("p.part"),
            0,
            &cancel,
            &mut |_, _| {},
            Duration::from_secs(5),
        )
        .await;
        assert_eq!(r, Err(DownloadError::Mismatch));
        assert!(!dir.path().join("p.part").exists());
    }

    #[test]
    fn known_sha256_vector() {
        assert_eq!(
            sha256_bytes(b"abc"),
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
    }

    #[test]
    fn verify_accepts_the_right_file_and_rejects_wrong_hash_or_size() {
        let dir = tempfile::tempdir().unwrap();
        let p = dir.path().join("f.bin");
        std::fs::write(&p, b"abc").unwrap();
        let good = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        assert!(verify_file(&p, good, 3).is_ok());
        assert!(verify_file(&p, &good.to_uppercase(), 3).is_ok());
        assert_eq!(verify_file(&p, good, 4), Err(DownloadError::Mismatch));
        assert_eq!(
            verify_file(&p, &"0".repeat(64), 3),
            Err(DownloadError::Mismatch)
        );
        assert!(matches!(
            verify_file(&dir.path().join("nope"), good, 3),
            Err(DownloadError::Io(_))
        ));
    }
}
