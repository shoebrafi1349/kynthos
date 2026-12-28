//! `kynthos-wake.exe`: only Windows starts it, as the service `KynthosWake`. It has no command line of its own.

#[cfg(not(any(target_feature = "crt-static", debug_assertions)))]
compile_error!("run cargo from pc/signin, so .cargo/config.toml builds the C runtime in");

use kynthos_signin_core::events;
use kynthos_signin_core::names::SERVICE_NAME;
use kynthos_signin_core::sys;
use kynthos_signin_core::trust::{FILE_NAME, Trust};
use kynthos_wake::rules::Rules;
use kynthos_wake::store::Store;
use kynthos_wake::windows_pc::ThisPc;
use kynthos_wake::{server, web};
use std::ffi::OsString;
use std::io;
use std::process::ExitCode;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;
use windows_service::service::{
    ServiceControl, ServiceControlAccept, ServiceExitCode, ServiceState, ServiceStatus,
    ServiceType, SessionChangeReason,
};
use windows_service::service_control_handler::{self, ServiceControlHandlerResult};
use windows_service::{define_windows_service, service_dispatcher};

/// A service that Windows starts with the PC is up well within this.
const WITH_THE_PC: Duration = Duration::from_secs(5 * 60);

define_windows_service!(windows_calls_this, service_main);

fn main() -> ExitCode {
    match service_dispatcher::start(SERVICE_NAME, windows_calls_this) {
        Ok(()) => ExitCode::SUCCESS,
        Err(_) => {
            eprintln!("This is a Windows service. Kynthos sets it up.");
            ExitCode::FAILURE
        }
    }
}

fn service_main(_: Vec<OsString>) {
    let stop = Arc::new(AtomicBool::new(false));
    let heard = stop.clone();
    let signed_in = Arc::new(AtomicBool::new(false));
    let somebody = signed_in.clone();
    let handler = move |control| match control {
        ServiceControl::Stop | ServiceControl::Shutdown => {
            heard.store(true, Ordering::SeqCst);
            ServiceControlHandlerResult::NoError
        }
        ServiceControl::SessionChange(change) => {
            if change.reason == SessionChangeReason::SessionLogon {
                somebody.store(true, Ordering::SeqCst);
            }
            ServiceControlHandlerResult::NoError
        }
        ServiceControl::Interrogate => ServiceControlHandlerResult::NoError,
        _ => ServiceControlHandlerResult::NotImplemented,
    };
    let Ok(handle) = service_control_handler::register(SERVICE_NAME, handler) else {
        return;
    };
    let tell = |state, exit_code| {
        let running = state == ServiceState::Running;
        let _ = handle.set_service_status(ServiceStatus {
            service_type: ServiceType::OWN_PROCESS,
            current_state: state,
            controls_accepted: if running {
                ServiceControlAccept::STOP
                    | ServiceControlAccept::SHUTDOWN
                    | ServiceControlAccept::SESSION_CHANGE
            } else {
                ServiceControlAccept::empty()
            },
            exit_code: ServiceExitCode::Win32(exit_code),
            checkpoint: 0,
            wait_hint: Duration::ZERO,
            process_id: None,
        });
    };
    tell(ServiceState::Running, 0);
    // 1 shows in the event log as a service that could not do its work. Windows is not asked to start it again.
    let code = u32::from(work(stop, signed_in).is_err());
    tell(ServiceState::Stopped, code);
}

fn work(stop: Arc<AtomicBool>, signed_in: Arc<AtomicBool>) -> io::Result<()> {
    let program = std::env::current_exe()?;
    let folder = program.parent().ok_or(io::ErrorKind::NotFound)?;
    let trust = Trust::parse(&std::fs::read(folder.join(FILE_NAME))?).map_err(io::Error::other)?;
    let store = Store::new(folder.join("state"), folder.join(events::FOLDER));
    let pc = ThisPc::new(signed_in, sys::time_since_start() < WITH_THE_PC, trust.port);
    let rules = Arc::new(Rules::new(trust, Arc::new(pc), store)?);
    let runtime = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .enable_all()
        .build()?;
    let done = runtime.block_on(server::run(rules.clone(), web::router(rules), stop));
    // A try that is still being watched must not hold the service up.
    runtime.shutdown_timeout(Duration::from_secs(1));
    done
}
