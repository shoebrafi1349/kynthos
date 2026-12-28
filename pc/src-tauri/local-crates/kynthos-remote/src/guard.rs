//! Host and Origin checks for every listener (security review item H3).
//!
//! A web page in the person's browser can reach `127.0.0.1` and, with DNS rebinding, make its own
//! name point there. Phones and TVs talk to this PC by address and never send an `Origin` header,
//! so a request with an `Origin`, or with a `Host` that is not an address or one of this PC's own
//! names, is not from them and is refused.

use axum::{
    extract::Request,
    http::{StatusCode, header},
    middleware::Next,
    response::{IntoResponse, Response},
};
use std::net::IpAddr;
use std::sync::OnceLock;

/// The host part of a `Host` header: no port, no brackets, lower case, no trailing dot.
fn host_name(raw: &str) -> String {
    let raw = raw.trim();
    let name = if let Some(rest) = raw.strip_prefix('[') {
        rest.split(']').next().unwrap_or("")
    } else {
        match raw.rsplit_once(':') {
            Some((head, port)) if port.bytes().all(|b| b.is_ascii_digit()) => head,
            _ => raw,
        }
    };
    name.trim_end_matches('.').to_ascii_lowercase()
}

/// Whether `host` (a `Host` header value) names this PC: an IP address, `localhost`, a Tailscale
/// name (`*.ts.net`), or this PC's own name with or without `.local`. `own` is lower case.
pub fn host_is_ours(host: &str, own: &str) -> bool {
    let name = host_name(host);
    if name.is_empty() {
        return false;
    }
    if name.parse::<IpAddr>().is_ok() || name == "localhost" || name.ends_with(".ts.net") {
        return true;
    }
    !own.is_empty() && (name == own || name == format!("{own}.local"))
}

fn own_name() -> &'static str {
    static OWN: OnceLock<String> = OnceLock::new();
    OWN.get_or_init(|| {
        std::env::var("COMPUTERNAME")
            .unwrap_or_default()
            .to_ascii_lowercase()
    })
}

/// The decision for one request's headers: `Err(reason)` to refuse it.
pub fn check_headers(headers: &axum::http::HeaderMap, own: &str) -> Result<(), &'static str> {
    if headers.contains_key(header::ORIGIN) {
        return Err("Requests from web pages are not accepted");
    }
    // HTTP/1.1 always has a Host; a missing one is an old tool, not a browser.
    if let Some(host) = headers.get(header::HOST) {
        let ok = host.to_str().is_ok_and(|h| host_is_ours(h, own));
        if !ok {
            return Err("Unknown host name");
        }
    }
    Ok(())
}

/// Middleware: refuses a request from a web page or with a foreign `Host`.
pub async fn host_and_origin(req: Request, next: Next) -> Response {
    match check_headers(req.headers(), own_name()) {
        Ok(()) => next.run(req).await,
        Err(why) => (StatusCode::FORBIDDEN, why).into_response(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::http::HeaderMap;

    fn headers(pairs: &[(&str, &str)]) -> HeaderMap {
        let mut h = HeaderMap::new();
        for (k, v) in pairs {
            h.insert(
                axum::http::HeaderName::from_bytes(k.as_bytes()).unwrap(),
                v.parse().unwrap(),
            );
        }
        h
    }

    #[test]
    fn addresses_and_own_names_pass() {
        for host in [
            "127.0.0.1:47110",
            "192.168.1.102:47110",
            "100.64.0.21",
            "[::1]:47110",
            "localhost:47110",
            "pc.tail1234.ts.net:47110",
            "MY-PC",
            "my-pc.local:47110",
        ] {
            assert!(host_is_ours(host, "my-pc"), "{host}");
        }
    }

    #[test]
    fn a_rebinding_name_is_refused() {
        for host in [
            "evil.example:47110",
            "127.0.0.1.evil.example",
            "",
            "my-pc.evil.com",
        ] {
            assert!(!host_is_ours(host, "my-pc"), "{host}");
        }
        // Without a known PC name only addresses and fixed names pass.
        assert!(!host_is_ours("my-pc", ""));
    }

    #[test]
    fn a_browser_request_with_an_origin_is_refused_even_with_a_good_host() {
        let h = headers(&[
            ("host", "127.0.0.1:47110"),
            ("origin", "https://evil.example"),
        ]);
        assert!(check_headers(&h, "my-pc").is_err());
        let null = headers(&[("host", "127.0.0.1:47110"), ("origin", "null")]);
        assert!(check_headers(&null, "my-pc").is_err());
    }

    #[test]
    fn a_phone_request_passes() {
        let h = headers(&[
            ("host", "192.168.1.102:47110"),
            ("authorization", "Bearer x"),
        ]);
        assert!(check_headers(&h, "my-pc").is_ok());
        assert!(check_headers(&HeaderMap::new(), "my-pc").is_ok());
    }

    #[tokio::test]
    async fn the_middleware_stops_a_web_page_before_the_route_runs() {
        use axum::{Router, middleware, routing::get};
        use tower::ServiceExt;
        let app = Router::new()
            .route("/api/v1/hello", get(|| async { "hi" }))
            .layer(middleware::from_fn(host_and_origin));
        let call = |host: &'static str, origin: Option<&'static str>| {
            let mut req = axum::http::Request::builder()
                .uri("/api/v1/hello")
                .header("host", host);
            if let Some(o) = origin {
                req = req.header("origin", o);
            }
            app.clone()
                .oneshot(req.body(axum::body::Body::empty()).unwrap())
        };
        assert_eq!(call("127.0.0.1:47110", None).await.unwrap().status(), 200);
        assert_eq!(
            call("192.168.1.101:47110", None).await.unwrap().status(),
            200
        );
        assert_eq!(
            call("rebind.example:47110", None).await.unwrap().status(),
            403
        );
        let page = call("127.0.0.1:47110", Some("http://evil.example")).await;
        assert_eq!(page.unwrap().status(), 403);
    }

    #[test]
    fn a_bad_host_is_refused() {
        let h = headers(&[("host", "evil.example")]);
        assert!(check_headers(&h, "my-pc").is_err());
    }
}
