//! AMD graphics card readings through ADLX (`amdadlx64.dll`, shipped with the AMD
//! driver). No admin rights and no kernel driver are needed. Fan-curve control was removed
//! 2026-12-16.
//!
//! ADLX is a set of C++ interfaces, so this talks to them through their virtual tables. The slot
//! numbers below come from the ADLX 2.0 headers (`SDK/Include/*.h`, MIT licence): every interface
//! that derives from `IADLXInterface` starts with Acquire (0), Release (1) and QueryInterface (2);
//! `IADLXSystem` has no base and starts at slot 0. Anything the driver does not answer is `None`.

/// One reading of the card.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct AmdReading {
    pub name: Option<String>,
    pub celsius: Option<f32>,
    pub load_percent: Option<u8>,
    pub mem_used_mb: Option<u32>,
    pub mem_total_mb: Option<u32>,
    pub fan_rpm: Option<u32>,
}

#[cfg(windows)]
pub use imp::read;

#[cfg(not(windows))]
pub fn read() -> Option<AmdReading> {
    None
}

#[cfg(windows)]
mod imp {
    use super::AmdReading;
    use std::ffi::{CStr, c_void};
    use std::sync::Mutex;
    use windows::Win32::Foundation::HMODULE;
    use windows::Win32::System::LibraryLoader::{GetProcAddress, LoadLibraryW};
    use windows::core::{PCSTR, w};

    /// ADLX 2.0.0.125 (from `ADLXVersion.h`); a newer driver answers `ADLX_BAD_VER` and the full
    /// version it supports is asked for next.
    const ADLX_FULL_VERSION: u64 = (2u64 << 48) | 125;
    const ADLX_OK: i32 = 0;
    const ADLX_ALREADY_ENABLED: i32 = 1;
    const ADLX_ALREADY_INITIALIZED: i32 = 2;

    fn ok(code: i32) -> bool {
        matches!(
            code,
            ADLX_OK | ADLX_ALREADY_ENABLED | ADLX_ALREADY_INITIALIZED
        )
    }

    /// An ADLX object: released when dropped.
    struct Com(*mut c_void);

    // SAFETY: ADLX objects are reference-counted and may be used from any thread.
    unsafe impl Send for Com {}

    impl Com {
        fn new(p: *mut c_void) -> Option<Com> {
            (!p.is_null()).then_some(Com(p))
        }

        /// The function in virtual table slot `slot`.
        ///
        /// # Safety
        /// `F` must be the exact `extern "system"` signature of that slot.
        unsafe fn slot<F: Copy>(&self, slot: usize) -> F {
            // SAFETY: the object starts with a pointer to its virtual table, which has at least
            // `slot + 1` entries for the interfaces used here.
            unsafe {
                let vtbl = *(self.0 as *const *const usize);
                std::mem::transmute_copy::<usize, F>(&*vtbl.add(slot))
            }
        }
    }

    impl Drop for Com {
        fn drop(&mut self) {
            type Release = unsafe extern "system" fn(*mut c_void) -> i32;
            // SAFETY: slot 1 of every IADLXInterface is `Release`; IADLXSystem is never wrapped.
            unsafe {
                let f: Release = self.slot(1);
                f(self.0);
            }
        }
    }

    // ADLX_STD_CALL is __stdcall, which is the plain C ABI on x86_64.
    type FnPtrOut = unsafe extern "system" fn(*mut c_void, *mut *mut c_void) -> i32;
    type FnIndexOut = unsafe extern "system" fn(*mut c_void, u32, *mut *mut c_void) -> i32;
    type FnGpuOut = unsafe extern "system" fn(*mut c_void, *mut c_void, *mut *mut c_void) -> i32;
    type FnF64Out = unsafe extern "system" fn(*mut c_void, *mut f64) -> i32;
    type FnI32Out = unsafe extern "system" fn(*mut c_void, *mut i32) -> i32;
    type FnU32Out = unsafe extern "system" fn(*mut c_void, *mut u32) -> i32;
    type FnStrOut = unsafe extern "system" fn(*mut c_void, *mut *const i8) -> i32;
    type FnSize = unsafe extern "system" fn(*mut c_void) -> u32;

    struct Session {
        system: *mut c_void,
        _module: HMODULE,
    }

    // SAFETY: the ADLX system object is thread-safe and lives until the process ends.
    unsafe impl Send for Session {}

    static SESSION: Mutex<Option<Option<Session>>> = Mutex::new(None);

    fn open() -> Option<Session> {
        // SAFETY: loading a DLL by name from the system folder; it is never unloaded.
        let module = unsafe { LoadLibraryW(w!("amdadlx64.dll")) }.ok()?;
        // SAFETY: the export names are the documented ones.
        let init = unsafe { GetProcAddress(module, PCSTR(c"ADLXInitialize".as_ptr().cast())) }?;
        // SAFETY: documented signature `ADLX_RESULT ADLXInitialize(adlx_uint64, IADLXSystem**)`.
        let init: unsafe extern "C" fn(u64, *mut *mut c_void) -> i32 =
            unsafe { std::mem::transmute(init) };
        let mut system: *mut c_void = std::ptr::null_mut();
        // SAFETY: `system` is a valid out pointer.
        let mut code = unsafe { init(ADLX_FULL_VERSION, &mut system) };
        if code == 5 {
            // ADLX_BAD_VER: ask the driver which version it speaks.
            // SAFETY: documented signature `ADLXQueryFullVersion(adlx_uint64*)`.
            let ask =
                unsafe { GetProcAddress(module, PCSTR(c"ADLXQueryFullVersion".as_ptr().cast())) }?;
            let ask: unsafe extern "C" fn(*mut u64) -> i32 = unsafe { std::mem::transmute(ask) };
            let mut full = 0u64;
            // SAFETY: valid out pointer.
            if ok(unsafe { ask(&mut full) }) {
                // SAFETY: as above.
                code = unsafe { init(full, &mut system) };
            }
        }
        (ok(code) && !system.is_null()).then_some(Session {
            system,
            _module: module,
        })
    }

    fn with_session<T>(f: impl FnOnce(&Session) -> Option<T>) -> Option<T> {
        let mut guard = SESSION.lock().unwrap_or_else(|e| e.into_inner());
        let slot = guard.get_or_insert_with(open);
        slot.as_ref().and_then(f)
    }

    /// The main graphics card (IADLXSystem::GetGPUs): a discrete card if there is one.
    fn first_gpu(s: &Session) -> Option<Com> {
        let sys = Com(s.system);
        // SAFETY: slot 1 of IADLXSystem is GetGPUs(IADLXGPUList**).
        let list = unsafe {
            let f: FnPtrOut = sys.slot(1);
            let mut p = std::ptr::null_mut();
            let code = f(sys.0, &mut p);
            std::mem::forget(sys); // the system object is not ours to release
            if !ok(code) {
                return None;
            }
            Com::new(p)?
        };
        // SAFETY: IADLXList: Size is slot 3. The typed lists (IADLXGPUList, the fan state list)
        // answer through their own `At`, slot 11 (the base `At` at slot 7 says "unknown
        // interface" for them). IADLXGPU (base 3): Type is +2, TotalVRAM +8.
        unsafe {
            let size: FnSize = list.slot(3);
            let at: FnIndexOut = list.slot(11);
            let mut best: Option<(Com, u32)> = None;
            for i in 0..size(list.0) {
                let mut gpu = std::ptr::null_mut();
                if !ok(at(list.0, i, &mut gpu)) {
                    continue;
                }
                let Some(gpu) = Com::new(gpu) else { continue };
                let kind: FnU32Out = gpu.slot(5);
                let mut t = 0u32;
                let _ = kind(gpu.0, &mut t);
                let vram: FnU32Out = gpu.slot(11);
                let mut mb = 0u32;
                let _ = vram(gpu.0, &mut mb);
                // A discrete card beats an integrated one; then the one with more memory.
                let rank = if t == 2 { 1_000_000 + mb } else { mb };
                if best.as_ref().is_none_or(|(_, r)| rank > *r) {
                    best = Some((gpu, rank));
                }
            }
            best.map(|(g, _)| g)
        }
    }

    /// Services of IADLXSystem that return one interface pointer (slot 8: GPU tuning, 9: monitoring).
    fn system_service(s: &Session, slot: usize) -> Option<Com> {
        let sys = Com(s.system);
        // SAFETY: both slots take one `IADLX...Services**` out pointer.
        let out = unsafe {
            let f: FnPtrOut = sys.slot(slot);
            let mut p = std::ptr::null_mut();
            let code = f(sys.0, &mut p);
            std::mem::forget(sys);
            ok(code).then_some(p)
        };
        Com::new(out?)
    }

    pub fn read() -> Option<AmdReading> {
        with_session(|s| {
            let gpu = first_gpu(s);
            let gpu = gpu?;
            let mut r = AmdReading::default();
            // SAFETY: IADLXGPU: Name is slot 3+4, TotalVRAM is slot 3+8.
            unsafe {
                let name: FnStrOut = gpu.slot(7);
                let mut p: *const i8 = std::ptr::null();
                if ok(name(gpu.0, &mut p)) && !p.is_null() {
                    r.name = Some(CStr::from_ptr(p).to_string_lossy().into_owned());
                }
                let total: FnU32Out = gpu.slot(11);
                let mut mb = 0u32;
                if ok(total(gpu.0, &mut mb)) && mb > 0 {
                    r.mem_total_mb = Some(mb);
                }
            }
            let perf = system_service(s, 9);
            let perf = perf?;
            // SAFETY: IADLXPerformanceMonitoringServices: GetCurrentGPUMetrics is slot 3+15.
            let metrics = unsafe {
                let f: FnGpuOut = perf.slot(18);
                let mut p = std::ptr::null_mut();
                ok(f(perf.0, gpu.0, &mut p)).then(|| Com::new(p)).flatten()
            }?;
            // SAFETY: IADLXGPUMetrics (base 3): GPUUsage +1, GPUTemperature +4, GPUFanSpeed +8,
            // GPUVRAM +9.
            unsafe {
                let mut d = 0f64;
                let usage: FnF64Out = metrics.slot(4);
                if ok(usage(metrics.0, &mut d)) {
                    r.load_percent = Some(d.round().clamp(0.0, 100.0) as u8);
                }
                let temp: FnF64Out = metrics.slot(7);
                if ok(temp(metrics.0, &mut d)) && d > 0.0 {
                    r.celsius = Some(d as f32);
                }
                let mut i = 0i32;
                let fan: FnI32Out = metrics.slot(11);
                if ok(fan(metrics.0, &mut i)) && i >= 0 {
                    r.fan_rpm = Some(i as u32);
                }
                let vram: FnI32Out = metrics.slot(12);
                if ok(vram(metrics.0, &mut i)) && i > 0 {
                    r.mem_used_mb = Some(i as u32);
                }
            }
            Some(r)
        })
    }
}

#[cfg(test)]
mod tests {
    /// Live check on a PC with an AMD card; ignored elsewhere.
    #[test]
    #[ignore]
    #[cfg(windows)]
    fn live_amd_reading() {
        let r = super::read();
        println!("{r:?}");
        assert!(r.is_some());
    }
}
