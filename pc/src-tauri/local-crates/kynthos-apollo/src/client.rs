//! Apollo's local web API (`https://localhost:47990`), session-cookie auth.
//!
//! Apollo keeps a single login session: logging in here signs the browser
//! web UI out, so the cookie is reused until Apollo rejects it. Works with
//! both Apollo and Vibepollo.

use crate::error::ApolloError;
use reqwest::{Method, StatusCode};
use serde::Deserialize;
use serde_json::{Value, json};
use tokio::sync::Mutex;
use tracing::info;

pub const APOLLO_BASE_URL: &str = "https://localhost:47990";

pub const TOKEN_SCOPES: &[(&str, &[&str])] = &[
    ("^/api/apps$", &["GET", "POST"]),
    ("^/api/apps/launch$", &["POST"]),
    ("^/api/apps/close$", &["POST"]),
    ("^/api/apps/delete$", &["POST"]),
    ("^/api/clients/list$", &["GET"]),
    ("^/api/clients/unpair$", &["POST"]),
    ("^/api/covers/upload$", &["POST"]),
    ("^/api/session/status$", &["GET"]),
];

/// Read-only scope: what status, history and stats need, nothing that changes the host.
/// Tokens made before `/api/session/status` was listed are refused on it (HTTP 403); see
/// `is_scope_refusal`.
pub const READ_TOKEN_SCOPES: &[(&str, &[&str])] = &[
    ("^/api/apps$", &["GET"]),
    ("^/api/clients/list$", &["GET"]),
    ("^/api/session/status$", &["GET"]),
];

/// Whether the read-only token covers this request.
pub fn read_token_covers(method: &Method, path: &str) -> bool {
    method == Method::GET
        && READ_TOKEN_SCOPES
            .iter()
            .any(|(scope, _)| *scope == format!("^{path}$"))
}

pub fn token_scopes_body() -> Value {
    scopes_body(TOKEN_SCOPES)
}

pub fn read_token_scopes_body() -> Value {
    scopes_body(READ_TOKEN_SCOPES)
}

fn scopes_body(table: &[(&str, &[&str])]) -> Value {
    let scopes: Vec<Value> = table
        .iter()
        .map(|(path, methods)| {
            json!({
                "path": path,
                "methods": methods,
            })
        })
        .collect();
    json!({ "scopes": scopes })
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct AppsResponse {
    #[serde(default)]
    pub apps: Vec<Value>,
    #[serde(default)]
    pub host_uuid: String,
    #[serde(default)]
    pub host_name: String,
    #[serde(default)]
    pub current_app: String,
}

pub struct ApolloClient {
    base: String,
    http: reqwest::Client,
    username: String,
    password: String,
    token: Option<String>,
    /// Read-only token for status, history and stats, so they need no web session.
    read_token: Option<String>,
    cookie: Mutex<Option<String>>,
    login_route: Mutex<Option<&'static str>>,
}

impl ApolloClient {
    pub fn new(username: String, password: String) -> Result<Self, ApolloError> {
        Self::with_options(APOLLO_BASE_URL.into(), username, password, None)
    }

    pub fn with_options(
        base: String,
        username: String,
        password: String,
        token: Option<String>,
    ) -> Result<Self, ApolloError> {
        // Apollo serves a self-signed certificate and this client only talks to localhost, so
        // the first certificate it sees is pinned and any other one is refused afterwards.
        let tls = crate::host_pin::pinned_tls_config()
            .map_err(|e| ApolloError::Other(format!("TLS setup failed: {e}")))?;
        let http = reqwest::Client::builder()
            .use_preconfigured_tls(tls)
            .build()?;
        Ok(Self {
            base,
            http,
            username,
            password,
            token,
            read_token: None,
            cookie: Mutex::new(None),
            login_route: Mutex::new(None),
        })
    }

    /// Uses a read-only token for the GET calls it covers (see `read_token_covers`).
    pub fn with_read_token(mut self, token: Option<String>) -> Self {
        self.read_token = token;
        self
    }

    async fn login(&self) -> Result<String, ApolloError> {
        let routes = {
            let pref = *self.login_route.lock().await;
            if pref == Some("/api/login") {
                vec!["/api/login", "/api/auth/login"]
            } else {
                vec!["/api/auth/login", "/api/login"]
            }
        };

        for route in routes {
            let body = if route == "/api/auth/login" {
                json!({ "username": self.username, "password": self.password, "remember_me": true })
            } else {
                json!({ "username": self.username, "password": self.password })
            };

            let resp = self
                .http
                .post(format!("{}{}", self.base, route))
                .json(&body)
                .send()
                .await?;

            let status = resp.status();
            if (status == StatusCode::NOT_FOUND || status == StatusCode::METHOD_NOT_ALLOWED)
                && route == "/api/auth/login"
            {
                continue;
            }
            if !status.is_success() {
                return Err(ApolloError::Auth(status.as_u16()));
            }

            let cookie = resp
                .headers()
                .get_all(reqwest::header::SET_COOKIE)
                .iter()
                .filter_map(|v| v.to_str().ok())
                .find_map(|v| {
                    v.split(';').next().filter(|kv| {
                        kv.starts_with("auth=") || kv.starts_with("__Host-apollo_session=")
                    })
                })
                .map(str::to_string)
                .ok_or(ApolloError::Auth(0))?;

            info!("Logged in to Apollo using {route}");
            *self.login_route.lock().await = Some(if route == "/api/login" {
                "/api/login"
            } else {
                "/api/auth/login"
            });
            *self.cookie.lock().await = Some(cookie.clone());
            return Ok(cookie);
        }
        Err(ApolloError::Auth(0))
    }

    async fn cookie(&self, fresh: bool) -> Result<String, ApolloError> {
        if !fresh && let Some(c) = self.cookie.lock().await.clone() {
            return Ok(c);
        }
        self.login().await
    }

    pub async fn create_token(&self) -> Result<String, ApolloError> {
        self.create_token_with(&token_scopes_body()).await
    }

    /// A token that can only read (apps and clients lists).
    pub async fn create_read_token(&self) -> Result<String, ApolloError> {
        self.create_token_with(&read_token_scopes_body()).await
    }

    async fn create_token_with(&self, scopes: &Value) -> Result<String, ApolloError> {
        let cookie = self.cookie(false).await?;
        let resp = self
            .http
            .post(format!("{}/api/token", self.base))
            .header(reqwest::header::COOKIE, cookie)
            .json(scopes)
            .send()
            .await?;

        let status = resp.status();
        let text = resp.text().await?;

        if !status.is_success() {
            return Err(ApolloError::Http(status.as_u16(), text));
        }

        let v: Value = serde_json::from_str(&text).unwrap_or(Value::Null);
        if let Some(err) = v.get("error").and_then(Value::as_str) {
            return Err(ApolloError::Other(format!(
                "Token creation failed: {}",
                err
            )));
        }

        v.get("token")
            .and_then(Value::as_str)
            .map(str::to_string)
            .ok_or_else(|| ApolloError::Other("Token creation returned no token".into()))
    }

    /// Sends a request, logging in again once if the session expired.
    async fn call(
        &self,
        method: Method,
        path: &str,
        body: Option<&Value>,
    ) -> Result<Value, ApolloError> {
        if let Some(token) = &self.read_token
            && read_token_covers(&method, path)
        {
            let resp = self
                .http
                .request(method.clone(), format!("{}{}", self.base, path))
                .header(reqwest::header::AUTHORIZATION, format!("Bearer {token}"))
                .send()
                .await?;
            if resp.status().is_success() {
                let text = resp.text().await?;
                return Ok(serde_json::from_str(&text).unwrap_or(Value::Null));
            }
            // Rejected (revoked or expired): fall through to the usual login.
        }
        for fresh in [false, true] {
            let mut req = self
                .http
                .request(method.clone(), format!("{}{}", self.base, path));

            let has_cookie = self.cookie.lock().await.is_some();
            let use_token = self.token.is_some() && (!has_cookie && !fresh);

            if use_token {
                req = req.header(
                    reqwest::header::AUTHORIZATION,
                    format!("Bearer {}", self.token.as_ref().unwrap()),
                );
            } else {
                if self.token.is_some() && (self.username.is_empty() || self.password.is_empty()) {
                    return Err(ApolloError::Auth(401));
                }
                let cookie = self.cookie(fresh).await?;
                req = req.header(reqwest::header::COOKIE, cookie);
            }

            if let Some(b) = body {
                req = req.json(b);
            }

            let resp = req.send().await?;
            let status = resp.status();

            if status == StatusCode::UNAUTHORIZED && !fresh {
                continue;
            }

            let text = resp.text().await?;
            if !status.is_success() {
                return Err(ApolloError::Http(status.as_u16(), text));
            }
            return Ok(serde_json::from_str(&text).unwrap_or(Value::Null));
        }
        Err(ApolloError::Auth(StatusCode::UNAUTHORIZED.as_u16()))
    }

    pub async fn apps(&self) -> Result<AppsResponse, ApolloError> {
        let v = self.call(Method::GET, "/api/apps", None).await?;
        Ok(serde_json::from_value(v)?)
    }

    /// Creates (empty `uuid`) or updates (existing `uuid`) an app.
    pub async fn save_app(&self, app: &Value) -> Result<(), ApolloError> {
        self.call(Method::POST, "/api/apps", Some(app)).await?;
        Ok(())
    }

    /// Creates an app and returns the uuid Apollo assigned to it.
    pub async fn create_app(&self, app: &Value) -> Result<String, ApolloError> {
        let before: Vec<String> = self
            .apps()
            .await?
            .apps
            .iter()
            .filter_map(app_uuid)
            .collect();
        let mut new_app = app.clone();
        if let Some(obj) = new_app.as_object_mut() {
            obj.insert("uuid".into(), json!(""));
        }
        self.save_app(&new_app).await?;
        let name = app.get("name").and_then(Value::as_str).unwrap_or_default();
        self.apps()
            .await?
            .apps
            .iter()
            // The host may tidy the name it stores; compare without outer spaces.
            .filter(|a| a.get("name").and_then(Value::as_str).map(str::trim) == Some(name.trim()))
            .filter_map(app_uuid)
            .find(|u| !before.contains(u))
            .ok_or_else(|| ApolloError::NotFound(name.to_string()))
    }

    pub async fn delete_app(&self, uuid: &str) -> Result<(), ApolloError> {
        self.call(
            Method::POST,
            "/api/apps/delete",
            Some(&json!({ "uuid": uuid })),
        )
        .await?;
        Ok(())
    }

    /// Stores a PNG in Apollo's covers folder; returns the path Apollo saved it to.
    pub async fn upload_cover(&self, key: &str, png: &[u8]) -> Result<String, ApolloError> {
        use base64::Engine;
        let data = base64::engine::general_purpose::STANDARD.encode(png);
        let v = self
            .call(
                Method::POST,
                "/api/covers/upload",
                Some(&json!({ "key": key, "data": data })),
            )
            .await?;
        v.get("path")
            .and_then(Value::as_str)
            .map(str::to_string)
            .ok_or_else(|| ApolloError::Http(200, "cover upload returned no path".into()))
    }

    /// Paired clients, as the host reports them.
    pub async fn clients(&self) -> Result<Value, ApolloError> {
        self.call(Method::GET, "/api/clients/list", None).await
    }

    /// Names of the clients streaming right now.
    pub async fn connected_clients(&self) -> Result<Vec<String>, ApolloError> {
        Ok(connected_names(&self.clients().await?))
    }

    /// Starts an app on this PC with no client connected, the way the Launch
    /// button in Apollo's web UI does (`POST /api/apps/launch`). Apollo answers
    /// `{ "status": false, "error": ... }` when it cannot.
    pub async fn launch_app(&self, uuid: &str) -> Result<(), ApolloError> {
        let v = self
            .call(
                Method::POST,
                "/api/apps/launch",
                Some(&json!({ "uuid": uuid })),
            )
            .await?;
        if v.get("status").and_then(Value::as_bool) == Some(false) {
            let why = v
                .get("error")
                .and_then(Value::as_str)
                .unwrap_or("The host could not launch it");
            return Err(ApolloError::Other(why.to_string()));
        }
        Ok(())
    }

    /// Ends the running app's session (Apollo's "close app").
    pub async fn close_app(&self) -> Result<(), ApolloError> {
        self.call(Method::POST, "/api/apps/close", Some(&json!({})))
            .await?;
        Ok(())
    }

    /// Updates one paired client's settings (`POST /api/clients/update`).
    pub async fn update_client(&self, update: &Value) -> Result<(), ApolloError> {
        self.call(Method::POST, "/api/clients/update", Some(update))
            .await?;
        Ok(())
    }

    pub async fn unpair(&self, client_uuid: &str) -> Result<(), ApolloError> {
        self.call(
            Method::POST,
            "/api/clients/unpair",
            Some(&json!({ "uuid": client_uuid })),
        )
        .await?;
        Ok(())
    }

    /// Ends one client's stream; every other stream goes on. A client that is not streaming is fine.
    pub async fn disconnect(&self, client_uuid: &str) -> Result<(), ApolloError> {
        self.call(
            Method::POST,
            "/api/clients/disconnect",
            Some(&json!({ "uuid": client_uuid })),
        )
        .await?;
        Ok(())
    }

    /// Ends the stream of the clients called exactly `name` and removes them; returns how many. The
    /// running game is closed only while no other device is connected. An error before a client is
    /// removed leaves it listed, so the caller can try again.
    pub async fn end_client(&self, name: &str) -> Result<usize, ApolloError> {
        let plan = end_plan(&self.clients().await?, name);
        if plan.close_game {
            self.close_app().await?;
        }
        for uuid in &plan.uuids {
            match self.disconnect(uuid).await {
                // A host without this call answers 4xx; removing the client is then all there is.
                Err(ApolloError::Http(status, _)) if (400..500).contains(&status) => {
                    tracing::warn!("the host could not end one stream (HTTP {status})");
                }
                other => other?,
            }
            self.unpair(uuid).await?;
        }
        Ok(plan.uuids.len())
    }

    /// Signs in with the stored login now (fresh session). Used to prove a login works.
    pub async fn sign_in(&self) -> Result<(), ApolloError> {
        self.cookie(true).await.map(|_| ())
    }

    /// `GET /api/auth/status`, public: whether the host has a login yet.
    /// A fresh install answers `credentials_configured: false`.
    pub async fn auth_status(&self) -> Result<AuthStatus, ApolloError> {
        let resp = self
            .http
            .get(format!("{}/api/auth/status", self.base))
            .send()
            .await?;
        let status = resp.status();
        let text = resp.text().await?;
        if !status.is_success() {
            return Err(ApolloError::Http(status.as_u16(), text));
        }
        Ok(serde_json::from_str(&text)?)
    }

    /// Creates the host's very first username and password (`POST /api/password`).
    /// Works only while the host has no login; afterwards the host refuses it.
    /// Sends no cookie and no `Origin`, so the host's CSRF check does not apply.
    /// The password never appears in an error value or a log line.
    pub async fn create_first_login(
        &self,
        username: &str,
        password: &str,
    ) -> Result<(), ApolloError> {
        let body = json!({
            "currentUsername": username,
            "currentPassword": password,
            "newUsername": username,
            "newPassword": password,
            "confirmNewPassword": password,
        });
        let resp = self
            .http
            .post(format!("{}/api/password", self.base))
            .json(&body)
            .send()
            .await?;
        let status = resp.status();
        let text = resp.text().await?;
        if !status.is_success() {
            return Err(ApolloError::Http(
                status.as_u16(),
                text.replace(password, "[hidden]"),
            ));
        }
        let v: Value = serde_json::from_str(&text).unwrap_or(Value::Null);
        if v.get("status").and_then(Value::as_bool) == Some(false) {
            let why = v
                .get("error")
                .and_then(Value::as_str)
                .unwrap_or("The host refused the new login");
            return Err(ApolloError::Other(why.replace(password, "[hidden]")));
        }
        Ok(())
    }

    /// One-time pairing code (`POST /api/otp`): the device passes it with its
    /// passphrase when it pairs, so nobody has to type a PIN on the PC.
    pub async fn create_otp(
        &self,
        passphrase: &str,
        device_name: &str,
    ) -> Result<OtpResponse, ApolloError> {
        if passphrase.chars().count() < 4 {
            return Err(ApolloError::Other(
                "The pairing passphrase must be at least 4 characters".into(),
            ));
        }
        let v = self
            .call(
                Method::POST,
                "/api/otp",
                Some(&json!({ "passphrase": passphrase, "deviceName": device_name })),
            )
            .await?;
        if v.get("status").and_then(Value::as_bool) == Some(false) {
            let why = v
                .get("error")
                .or_else(|| v.get("message"))
                .and_then(Value::as_str)
                .unwrap_or("The host could not create a pairing code");
            return Err(ApolloError::Other(why.to_string()));
        }
        Ok(serde_json::from_value(v)?)
    }

    /// Hands the host the PIN a device is showing (`POST /api/pin`). Returns
    /// false when no pairing request was waiting for it.
    pub async fn submit_pin(&self, pin: &str, name: &str) -> Result<bool, ApolloError> {
        if pin.is_empty() || !pin.chars().all(|c| c.is_ascii_digit()) {
            return Err(ApolloError::Other("The PIN must be digits only".into()));
        }
        let v = self
            .call(
                Method::POST,
                "/api/pin",
                Some(&json!({ "pin": pin, "name": name })),
            )
            .await?;
        Ok(v.get("status").and_then(Value::as_bool).unwrap_or(false))
    }

    /// The host's whole configuration (`GET /api/config`).
    pub async fn config(&self) -> Result<Value, ApolloError> {
        self.call(Method::GET, "/api/config", None).await
    }

    /// Writes the host configuration (`POST /api/config`). The host rewrites its
    /// file from what it receives, so callers send the full config, changed.
    pub async fn set_config(&self, config: &Value) -> Result<(), ApolloError> {
        self.call(Method::POST, "/api/config", Some(config)).await?;
        Ok(())
    }

    /// Changes only the given keys (`PATCH /api/config`), leaving the rest as it is.
    pub async fn patch_config(&self, changes: &Value) -> Result<(), ApolloError> {
        self.call(Method::PATCH, "/api/config", Some(changes))
            .await?;
        Ok(())
    }

    /// What the host runs and whether it is paused (`GET /api/session/status`).
    pub async fn session_status(&self) -> Result<SessionStatus, ApolloError> {
        let v = self.call(Method::GET, "/api/session/status", None).await?;
        Ok(serde_json::from_value(v)?)
    }

    /// Host facts, including `encoder_status` (`GET /api/metadata`).
    pub async fn metadata(&self) -> Result<Value, ApolloError> {
        self.call(Method::GET, "/api/metadata", None).await
    }
}

/// `GET /api/session/status`; every field is optional on the wire.
#[derive(Debug, Clone, Default, PartialEq, Eq, Deserialize)]
pub struct SessionStatus {
    #[serde(default, rename = "activeSessions")]
    pub active_sessions: u64,
    #[serde(default, rename = "appName")]
    pub app_name: String,
    #[serde(default, rename = "appRunning")]
    pub app_running: bool,
    #[serde(default)]
    pub paused: bool,
}

/// True when the host refused the token (401/403), e.g. one made before the scope list
/// gained the status route. The caller treats that as "unknown", not as a failure.
pub fn is_scope_refusal(err: &ApolloError) -> bool {
    matches!(
        err,
        ApolloError::Auth(401 | 403) | ApolloError::Http(401 | 403, _)
    )
}

/// `GET /api/auth/status`.
#[derive(Debug, Clone, Default, Deserialize)]
pub struct AuthStatus {
    #[serde(default)]
    pub credentials_configured: bool,
    #[serde(default)]
    pub authenticated: bool,
    #[serde(default)]
    pub login_required: bool,
}

/// `POST /api/otp` answer. `otp` is the code the device presents.
#[derive(Debug, Clone, Deserialize)]
pub struct OtpResponse {
    pub otp: String,
    #[serde(default)]
    pub ip: Option<String>,
    #[serde(default)]
    pub name: Option<String>,
    #[serde(default)]
    pub message: Option<String>,
}

/// Connected client names from `/api/clients/list` (`named_certs[].connected`).
pub fn connected_names(list: &Value) -> Vec<String> {
    list.get("named_certs")
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
        .filter(|c| c.get("connected").and_then(Value::as_bool) == Some(true))
        .filter_map(|c| c.get("name").and_then(Value::as_str).map(str::to_string))
        .collect()
}

#[derive(Debug, PartialEq, Eq)]
struct EndPlan {
    uuids: Vec<String>,
    /// Only clients of that name are streaming, so the running game is theirs.
    close_game: bool,
}

fn end_plan(list: &Value, name: &str) -> EndPlan {
    let uuids = list
        .get("named_certs")
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
        .filter(|c| c.get("name").and_then(Value::as_str) == Some(name))
        .filter_map(|c| c.get("uuid").and_then(Value::as_str).map(str::to_string))
        .collect();
    let on = connected_names(list);
    EndPlan {
        uuids,
        close_game: !on.is_empty() && on.iter().all(|n| n == name),
    }
}

pub fn app_uuid(app: &Value) -> Option<String> {
    app.get("uuid")
        .and_then(Value::as_str)
        .filter(|u| !u.is_empty())
        .map(str::to_string)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::error::ApolloError;
    use std::sync::Arc;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::TcpListener;

    #[derive(Debug, Clone)]
    struct Recorded {
        method: String,
        path: String,
        headers: Vec<(String, String)>,
        body: String,
    }

    async fn spawn_server<F>(handler: F) -> (String, Arc<std::sync::Mutex<Vec<Recorded>>>)
    where
        F: Fn(&Recorded, usize) -> (u16, Vec<(String, String)>, String) + Send + Sync + 'static,
    {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap().to_string();
        let records = Arc::new(std::sync::Mutex::new(Vec::new()));
        let records_clone = records.clone();
        let handler = Arc::new(handler);

        tokio::spawn(async move {
            while let Ok((mut socket, _)) = listener.accept().await {
                let records = records_clone.clone();
                let handler = handler.clone();
                tokio::spawn(async move {
                    let mut buf = [0; 8192];
                    let mut req_data = Vec::new();
                    loop {
                        let n = socket.read(&mut buf).await.unwrap_or(0);
                        if n == 0 {
                            break;
                        }
                        req_data.extend_from_slice(&buf[..n]);

                        if let Some(pos) = req_data.windows(4).position(|w| w == b"\r\n\r\n") {
                            let header_str = String::from_utf8_lossy(&req_data[..pos]).to_string();
                            let mut lines = header_str.lines();
                            let first = lines.next().unwrap_or("");
                            let mut parts = first.split_whitespace();
                            let method = parts.next().unwrap_or("").to_string();
                            let path = parts.next().unwrap_or("").to_string();

                            let mut headers = Vec::new();
                            let mut content_length = 0;
                            for line in lines {
                                if let Some((k, v)) = line.split_once(':') {
                                    let k = k.trim().to_lowercase();
                                    let v = v.trim().to_string();
                                    if k == "content-length" {
                                        content_length = v.parse().unwrap_or(0);
                                    }
                                    headers.push((k, v));
                                }
                            }

                            let body_start = pos + 4;
                            if req_data.len() >= body_start + content_length {
                                let body = String::from_utf8_lossy(
                                    &req_data[body_start..body_start + content_length],
                                )
                                .to_string();
                                let rec = Recorded {
                                    method,
                                    path,
                                    headers,
                                    body,
                                };

                                let nth = {
                                    let mut r = records.lock().unwrap();
                                    r.push(rec.clone());
                                    r.len() - 1
                                };

                                let (status, mut res_headers, res_body) = handler(&rec, nth);
                                let mut res = format!("HTTP/1.1 {status} OK\r\n");
                                res_headers.push((
                                    "Content-Length".to_string(),
                                    res_body.len().to_string(),
                                ));
                                res_headers.push(("Connection".to_string(), "close".to_string()));
                                for (k, v) in res_headers {
                                    res.push_str(&format!("{k}: {v}\r\n"));
                                }
                                res.push_str("\r\n");
                                res.push_str(&res_body);
                                let _ = socket.write_all(res.as_bytes()).await;
                                break;
                            }
                        }
                    }
                });
            }
        });
        (addr, records)
    }

    fn get_header<'a>(req: &'a Recorded, name: &str) -> Option<&'a str> {
        req.headers
            .iter()
            .find(|(k, _)| k == name)
            .map(|(_, v)| v.as_str())
    }

    fn two_clients(guest_on: bool, owner_on: bool) -> String {
        json!({ "named_certs": [
            { "name": "Sam (guest a1b2c3)", "uuid": "g", "connected": guest_on },
            { "name": "Sam", "uuid": "o", "connected": owner_on },
        ]})
        .to_string()
    }

    /// The calls `end_client` makes after reading the list, as "path body".
    async fn end_calls(list: String, disconnect: u16) -> (Result<usize, ApolloError>, Vec<String>) {
        let (addr, records) = spawn_server(move |req, _| match req.path.as_str() {
            "/api/auth/login" => {
                let cookie = "__Host-apollo_session=abc; Path=/; Secure";
                (
                    200,
                    vec![("Set-Cookie".into(), cookie.into())],
                    String::new(),
                )
            }
            "/api/clients/list" => (200, vec![], list.clone()),
            "/api/clients/disconnect" => (disconnect, vec![], "{}".into()),
            _ => (200, vec![], "{}".into()),
        })
        .await;
        let client =
            ApolloClient::with_options(format!("http://{addr}"), "u".into(), "p".into(), None)
                .unwrap();
        let out = client.end_client("Sam (guest a1b2c3)").await;
        let calls = records.lock().unwrap();
        let changes = calls.iter().filter(|r| {
            r.method == "POST" && !r.path.starts_with("/api/auth") && r.path != "/api/login"
        });
        (
            out,
            changes.map(|r| format!("{} {}", r.path, r.body)).collect(),
        )
    }

    #[tokio::test]
    async fn ending_a_guest_never_touches_another_stream() {
        let ends = r#"/api/clients/disconnect {"uuid":"g"}"#.to_string();
        let gone = r#"/api/clients/unpair {"uuid":"g"}"#.to_string();
        let close = "/api/apps/close {}".to_string();
        let (out, calls) = end_calls(two_clients(true, false), 200).await;
        assert_eq!(out.unwrap(), 1);
        assert_eq!(calls, [close, ends.clone(), gone.clone()]);
        // The owner is on too, or alone: the game stays.
        for guest_on in [true, false] {
            let (out, calls) = end_calls(two_clients(guest_on, true), 200).await;
            assert_eq!(out.unwrap(), 1);
            assert_eq!(calls, [ends.clone(), gone.clone()]);
        }
    }

    #[tokio::test]
    async fn a_stream_that_could_not_be_ended_keeps_the_client_for_another_try() {
        let (out, calls) = end_calls(two_clients(true, true), 500).await;
        assert!(out.is_err());
        assert!(!calls.iter().any(|c| c.contains("unpair")));
        // A host that does not know the call: the client still goes.
        let (out, calls) = end_calls(two_clients(true, true), 404).await;
        assert!(out.is_ok() && calls.iter().any(|c| c.contains("unpair")));
    }

    #[tokio::test]
    async fn vibepollo_login_uses_auth_login_and_replays_the_session_cookie() {
        let (addr, records) =
            spawn_server(|req, _| match (req.method.as_str(), req.path.as_str()) {
                ("POST", "/api/auth/login") => (
                    200,
                    vec![(
                        "Set-Cookie".into(),
                        "__Host-apollo_session=abc; Path=/; Secure".into(),
                    )],
                    "".into(),
                ),
                ("GET", "/api/apps") => (200, vec![], r#"{"apps":[]}"#.into()),
                _ => (404, vec![], "".into()),
            })
            .await;

        let client =
            ApolloClient::with_options(format!("http://{addr}"), "u".into(), "p".into(), None)
                .unwrap();
        client.apps().await.unwrap();

        let recs = records.lock().unwrap();
        assert_eq!(recs.len(), 2);
        assert_eq!(recs[0].path, "/api/auth/login");

        let body: serde_json::Value = serde_json::from_str(&recs[0].body).unwrap();
        assert_eq!(body["username"], "u");
        assert_eq!(body["password"], "p");
        assert_eq!(body["remember_me"], true);

        assert_eq!(recs[1].path, "/api/apps");
        assert_eq!(
            get_header(&recs[1], "cookie"),
            Some("__Host-apollo_session=abc")
        );
        assert!(!recs.iter().any(|r| r.path == "/api/login"));
    }

    #[tokio::test]
    async fn apollo_falls_back_to_api_login_when_auth_login_is_404() {
        let (addr, records) = spawn_server(|req, nth| {
            if req.path == "/api/auth/login" {
                return (404, vec![], "".into());
            }
            if req.path == "/api/login" {
                return (
                    200,
                    vec![("Set-Cookie".into(), "auth=xyz".into())],
                    "".into(),
                );
            }
            if req.path == "/api/apps" {
                if nth == 3 {
                    return (401, vec![], "".into());
                }
                return (200, vec![], r#"{"apps":[]}"#.into());
            }
            (404, vec![], "".into())
        })
        .await;

        let client =
            ApolloClient::with_options(format!("http://{addr}"), "u".into(), "p".into(), None)
                .unwrap();
        client.apps().await.unwrap();
        client.apps().await.unwrap();

        let recs = records.lock().unwrap();
        assert_eq!(recs.len(), 6);
        assert_eq!(recs[0].path, "/api/auth/login");
        assert_eq!(recs[1].path, "/api/login");
        let body: serde_json::Value = serde_json::from_str(&recs[1].body).unwrap();
        assert!(body.get("remember_me").is_none());
        assert_eq!(recs[2].path, "/api/apps");
        assert_eq!(get_header(&recs[2], "cookie"), Some("auth=xyz"));

        assert_eq!(recs[3].path, "/api/apps");
        assert_eq!(recs[4].path, "/api/login");
        assert_eq!(recs[5].path, "/api/apps");
    }

    #[tokio::test]
    async fn a_token_is_sent_as_bearer_and_no_login_happens() {
        let (addr, records) = spawn_server(|_, _| (200, vec![], r#"{"apps":[]}"#.into())).await;
        let client = ApolloClient::with_options(
            format!("http://{addr}"),
            "".into(),
            "".into(),
            Some("tok".into()),
        )
        .unwrap();
        client.apps().await.unwrap();

        let recs = records.lock().unwrap();
        assert_eq!(recs.len(), 1);
        assert_eq!(recs[0].path, "/api/apps");
        assert_eq!(get_header(&recs[0], "authorization"), Some("Bearer tok"));
    }

    #[tokio::test]
    async fn a_rejected_token_falls_back_to_login_once() {
        let (addr, records) = spawn_server(|req, _| {
            if req.path == "/api/auth/login" {
                (
                    200,
                    vec![("Set-Cookie".into(), "auth=ok".into())],
                    "".into(),
                )
            } else if req.path == "/api/apps"
                && get_header(req, "authorization") == Some("Bearer bad")
            {
                (401, vec![], "".into())
            } else {
                (200, vec![], r#"{"apps":[]}"#.into())
            }
        })
        .await;

        let client = ApolloClient::with_options(
            format!("http://{addr}"),
            "u".into(),
            "p".into(),
            Some("bad".into()),
        )
        .unwrap();
        client.apps().await.unwrap();

        let recs = records.lock().unwrap();
        assert_eq!(recs.len(), 3);
        assert_eq!(recs[0].path, "/api/apps");
        assert_eq!(recs[1].path, "/api/auth/login");
        assert_eq!(recs[2].path, "/api/apps");
        assert_eq!(get_header(&recs[2], "cookie"), Some("auth=ok"));
    }

    #[tokio::test]
    async fn a_rejected_token_without_credentials_is_an_auth_error() {
        let (addr, records) = spawn_server(|req, _| {
            if req.path == "/api/apps" {
                (401, vec![], "".into())
            } else {
                (200, vec![], "".into())
            }
        })
        .await;

        let client = ApolloClient::with_options(
            format!("http://{addr}"),
            "".into(),
            "".into(),
            Some("bad".into()),
        )
        .unwrap();
        let err = client.apps().await.unwrap_err();
        assert!(matches!(err, ApolloError::Auth(401)));

        let recs = records.lock().unwrap();
        assert_eq!(recs.len(), 1);
    }

    #[tokio::test]
    async fn an_expired_cookie_session_logs_in_again_once() {
        let (addr, records) = spawn_server(|req, nth| {
            if req.path == "/api/auth/login" {
                (
                    200,
                    vec![("Set-Cookie".into(), format!("auth=c{nth}"))],
                    "".into(),
                )
            } else if req.path == "/api/apps" && nth == 1 {
                (401, vec![], "".into())
            } else {
                (200, vec![], r#"{"apps":[]}"#.into())
            }
        })
        .await;

        let client =
            ApolloClient::with_options(format!("http://{addr}"), "u".into(), "p".into(), None)
                .unwrap();
        client.apps().await.unwrap();

        let recs = records.lock().unwrap();
        assert_eq!(recs.len(), 4);
        assert_eq!(recs[0].path, "/api/auth/login");
        assert_eq!(recs[1].path, "/api/apps");
        assert_eq!(recs[2].path, "/api/auth/login");
        assert_eq!(recs[3].path, "/api/apps");
        assert_eq!(get_header(&recs[3], "cookie"), Some("auth=c2"));
    }

    #[test]
    fn token_scopes_body_lists_the_eight_routes() {
        let expected = serde_json::json!({
            "scopes": [
                { "path": "^/api/apps$", "methods": ["GET", "POST"] },
                { "path": "^/api/apps/launch$", "methods": ["POST"] },
                { "path": "^/api/apps/close$", "methods": ["POST"] },
                { "path": "^/api/apps/delete$", "methods": ["POST"] },
                { "path": "^/api/clients/list$", "methods": ["GET"] },
                { "path": "^/api/clients/unpair$", "methods": ["POST"] },
                { "path": "^/api/covers/upload$", "methods": ["POST"] },
                { "path": "^/api/session/status$", "methods": ["GET"] }
            ]
        });
        assert_eq!(token_scopes_body(), expected);
    }

    #[tokio::test]
    async fn create_token_returns_the_token() {
        let (addr, records) = spawn_server(|req, _| {
            if req.path == "/api/auth/login" {
                (
                    200,
                    vec![("Set-Cookie".into(), "auth=ok".into())],
                    "".into(),
                )
            } else if req.path == "/api/token" {
                (200, vec![], r#"{"token":"t0k"}"#.into())
            } else {
                (404, vec![], "".into())
            }
        })
        .await;

        let client =
            ApolloClient::with_options(format!("http://{addr}"), "u".into(), "p".into(), None)
                .unwrap();
        let tok = client.create_token().await.unwrap();
        assert_eq!(tok, "t0k");

        let recs = records.lock().unwrap();
        assert_eq!(recs.len(), 2);
        assert_eq!(recs[1].path, "/api/token");
        assert_eq!(get_header(&recs[1], "cookie"), Some("auth=ok"));
        let body: serde_json::Value = serde_json::from_str(&recs[1].body).unwrap();
        assert_eq!(body, token_scopes_body());
    }

    #[test]
    fn the_read_token_covers_only_get_of_apps_and_clients() {
        assert!(read_token_covers(&Method::GET, "/api/apps"));
        assert!(read_token_covers(&Method::GET, "/api/clients/list"));
        assert!(read_token_covers(&Method::GET, "/api/session/status"));
        assert!(!read_token_covers(&Method::POST, "/api/session/status"));
        assert!(!read_token_covers(&Method::POST, "/api/apps"));
        assert!(!read_token_covers(&Method::GET, "/api/apps/launch"));
        assert!(!read_token_covers(&Method::POST, "/api/clients/update"));
        for (_, methods) in READ_TOKEN_SCOPES {
            assert_eq!(*methods, ["GET"]);
        }
    }

    #[tokio::test]
    async fn a_read_token_serves_gets_without_any_login() {
        let (addr, records) = spawn_server(|_, _| (200, vec![], r#"{"apps":[]}"#.into())).await;
        let client =
            ApolloClient::with_options(format!("http://{addr}"), "u".into(), "p".into(), None)
                .unwrap()
                .with_read_token(Some("ro".into()));
        client.apps().await.unwrap();

        let recs = records.lock().unwrap();
        assert_eq!(recs.len(), 1);
        assert_eq!(get_header(&recs[0], "authorization"), Some("Bearer ro"));
    }

    #[tokio::test]
    async fn a_rejected_read_token_falls_back_to_login_and_writes_never_use_it() {
        let (addr, records) = spawn_server(|req, _| {
            if req.path == "/api/auth/login" {
                (
                    200,
                    vec![("Set-Cookie".into(), "auth=ok".into())],
                    "".into(),
                )
            } else if get_header(req, "authorization") == Some("Bearer ro") {
                (401, vec![], "".into())
            } else {
                (200, vec![], r#"{"apps":[]}"#.into())
            }
        })
        .await;
        let client =
            ApolloClient::with_options(format!("http://{addr}"), "u".into(), "p".into(), None)
                .unwrap()
                .with_read_token(Some("ro".into()));
        client.apps().await.unwrap();
        client.save_app(&json!({ "name": "x" })).await.unwrap();

        let recs = records.lock().unwrap();
        assert_eq!(recs[0].path, "/api/apps");
        assert_eq!(recs[1].path, "/api/auth/login");
        assert_eq!(get_header(&recs[2], "cookie"), Some("auth=ok"));
        let write = recs.last().unwrap();
        assert_eq!(write.method, "POST");
        assert_eq!(get_header(write, "authorization"), None);
    }

    #[tokio::test]
    async fn create_read_token_asks_for_read_only_scopes() {
        let (addr, records) = spawn_server(|req, _| {
            if req.path == "/api/auth/login" {
                (
                    200,
                    vec![("Set-Cookie".into(), "auth=ok".into())],
                    "".into(),
                )
            } else {
                (200, vec![], r#"{"token":"ro-token"}"#.into())
            }
        })
        .await;
        let client =
            ApolloClient::with_options(format!("http://{addr}"), "u".into(), "p".into(), None)
                .unwrap();
        assert_eq!(client.create_read_token().await.unwrap(), "ro-token");
        let recs = records.lock().unwrap();
        let body: serde_json::Value = serde_json::from_str(&recs[1].body).unwrap();
        assert_eq!(body, read_token_scopes_body());
        assert!(!recs[1].body.contains("POST"));
    }

    #[tokio::test]
    async fn create_token_reports_an_error_body_without_leaking_the_password() {
        let (addr, _) = spawn_server(|req, _| {
            if req.path == "/api/auth/login" {
                (
                    200,
                    vec![("Set-Cookie".into(), "auth=ok".into())],
                    "".into(),
                )
            } else {
                (200, vec![], r#"{"error":"Invalid token request"}"#.into())
            }
        })
        .await;

        let client = ApolloClient::with_options(
            format!("http://{addr}"),
            "u".into(),
            "supersecret".into(),
            None,
        )
        .unwrap();
        let err = client.create_token().await.unwrap_err();
        let msg = err.to_string();
        assert!(msg.contains("Invalid token request"));
        assert!(!msg.contains("supersecret"));
    }

    type Reply = (u16, Vec<(String, String)>, String);

    fn json_cookie_server_login(req: &Recorded) -> Option<Reply> {
        (req.path == "/api/auth/login").then(|| {
            (
                200,
                vec![("Set-Cookie".into(), "auth=ok".into())],
                "".into(),
            )
        })
    }

    #[tokio::test]
    async fn auth_status_is_public_and_parses_the_flags() {
        let (addr, records) = spawn_server(|_, _| {
            (
                200,
                vec![],
                r#"{"credentials_configured":false,"authenticated":false,"login_required":true}"#
                    .into(),
            )
        })
        .await;
        let client =
            ApolloClient::with_options(format!("http://{addr}"), "".into(), "".into(), None)
                .unwrap();
        let s = client.auth_status().await.unwrap();
        assert!(!s.credentials_configured && s.login_required);
        let recs = records.lock().unwrap();
        assert_eq!(recs.len(), 1);
        assert_eq!(recs[0].method, "GET");
        assert_eq!(get_header(&recs[0], "cookie"), None);
    }

    #[tokio::test]
    async fn auth_status_reports_a_host_that_is_not_up_yet() {
        let (addr, _) = spawn_server(|_, _| (503, vec![], "starting".into())).await;
        let client =
            ApolloClient::with_options(format!("http://{addr}"), "".into(), "".into(), None)
                .unwrap();
        assert!(matches!(
            client.auth_status().await,
            Err(ApolloError::Http(503, _))
        ));
    }

    #[tokio::test]
    async fn create_first_login_sends_the_documented_body_with_no_cookie_or_origin() {
        let (addr, records) = spawn_server(|_, _| (200, vec![], r#"{"status":true}"#.into())).await;
        let client =
            ApolloClient::with_options(format!("http://{addr}"), "".into(), "".into(), None)
                .unwrap();
        client
            .create_first_login("kynthos-ab12cd", "pw123")
            .await
            .unwrap();
        let recs = records.lock().unwrap();
        assert_eq!(recs[0].method, "POST");
        assert_eq!(recs[0].path, "/api/password");
        assert_eq!(get_header(&recs[0], "cookie"), None);
        assert_eq!(get_header(&recs[0], "origin"), None);
        let body: serde_json::Value = serde_json::from_str(&recs[0].body).unwrap();
        assert_eq!(body["currentUsername"], "kynthos-ab12cd");
        assert_eq!(body["newPassword"], "pw123");
        assert_eq!(body["confirmNewPassword"], "pw123");
    }

    #[tokio::test]
    async fn a_refused_first_login_never_echoes_the_password() {
        let (addr, _) =
            spawn_server(|_, _| (400, vec![], r#"{"error":"bad pw123 here"}"#.into())).await;
        let client =
            ApolloClient::with_options(format!("http://{addr}"), "".into(), "".into(), None)
                .unwrap();
        let err = client.create_first_login("u", "pw123").await.unwrap_err();
        assert!(!err.to_string().contains("pw123"));
        assert!(matches!(err, ApolloError::Http(400, _)));
    }

    #[tokio::test]
    async fn create_otp_posts_passphrase_and_device_name() {
        let (addr, records) = spawn_server(|req, _| {
            json_cookie_server_login(req).unwrap_or((
                200,
                vec![],
                r#"{"otp":"4821","ip":"192.168.1.5","name":"Phone","status":true}"#.into(),
            ))
        })
        .await;
        let client =
            ApolloClient::with_options(format!("http://{addr}"), "u".into(), "p".into(), None)
                .unwrap();
        assert!(
            client.create_otp("abc", "Phone").await.is_err(),
            "too short, never sent"
        );
        let otp = client.create_otp("abcd1234", "Phone").await.unwrap();
        assert_eq!(otp.otp, "4821");
        let recs = records.lock().unwrap();
        let body: serde_json::Value = serde_json::from_str(&recs[1].body).unwrap();
        assert_eq!(recs[1].path, "/api/otp");
        assert_eq!(body["passphrase"], "abcd1234");
        assert_eq!(body["deviceName"], "Phone");
    }

    #[tokio::test]
    async fn submit_pin_returns_the_hosts_verdict_and_rejects_non_digits() {
        let (addr, records) = spawn_server(|req, _| {
            json_cookie_server_login(req).unwrap_or((200, vec![], r#"{"status":false}"#.into()))
        })
        .await;
        let client =
            ApolloClient::with_options(format!("http://{addr}"), "u".into(), "p".into(), None)
                .unwrap();
        assert!(!client.submit_pin("1234", "Phone").await.unwrap());
        assert!(client.submit_pin("12a4", "Phone").await.is_err());
        let recs = records.lock().unwrap();
        let body: serde_json::Value = serde_json::from_str(&recs[1].body).unwrap();
        assert_eq!(body["pin"], "1234");
        assert_eq!(body["name"], "Phone");
    }

    #[tokio::test]
    async fn config_and_metadata_are_plain_gets() {
        let (addr, records) = spawn_server(|req, _| {
            json_cookie_server_login(req).unwrap_or((200, vec![], r#"{"k":1}"#.into()))
        })
        .await;
        let client =
            ApolloClient::with_options(format!("http://{addr}"), "u".into(), "p".into(), None)
                .unwrap();
        assert_eq!(client.config().await.unwrap()["k"], 1);
        assert_eq!(client.metadata().await.unwrap()["k"], 1);
        let recs = records.lock().unwrap();
        assert!(
            recs.iter()
                .filter(|r| r.path != "/api/auth/login")
                .all(|r| r.method == "GET")
        );
    }

    #[tokio::test]
    async fn session_status_reads_the_paused_game_and_tolerates_missing_fields() {
        let (addr, records) = spawn_server(|req, _| {
            if req.path == "/api/session/status" {
                (
                    200,
                    vec![],
                    r#"{"activeSessions":0,"appName":"Palworld","appRunning":true,"paused":true,"status":true,"lastEncoderProbeFailed":false}"#.into(),
                )
            } else {
                (404, vec![], "".into())
            }
        })
        .await;
        let client =
            ApolloClient::with_options(format!("http://{addr}"), "u".into(), "p".into(), None)
                .unwrap()
                .with_read_token(Some("ro".into()));
        let st = client.session_status().await.unwrap();
        assert_eq!(
            st,
            SessionStatus {
                active_sessions: 0,
                app_name: "Palworld".into(),
                app_running: true,
                paused: true
            }
        );
        let recs = records.lock().unwrap();
        assert_eq!(get_header(&recs[0], "authorization"), Some("Bearer ro"));
        drop(recs);
        let bare: SessionStatus = serde_json::from_str("{}").unwrap();
        assert_eq!(bare, SessionStatus::default());
    }

    #[tokio::test]
    async fn an_old_token_refused_with_403_is_a_scope_refusal() {
        let (addr, _) = spawn_server(|_, _| (403, vec![], "{}".into())).await;
        let client = ApolloClient::with_options(
            format!("http://{addr}"),
            "".into(),
            "".into(),
            Some("old".into()),
        )
        .unwrap();
        let err = client.session_status().await.unwrap_err();
        assert!(is_scope_refusal(&err), "{err:?}");
        assert!(!is_scope_refusal(&ApolloError::Http(500, String::new())));
    }
}
