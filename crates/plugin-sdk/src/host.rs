//! Raw host imports. On non-wasm targets (unit tests) they fall back to
//! local stand-ins so parsers can be tested natively against fixtures.

#[cfg(target_arch = "wasm32")]
mod imp {
    #[link(wasm_import_module = "noctra")]
    unsafe extern "C" {
        fn http(ptr: u32, len: u32) -> u32;
        fn take(dst: u32);
        fn log(level: u32, ptr: u32, len: u32);
        fn now() -> i64;
        fn site() -> u32;
    }

    pub fn http_call(request: &[u8]) -> Vec<u8> {
        unsafe {
            let len = http(request.as_ptr() as u32, request.len() as u32) as usize;
            let mut out = vec![0u8; len];
            take(out.as_mut_ptr() as u32);
            out
        }
    }

    pub fn log_line(level: u32, message: &str) {
        unsafe { log(level, message.as_ptr() as u32, message.len() as u32) }
    }

    pub fn now_secs() -> i64 {
        unsafe { now() }
    }

    pub fn site_json() -> Vec<u8> {
        unsafe {
            let len = site() as usize;
            let mut out = vec![0u8; len];
            take(out.as_mut_ptr() as u32);
            out
        }
    }
}

#[cfg(not(target_arch = "wasm32"))]
mod imp {
    use noctra_plugin_api::{CallResult, HttpResponse, PluginError};

    pub fn http_call(_request: &[u8]) -> Vec<u8> {
        let result: CallResult<HttpResponse> =
            CallResult::Err(PluginError::other("networking is only available inside the Noctra host"));
        serde_json::to_vec(&result).expect("serializable")
    }

    pub fn log_line(_level: u32, message: &str) {
        eprintln!("[plugin] {message}");
    }

    pub fn site_json() -> Vec<u8> {
        b"null".to_vec()
    }

    pub fn now_secs() -> i64 {
        std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs() as i64).unwrap_or(0)
    }
}

pub(crate) fn http(request: &[u8]) -> Vec<u8> {
    imp::http_call(request)
}

pub(crate) fn log(level: u32, message: &str) {
    imp::log_line(level, message)
}

pub(crate) fn now() -> i64 {
    imp::now_secs()
}

pub(crate) fn site() -> Vec<u8> {
    imp::site_json()
}
