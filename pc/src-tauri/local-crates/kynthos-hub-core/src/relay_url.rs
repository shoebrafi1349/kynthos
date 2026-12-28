//! The hub's public away address. A device sends its token there, so only a Tailscale name is
//! accepted: `https://<labels>.ts.net` with an optional port, nothing else (no login, path or query).

const MAX_LEN: usize = 200;
const SUFFIX: &str = ".ts.net";

/// The host and port of a clean relay address; `None` when it is not one. Lower case, no trailing
/// slash. The port is 1 to 65535, or 443 when none is given.
pub fn parse(text: &str) -> Option<(String, u16)> {
    let lower = text.trim().to_ascii_lowercase();
    let url = lower.trim_end_matches('/');
    let rest = url.strip_prefix("https://")?;
    if url.len() > MAX_LEN {
        return None;
    }
    let (host, port) = match rest.split_once(':') {
        Some((host, port)) => {
            let digits = !port.is_empty() && port.bytes().all(|b| b.is_ascii_digit());
            let port = port
                .parse::<u32>()
                .ok()
                .filter(|p| digits && (1..=65535).contains(p))?;
            (host, port as u16)
        }
        None => (rest, 443),
    };
    let name = host.strip_suffix(SUFFIX)?;
    let label_ok = |l: &str| {
        !l.is_empty()
            && l.len() <= 63
            && !l.starts_with('-')
            && !l.ends_with('-')
            && l.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-')
    };
    (!name.is_empty() && name.split('.').all(label_ok)).then(|| (host.to_string(), port))
}

/// The address as `https://host[:port]`, or `None`.
pub fn clean(text: &str) -> Option<String> {
    let lower = text.trim().to_ascii_lowercase();
    let url = lower.trim_end_matches('/').to_string();
    parse(&url).map(|_| url)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_tailscale_names_with_a_sane_port_are_accepted() {
        assert_eq!(
            clean(" HTTPS://Kynthos-Hub.Tail1234.ts.net/ ").as_deref(),
            Some("https://kynthos-hub.tail1234.ts.net")
        );
        assert_eq!(
            parse("https://h.ts.net:8443"),
            Some(("h.ts.net".into(), 8443))
        );
        assert_eq!(parse("https://h.ts.net"), Some(("h.ts.net".into(), 443)));
        for bad in [
            "",
            "http://h.ts.net",
            "https://",
            "https://ts.net",
            "https://.ts.net",
            "https://evil.com",
            "https://evil.com.ts.net.evil.com",
            "https://h.ts.net.evil.com",
            "https://h.ts.net/path",
            "https://h.ts.net?x=1",
            "https://user@h.ts.net",
            "https://h.ts.net:",
            "https://h.ts.net:0",
            "https://h.ts.net:65536",
            "https://h.ts.net:80a",
            "https://h.ts.net:1:2",
            "https://a:b",
            "https://-h.ts.net",
            "https://h..ts.net",
            "https://h_x.ts.net",
            "https://192.168.1.1",
        ] {
            assert_eq!(clean(bad), None, "{bad}");
            assert_eq!(parse(bad), None, "{bad}");
        }
    }
}
