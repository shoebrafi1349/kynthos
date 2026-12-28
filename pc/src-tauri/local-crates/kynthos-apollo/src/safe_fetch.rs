//! The one way Kynthos downloads a picture from the internet (security review item M4).
//!
//! A paired device (or anyone holding its token) names the URL, so the download must not be
//! usable to reach things inside the home network. Every hop, the first request and each redirect,
//! must be https to a real host name, the name is resolved here and every answer must be a public
//! address, and the connection then goes to the address that was checked (so the name cannot be
//! changed to a private one between the check and the connection). The body is read in pieces up to
//! a hard byte cap, and decoding is limited in size.

use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};
use std::time::Duration;
use tracing::warn;

/// Redirects followed before giving up.
const MAX_REDIRECTS: usize = 3;
const CONNECT_TIMEOUT: Duration = Duration::from_secs(10);
/// Widest or tallest picture that is decoded. Posters and heroes are far below this.
pub const MAX_DIMENSION: u32 = 8192;
/// Most memory a decode may use.
const MAX_DECODE_BYTES: u64 = 256 * 1024 * 1024;

/// Why a download was refused. The text is safe to send to a device: no host, path or address.
#[derive(Debug, Clone, Copy, PartialEq, Eq, thiserror::Error)]
pub enum FetchError {
    #[error("That picture address is not allowed")]
    Blocked,
    #[error("The picture is too large")]
    TooLarge,
    #[error("The picture could not be downloaded")]
    Failed,
}

fn v4_is_public(ip: Ipv4Addr) -> bool {
    let [a, b, c, _] = ip.octets();
    !(ip.is_private()
        || ip.is_loopback()
        || ip.is_link_local()
        || ip.is_unspecified()
        || ip.is_broadcast()
        || ip.is_multicast()
        || ip.is_documentation()
        || a == 0
        || (a == 100 && (64..=127).contains(&b))
        || (a == 192 && b == 0 && c == 0)
        || (a == 198 && (b == 18 || b == 19))
        || a >= 240)
}

fn v6_is_public(ip: Ipv6Addr) -> bool {
    if let Some(v4) = ip.to_ipv4_mapped() {
        return v4_is_public(v4);
    }
    let first = ip.segments()[0];
    !(ip.is_loopback()
        || ip.is_unspecified()
        || ip.is_multicast()
        || (first & 0xfe00) == 0xfc00
        || (first & 0xffc0) == 0xfe80
        || (first == 0x0064 && ip.segments()[1] == 0xff9b))
}

/// Whether `ip` is an address on the public internet (not private, loopback, link-local, shared
/// carrier-grade, multicast, reserved or an IPv4 address in disguise).
pub fn is_public_ip(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v) => v4_is_public(v),
        IpAddr::V6(v) => v6_is_public(v),
    }
}

/// The host of an acceptable picture URL: https, a real name (no IP literal, no `localhost`,
/// `.local` or `.internal`), no user name or password.
pub fn checked_host(url: &reqwest::Url) -> Result<String, FetchError> {
    if url.scheme() != "https" || !url.username().is_empty() || url.password().is_some() {
        return Err(FetchError::Blocked);
    }
    let host = url
        .host_str()
        .ok_or(FetchError::Blocked)?
        .to_ascii_lowercase();
    let host = host.trim_end_matches('.').to_string();
    if host.is_empty()
        || host.starts_with('[')
        || host.parse::<IpAddr>().is_ok()
        || host == "localhost"
        || host.ends_with(".localhost")
        || host.ends_with(".local")
        || host.ends_with(".internal")
    {
        return Err(FetchError::Blocked);
    }
    Ok(host)
}

/// Resolves `host` and returns its addresses, or `Blocked` when any of them is not public.
async fn public_addresses(host: &str, port: u16) -> Result<Vec<SocketAddr>, FetchError> {
    let found: Vec<SocketAddr> = tokio::net::lookup_host((host, port))
        .await
        .map_err(|e| {
            warn!("Picture host did not resolve: {e}");
            FetchError::Failed
        })?
        .collect();
    if found.is_empty() {
        return Err(FetchError::Failed);
    }
    if found.iter().any(|a| !is_public_ip(a.ip())) {
        warn!("Picture host {host} points at a non-public address, refused");
        return Err(FetchError::Blocked);
    }
    Ok(found)
}

async fn hop(url: &reqwest::Url, user_agent: &str) -> Result<reqwest::Response, FetchError> {
    let host = checked_host(url)?;
    let port = url.port_or_known_default().unwrap_or(443);
    let addrs = public_addresses(&host, port).await?;
    let client = reqwest::Client::builder()
        .redirect(reqwest::redirect::Policy::none())
        .connect_timeout(CONNECT_TIMEOUT)
        .user_agent(user_agent)
        .resolve_to_addrs(&host, &addrs)
        .build()
        .map_err(|_| FetchError::Failed)?;
    client.get(url.clone()).send().await.map_err(|e| {
        warn!("Picture download failed: {e}");
        FetchError::Failed
    })
}

async fn download_inner(
    url: &str,
    max_bytes: usize,
    user_agent: &str,
) -> Result<Vec<u8>, FetchError> {
    let mut url = reqwest::Url::parse(url).map_err(|_| FetchError::Blocked)?;
    let mut res = hop(&url, user_agent).await?;
    for _ in 0..MAX_REDIRECTS {
        if !res.status().is_redirection() {
            break;
        }
        let next = res
            .headers()
            .get(reqwest::header::LOCATION)
            .and_then(|v| v.to_str().ok())
            .and_then(|l| url.join(l).ok())
            .ok_or(FetchError::Failed)?;
        url = next;
        res = hop(&url, user_agent).await?;
    }
    if !res.status().is_success() {
        return Err(FetchError::Failed);
    }
    if res.content_length().is_some_and(|n| n > max_bytes as u64) {
        return Err(FetchError::TooLarge);
    }
    let mut body = Vec::new();
    while let Some(chunk) = res.chunk().await.map_err(|_| FetchError::Failed)? {
        if body.len() + chunk.len() > max_bytes {
            return Err(FetchError::TooLarge);
        }
        body.extend_from_slice(&chunk);
    }
    Ok(body)
}

/// Downloads `url` (a picture) with every check described above. `total` bounds the whole job.
pub async fn download(
    url: &str,
    max_bytes: usize,
    total: Duration,
    user_agent: &str,
) -> Result<Vec<u8>, FetchError> {
    tokio::time::timeout(total, download_inner(url, max_bytes, user_agent))
        .await
        .map_err(|_| FetchError::Failed)?
}

/// Decodes a picture, refusing one wider or taller than `MAX_DIMENSION` or one that would need
/// more than 256 MiB to decode (a small file can claim a huge picture).
pub fn decode_limited(bytes: &[u8]) -> Result<image::DynamicImage, String> {
    let mut reader = image::ImageReader::new(std::io::Cursor::new(bytes))
        .with_guessed_format()
        .map_err(|e| e.to_string())?;
    let mut limits = image::Limits::default();
    limits.max_image_width = Some(MAX_DIMENSION);
    limits.max_image_height = Some(MAX_DIMENSION);
    limits.max_alloc = Some(MAX_DECODE_BYTES);
    reader.limits(limits);
    reader.decode().map_err(|e| e.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ip(text: &str) -> IpAddr {
        text.parse().unwrap()
    }

    #[test]
    fn private_loopback_and_special_addresses_are_not_public() {
        for bad in [
            "127.0.0.1",
            "10.1.2.3",
            "172.16.0.9",
            "192.168.1.1",
            "169.254.169.254",
            "100.64.0.1",
            "100.127.255.255",
            "0.0.0.0",
            "0.1.2.3",
            "224.0.0.1",
            "255.255.255.255",
            "198.18.0.1",
            "240.0.0.1",
            "::1",
            "::",
            "fe80::1",
            "fd00::1",
            "fc00::1",
            "ff02::1",
            "::ffff:192.168.1.1",
            "::ffff:127.0.0.1",
            "64:ff9b::7f00:1",
        ] {
            assert!(!is_public_ip(ip(bad)), "{bad} must not be public");
        }
    }

    #[test]
    fn ordinary_internet_addresses_are_public() {
        for good in [
            "8.8.8.8",
            "93.184.216.34",
            "100.63.0.1",
            "100.128.0.1",
            "2606:4700::1111",
        ] {
            assert!(is_public_ip(ip(good)), "{good} must be public");
        }
    }

    fn host_of(url: &str) -> Result<String, FetchError> {
        checked_host(&reqwest::Url::parse(url).unwrap())
    }

    #[test]
    fn only_https_to_a_real_name_is_accepted() {
        assert_eq!(
            host_of("https://cdn2.steamgriddb.com/a.png").unwrap(),
            "cdn2.steamgriddb.com"
        );
        for bad in [
            "http://cdn2.steamgriddb.com/a.png",
            "https://127.0.0.1/a.png",
            "https://[::1]/a.png",
            "https://192.168.1.1/a.png",
            "https://localhost/a.png",
            "https://printer.local/a.png",
            "https://nas.internal/a.png",
            "https://user:pw@cdn.example.com/a.png",
            "file:///C:/Windows/win.ini",
            "ftp://example.com/a.png",
        ] {
            assert_eq!(host_of(bad), Err(FetchError::Blocked), "{bad}");
        }
    }

    #[tokio::test]
    async fn a_name_that_resolves_to_loopback_is_refused_after_resolution() {
        // `localhost.` style names are caught by name; this one only fails once resolved.
        let blocked = public_addresses("localhost", 443).await;
        assert_eq!(blocked, Err(FetchError::Blocked));
    }

    #[tokio::test]
    async fn download_refuses_local_targets_without_connecting() {
        for url in [
            "http://127.0.0.1:1/x.png",
            "https://127.0.0.1:1/x.png",
            "https://localhost:1/x.png",
        ] {
            let got = download(url, 1024, Duration::from_secs(5), "test").await;
            assert_eq!(got, Err(FetchError::Blocked), "{url}");
        }
    }

    fn png(w: u32, h: u32) -> Vec<u8> {
        let img = image::RgbImage::new(w, h);
        let mut out = std::io::Cursor::new(Vec::new());
        img.write_to(&mut out, image::ImageFormat::Png).unwrap();
        out.into_inner()
    }

    #[test]
    fn a_normal_picture_decodes_and_an_oversized_one_is_refused() {
        let ok = decode_limited(&png(600, 900)).unwrap();
        assert_eq!((ok.width(), ok.height()), (600, 900));
        // Tiny file, huge claimed size: refused before the pixels are allocated.
        let wide = png(MAX_DIMENSION + 1, 1);
        assert!(wide.len() < 100_000);
        assert!(decode_limited(&wide).is_err());
        assert!(decode_limited(b"not a picture").is_err());
    }
}
