//! `POST /host/pair`: after a device pairs with Kynthos it asks the PC to get the
//! streaming host (Vibepollo) to accept it too. The PC does that through
//! `HostPairBackend`; the real one calls WP-A's `ApolloClient::create_otp` and
//! `submit_pin`.

use crate::auth::PairedDevice;
use crate::pair_state::{ClientIp, PairState, error_with_reason};
use axum::{
    Extension, Json, Router,
    extract::{FromRef, State},
    http::StatusCode,
    response::{IntoResponse, Response},
    routing::post,
};
use kynthos_apollo::ApolloService;
use kynthos_apollo::error::ApolloError;
use rand::Rng;
use serde::Deserialize;
use std::future::Future;
use std::pin::Pin;

pub type BoxFut<'a, T> = Pin<Box<dyn Future<Output = T> + Send + 'a>>;

/// How long the host keeps a one-time PIN (its own rule: about 3 minutes).
pub const OTP_SECONDS: u32 = 180;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum HostPairError {
    /// The streaming host is not installed or set up yet.
    NotSetUp,
    /// The host refused the saved login (wrong or changed username or password).
    LoginRejected,
    /// The host could not be reached at all (not running, or still starting).
    Unreachable,
    /// The host answered with some other error.
    Failed(String),
}

/// What the PC needs from the streaming host (a trait so tests use a fake).
pub trait HostPairBackend: Send + Sync {
    /// Asks the host for a one-time PIN tied to `passphrase`; returns the PIN.
    fn create_otp<'a>(
        &'a self,
        passphrase: &'a str,
        device_name: &'a str,
    ) -> BoxFut<'a, Result<String, HostPairError>>;

    /// Gives the host the PIN a device is showing; false when no pairing was pending.
    fn submit_pin<'a>(
        &'a self,
        pin: &'a str,
        device_name: &'a str,
    ) -> BoxFut<'a, Result<bool, HostPairError>>;

    /// Removes every host client with exactly this name (a revoked device); returns how many.
    fn unpair_client<'a>(
        &'a self,
        device_name: &'a str,
    ) -> BoxFut<'a, Result<usize, HostPairError>>;

    /// Ends the stream of the host client with exactly this name (a guest whose time is over) and
    /// removes it; returns how many went. Nobody else's stream is touched. An error means it has to
    /// be tried again.
    fn end_client<'a>(&'a self, device_name: &'a str) -> BoxFut<'a, Result<usize, HostPairError>>;

    /// Renames every host client with exactly this name (a renamed device); returns how many.
    fn rename_client<'a>(
        &'a self,
        old_name: &'a str,
        new_name: &'a str,
    ) -> BoxFut<'a, Result<usize, HostPairError>>;

    /// Whether the host already has a client with exactly this name.
    fn client_exists<'a>(&'a self, name: &'a str) -> BoxFut<'a, Result<bool, HostPairError>>;
}

/// Answers "not set up" to every call. Used where no host link exists (tests).
pub struct UnavailableHostPair;

impl HostPairBackend for UnavailableHostPair {
    fn create_otp<'a>(
        &'a self,
        _: &'a str,
        _: &'a str,
    ) -> BoxFut<'a, Result<String, HostPairError>> {
        Box::pin(async { Err(HostPairError::NotSetUp) })
    }

    fn submit_pin<'a>(&'a self, _: &'a str, _: &'a str) -> BoxFut<'a, Result<bool, HostPairError>> {
        Box::pin(async { Err(HostPairError::NotSetUp) })
    }

    fn unpair_client<'a>(&'a self, _: &'a str) -> BoxFut<'a, Result<usize, HostPairError>> {
        Box::pin(async { Err(HostPairError::NotSetUp) })
    }

    fn end_client<'a>(&'a self, _: &'a str) -> BoxFut<'a, Result<usize, HostPairError>> {
        Box::pin(async { Err(HostPairError::NotSetUp) })
    }

    fn rename_client<'a>(
        &'a self,
        _: &'a str,
        _: &'a str,
    ) -> BoxFut<'a, Result<usize, HostPairError>> {
        Box::pin(async { Err(HostPairError::NotSetUp) })
    }

    fn client_exists<'a>(&'a self, _: &'a str) -> BoxFut<'a, Result<bool, HostPairError>> {
        Box::pin(async { Err(HostPairError::NotSetUp) })
    }
}

/// The uuids of the host clients (`named_certs`) called exactly `name`.
pub fn client_uuids_named(list: &serde_json::Value, name: &str) -> Vec<String> {
    list.get("named_certs")
        .and_then(serde_json::Value::as_array)
        .map(|certs| {
            certs
                .iter()
                .filter(|c| c.get("name").and_then(serde_json::Value::as_str) == Some(name))
                .filter_map(|c| c.get("uuid").and_then(serde_json::Value::as_str))
                .map(str::to_string)
                .collect()
        })
        .unwrap_or_default()
}

/// The real backend: calls the streaming host through the app's `ApolloService`
/// (saved host login). No saved login or no service yet means "not set up".
pub struct ApolloHostPair {
    app: tauri::AppHandle,
}

impl ApolloHostPair {
    pub fn new(app: tauri::AppHandle) -> Self {
        Self { app }
    }

    fn service(&self) -> Result<std::sync::Arc<ApolloService>, HostPairError> {
        use tauri::Manager;
        self.app
            .try_state::<std::sync::Arc<ApolloService>>()
            .map(|s| s.inner().clone())
            .ok_or(HostPairError::NotSetUp)
    }
}

fn from_apollo(e: ApolloError) -> HostPairError {
    match e {
        ApolloError::MissingCredential(_) => HostPairError::NotSetUp,
        ApolloError::Auth(_) => HostPairError::LoginRejected,
        ApolloError::Network(_) => HostPairError::Unreachable,
        other => HostPairError::Failed(other.to_string()),
    }
}

impl HostPairBackend for ApolloHostPair {
    fn create_otp<'a>(
        &'a self,
        passphrase: &'a str,
        device_name: &'a str,
    ) -> BoxFut<'a, Result<String, HostPairError>> {
        Box::pin(async move {
            self.service()?
                .create_otp(passphrase, device_name)
                .await
                .map_err(from_apollo)
        })
    }

    fn submit_pin<'a>(
        &'a self,
        pin: &'a str,
        device_name: &'a str,
    ) -> BoxFut<'a, Result<bool, HostPairError>> {
        Box::pin(async move {
            self.service()?
                .submit_pin(pin, device_name)
                .await
                .map_err(from_apollo)
        })
    }

    fn unpair_client<'a>(
        &'a self,
        device_name: &'a str,
    ) -> BoxFut<'a, Result<usize, HostPairError>> {
        Box::pin(async move {
            let service = self.service()?;
            let list = service.clients().await.map_err(from_apollo)?;
            let uuids = client_uuids_named(&list, device_name);
            for uuid in &uuids {
                service.unpair(uuid).await.map_err(from_apollo)?;
            }
            Ok(uuids.len())
        })
    }

    fn end_client<'a>(&'a self, device_name: &'a str) -> BoxFut<'a, Result<usize, HostPairError>> {
        Box::pin(async move {
            self.service()?
                .end_client(device_name)
                .await
                .map_err(from_apollo)
        })
    }

    fn rename_client<'a>(
        &'a self,
        old_name: &'a str,
        new_name: &'a str,
    ) -> BoxFut<'a, Result<usize, HostPairError>> {
        Box::pin(async move {
            self.service()?
                .rename_clients(old_name, new_name)
                .await
                .map_err(from_apollo)
        })
    }

    fn client_exists<'a>(&'a self, name: &'a str) -> BoxFut<'a, Result<bool, HostPairError>> {
        Box::pin(async move {
            let list = self.service()?.clients().await.map_err(from_apollo)?;
            Ok(!client_uuids_named(&list, name).is_empty())
        })
    }
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct HostPairBody {
    device_name: String,
    #[serde(default)]
    method: Option<String>,
    #[serde(default)]
    pin: Option<String>,
}

fn bad(message: &str) -> Response {
    (
        StatusCode::BAD_REQUEST,
        Json(serde_json::json!({ "error": message })),
    )
        .into_response()
}

/// 16 random bytes as 32 hex characters.
fn random_passphrase() -> String {
    let bytes: [u8; 16] = rand::rng().random();
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

fn map_error(e: HostPairError) -> Response {
    match e {
        HostPairError::NotSetUp => error_with_reason(
            StatusCode::NOT_FOUND,
            "The streaming host is not set up on this PC yet.",
            "notSetUp",
        ),
        HostPairError::LoginRejected => error_with_reason(
            StatusCode::BAD_GATEWAY,
            "Kynthos could not log in to the streaming host. Check the host login in Kynthos Settings on the PC.",
            "hostLoginFailed",
        ),
        HostPairError::Unreachable => error_with_reason(
            StatusCode::SERVICE_UNAVAILABLE,
            "The streaming host is not running or cannot be reached. Start it on the PC and try again.",
            "hostUnreachable",
        ),
        HostPairError::Failed(why) => {
            tracing::warn!("host pairing failed: {why}");
            error_with_reason(
                StatusCode::BAD_GATEWAY,
                "The streaming host did not accept the request.",
                "hostFailed",
            )
        }
    }
}

/// The name the streaming host knows this device by: the stored one, else its current name.
fn host_name_for(device: &PairedDevice) -> String {
    device
        .host_client_name
        .as_deref()
        .unwrap_or(&device.name)
        .to_string()
}

fn already_issued() -> Response {
    error_with_reason(
        StatusCode::FORBIDDEN,
        "This device already got its streaming pairing code. Pair it with Kynthos again on the PC to get another.",
        "alreadyIssued",
    )
}

/// The refusal for what a guest may not do here, after what has to happen before its next code: only a one-time code
/// (a PIN would let it bring in another device), not in the last minutes of the pass, and never two
/// clients on one pass.
async fn guest_gate(p: &PairState, device: &PairedDevice, method: &str) -> Option<Response> {
    if method != "otp" {
        return Some(error_with_reason(
            StatusCode::FORBIDDEN,
            "A guest pass cannot pair with a PIN.",
            "notAllowed",
        ));
    }
    let now = chrono::Utc::now();
    let left = device.expires_at.map_or(0, |end| (end - now).num_seconds());
    if left < i64::from(OTP_SECONDS) {
        return Some(error_with_reason(
            StatusCode::FORBIDDEN,
            "This guest pass is about to end.",
            "passEnding",
        ));
    }
    let name = device.host_client_name.as_deref()?;
    p.host_pair.unpair_client(name).await.err().map(map_error)
}

async fn host_pair(
    State(p): State<PairState>,
    ClientIp(_ip): ClientIp,
    Extension(device): Extension<PairedDevice>,
    Json(body): Json<HostPairBody>,
) -> Response {
    if !device.role.can_stream() {
        return error_with_reason(
            StatusCode::FORBIDDEN,
            "This device is not allowed to stream.",
            "notAllowed",
        );
    }
    if body.device_name.trim().is_empty() {
        return bad("deviceName is required");
    }
    let method = body.method.as_deref().unwrap_or("otp");
    if !matches!(method, "otp" | "pin") {
        return bad("method must be otp or pin");
    }
    let pin = body.pin.clone().unwrap_or_default();
    let pin = pin.trim().to_string();
    if method == "pin" && (pin.len() != 4 || !pin.bytes().all(|b| b.is_ascii_digit())) {
        return bad("pin must be 4 digits");
    }
    if device.is_guest()
        && let Some(refused) = guest_gate(&p, &device, method).await
    {
        return refused;
    }
    // The host knows the device by the name it was first given there, never by a name it sends now
    // and not by a name the person gave it later (a rename between two tries would orphan the
    // first host client).
    let first_name = host_name_for(&device);
    let Ok(name) = p
        .devices
        .lock()
        .await
        .begin_host_pair(&device.id, &first_name)
    else {
        return already_issued();
    };
    let result = if method == "otp" {
        let passphrase = random_passphrase();
        p.host_pair.create_otp(&passphrase, &name).await.map(|otp| {
            serde_json::json!({
                "method": "otp",
                "otp": otp,
                "passphrase": passphrase,
                "expiresInSeconds": OTP_SECONDS,
            })
        })
    } else {
        p.host_pair
            .submit_pin(&pin, &name)
            .await
            .map(|submitted| serde_json::json!({ "method": "pin", "submitted": submitted }))
    };
    let used = result
        .as_ref()
        .is_ok_and(|v| v.get("submitted") != Some(&serde_json::Value::Bool(false)));
    if !used {
        p.devices.lock().await.refund_host_pair(&device.id);
    }
    // The pass may have been ended while the host was answering.
    if device.is_guest()
        && !p
            .devices
            .lock()
            .await
            .still_in(&device.id, chrono::Utc::now())
    {
        return error_with_reason(StatusCode::UNAUTHORIZED, "Not paired", "passEnded");
    }
    match result {
        Ok(v) => Json(v).into_response(),
        Err(e) => map_error(e),
    }
}

/// Token-protected: mount it inside the token layer.
pub fn routes<S>() -> Router<S>
where
    PairState: FromRef<S>,
    S: Clone + Send + Sync + 'static,
{
    Router::new().route("/host/pair", post(host_pair))
}

#[cfg(test)]
mod name_tests {
    use super::*;
    use crate::auth::DeviceStore;

    #[test]
    fn the_host_name_is_the_stored_one_else_the_current_name() {
        let mut store = DeviceStore::default();
        let (device, _) = store.add_device(
            "SCG06",
            crate::auth::DeviceRole::Tv,
            "test",
            None,
            chrono::Utc::now(),
        );
        assert_eq!(host_name_for(&device), "SCG06");
        let renamed = PairedDevice {
            name: "Living room TV".into(),
            host_client_name: Some("SCG06".into()),
            ..device
        };
        assert_eq!(host_name_for(&renamed), "SCG06");
    }
}

#[cfg(test)]
pub mod fake {
    use super::*;
    use std::sync::Mutex;

    /// Records calls and answers from fixed values.
    #[derive(Default)]
    pub struct FakeHostPair {
        pub not_set_up: bool,
        /// When set, every call fails with this error.
        pub error: Option<HostPairError>,
        pub calls: Mutex<Vec<String>>,
        /// How many host clients a rename finds; `None` means one.
        pub rename_matches: Option<usize>,
        /// Names of host clients that already exist (for `client_exists`).
        pub existing: Vec<String>,
        /// While set, `end_client` fails like a host that is not running.
        pub down: std::sync::atomic::AtomicBool,
    }

    impl HostPairBackend for FakeHostPair {
        fn client_exists<'a>(&'a self, name: &'a str) -> BoxFut<'a, Result<bool, HostPairError>> {
            Box::pin(async move {
                if self.not_set_up {
                    return Err(HostPairError::NotSetUp);
                }
                if let Some(e) = &self.error {
                    return Err(e.clone());
                }
                Ok(self.existing.iter().any(|n| n == name))
            })
        }

        fn rename_client<'a>(
            &'a self,
            old_name: &'a str,
            new_name: &'a str,
        ) -> BoxFut<'a, Result<usize, HostPairError>> {
            Box::pin(async move {
                if self.not_set_up {
                    return Err(HostPairError::NotSetUp);
                }
                if let Some(e) = &self.error {
                    return Err(e.clone());
                }
                self.calls
                    .lock()
                    .unwrap()
                    .push(format!("rename:{old_name}:{new_name}"));
                Ok(self.rename_matches.unwrap_or(1))
            })
        }

        fn unpair_client<'a>(
            &'a self,
            device_name: &'a str,
        ) -> BoxFut<'a, Result<usize, HostPairError>> {
            Box::pin(async move {
                if self.not_set_up {
                    return Err(HostPairError::NotSetUp);
                }
                self.calls
                    .lock()
                    .unwrap()
                    .push(format!("unpair:{device_name}"));
                Ok(1)
            })
        }

        fn end_client<'a>(&'a self, name: &'a str) -> BoxFut<'a, Result<usize, HostPairError>> {
            Box::pin(async move {
                self.calls.lock().unwrap().push(format!("end:{name}"));
                if self.down.load(std::sync::atomic::Ordering::SeqCst) {
                    return Err(HostPairError::Unreachable);
                }
                Ok(1)
            })
        }

        fn create_otp<'a>(
            &'a self,
            passphrase: &'a str,
            device_name: &'a str,
        ) -> BoxFut<'a, Result<String, HostPairError>> {
            Box::pin(async move {
                if self.not_set_up {
                    return Err(HostPairError::NotSetUp);
                }
                if let Some(e) = &self.error {
                    return Err(e.clone());
                }
                self.calls
                    .lock()
                    .unwrap()
                    .push(format!("otp:{passphrase}:{device_name}"));
                Ok("4821".into())
            })
        }

        fn submit_pin<'a>(
            &'a self,
            pin: &'a str,
            device_name: &'a str,
        ) -> BoxFut<'a, Result<bool, HostPairError>> {
            Box::pin(async move {
                if self.not_set_up {
                    return Err(HostPairError::NotSetUp);
                }
                self.calls
                    .lock()
                    .unwrap()
                    .push(format!("pin:{pin}:{device_name}"));
                Ok(pin == "1234")
            })
        }
    }
}
