//! Sandboxed execution of source plugins with the wasmi interpreter.
//!
//! wasmi is pure Rust (no JIT, no executable memory), which keeps it working
//! on every Android device and in every SELinux policy. Each call gets a fresh
//! instance with a fuel budget and a memory cap, so a misbehaving plugin can
//! neither hang the app nor exhaust its memory.

use crate::net::Http;
use noctra_plugin_api::{
    ABI_VERSION, CallResult, HOST_MODULE, HttpRequest, PluginError, Request, SiteConfig, SourceInfo,
};
use serde::de::DeserializeOwned;
use std::sync::Arc;
use tokio::runtime::Handle;
use wasmi::{Caller, Config, Engine, Extern, Linker, Memory, Module, Store, StoreLimits, StoreLimitsBuilder};

/// Instructions a single call may execute (roughly tens of seconds of work).
const FUEL_PER_CALL: u64 = 20_000_000_000;
/// Linear-memory cap per plugin instance.
const MEMORY_LIMIT: usize = 256 * 1024 * 1024;

/// A compiled plugin and its self-reported metadata.
pub struct LoadedPlugin {
    pub info: SourceInfo,
    module: Module,
    /// The site a template plugin was installed for, as the JSON the `site` import returns.
    site: Arc<Vec<u8>>,
}

struct HostState {
    http: Arc<Http>,
    rt: Handle,
    plugin: String,
    site: Arc<Vec<u8>>,
    /// Result of the last `http` or `site` import, waiting for `take`.
    pending: Vec<u8>,
    limits: StoreLimits,
}

#[derive(Clone)]
pub struct PluginRuntime {
    engine: Engine,
    http: Arc<Http>,
    rt: Handle,
}

impl PluginRuntime {
    pub fn new(http: Arc<Http>, rt: Handle) -> Self {
        let mut config = Config::default();
        config.consume_fuel(true);
        Self { engine: Engine::new(&config), http, rt }
    }

    /// Compiles and validates a plugin: checks the ABI version and asks it for its [`SourceInfo`].
    /// Blocking: call from a blocking context.
    pub fn load(&self, wasm: &[u8]) -> Result<LoadedPlugin, PluginError> {
        self.load_site(wasm, None)
    }

    /// Like [`load`](Self::load), for a template plugin installed for one `site`: the
    /// plugin reads the site through the `site` import, and the site's id, name,
    /// address, language and adult flag replace the template's own.
    pub fn load_site(&self, wasm: &[u8], site: Option<&SiteConfig>) -> Result<LoadedPlugin, PluginError> {
        let site_json = serde_json::to_vec(&site).map_err(|e| PluginError::other(e.to_string()))?;
        let module = Module::new(&self.engine, wasm).map_err(|e| PluginError::other(format!("invalid wasm: {e}")))?;
        let mut loaded = LoadedPlugin {
            info: SourceInfo {
                id: "?".into(),
                name: "?".into(),
                version: "0".into(),
                base_url: String::new(),
                lang: String::new(),
                nsfw: false,
                supports_latest: false,
            },
            module,
            site: Arc::new(site_json),
        };
        let abi = self.with_instance(&loaded, |store, instance| {
            let f = instance
                .get_typed_func::<(), u32>(&*store, "noctra_abi_version")
                .map_err(|_| PluginError::other("not a Noctra plugin (missing noctra_abi_version)"))?;
            f.call(&mut *store, ()).map_err(trap)
        })?;
        if abi != ABI_VERSION {
            return Err(PluginError::other(format!(
                "plugin uses ABI {abi}, this app supports ABI {ABI_VERSION}; update the app or the plugin"
            )));
        }
        loaded.info = self.call(&loaded, &Request::Info)?;
        if let Some(site) = site {
            loaded.info.id = site.id.clone();
            loaded.info.name = site.name.clone();
            loaded.info.base_url = site.base_url.clone();
            loaded.info.lang = site.lang.clone();
            loaded.info.nsfw = site.nsfw;
        }
        Ok(loaded)
    }

    /// Runs one request. Blocking: call from a blocking context.
    pub fn call<T: DeserializeOwned>(&self, plugin: &LoadedPlugin, request: &Request) -> Result<T, PluginError> {
        let input = serde_json::to_vec(request).map_err(|e| PluginError::other(e.to_string()))?;
        let output = self.with_instance(plugin, |store, instance| {
            let memory = memory(instance.get_export(&*store, "memory"))?;
            let alloc = instance
                .get_typed_func::<u32, u32>(&*store, "noctra_alloc")
                .map_err(|_| PluginError::other("missing noctra_alloc"))?;
            let call = instance
                .get_typed_func::<(u32, u32), u64>(&*store, "noctra_call")
                .map_err(|_| PluginError::other("missing noctra_call"))?;

            let ptr = alloc.call(&mut *store, input.len() as u32).map_err(trap)?;
            memory
                .write(&mut *store, ptr as usize, &input)
                .map_err(|e| PluginError::other(format!("write request: {e}")))?;
            let packed = call.call(&mut *store, (ptr, input.len() as u32)).map_err(trap)?;
            let (out_ptr, out_len) = ((packed >> 32) as usize, (packed & 0xffff_ffff) as usize);
            let mut out = vec![0u8; out_len];
            memory.read(&*store, out_ptr, &mut out).map_err(|e| PluginError::other(format!("read response: {e}")))?;
            Ok(out)
        })?;
        let result: CallResult<T> = serde_json::from_slice(&output)
            .map_err(|e| PluginError::other(format!("plugin returned malformed data: {e}")))?;
        result.into()
    }

    fn with_instance<R>(
        &self,
        plugin: &LoadedPlugin,
        f: impl FnOnce(&mut Store<HostState>, &wasmi::Instance) -> Result<R, PluginError>,
    ) -> Result<R, PluginError> {
        let state = HostState {
            http: self.http.clone(),
            rt: self.rt.clone(),
            plugin: plugin.info.id.clone(),
            site: plugin.site.clone(),
            pending: Vec::new(),
            limits: StoreLimitsBuilder::new().memory_size(MEMORY_LIMIT).instances(1).build(),
        };
        let mut store = Store::new(&self.engine, state);
        store.limiter(|s| &mut s.limits);
        store.set_fuel(FUEL_PER_CALL).map_err(|e| PluginError::other(e.to_string()))?;
        let linker = self.linker()?;
        let instance = linker
            .instantiate_and_start(&mut store, &plugin.module)
            .map_err(|e| PluginError::other(format!("instantiate: {e}")))?;
        f(&mut store, &instance)
    }

    fn linker(&self) -> Result<Linker<HostState>, PluginError> {
        let mut linker = Linker::<HostState>::new(&self.engine);
        let link_err = |e: wasmi::errors::LinkerError| PluginError::other(e.to_string());

        linker
            .func_wrap(
                HOST_MODULE,
                "http",
                |mut caller: Caller<'_, HostState>, ptr: u32, len: u32| -> Result<u32, wasmi::Error> {
                    let mem = caller_memory(&caller)?;
                    let mut buf = vec![0u8; len as usize];
                    mem.read(&caller, ptr as usize, &mut buf).map_err(|e| wasmi::Error::new(e.to_string()))?;
                    let result: CallResult<_> = match serde_json::from_slice::<HttpRequest>(&buf) {
                        Ok(req) => {
                            let (http, rt) = (caller.data().http.clone(), caller.data().rt.clone());
                            log::debug!("[{}] {} {}", caller.data().plugin, req.method, req.url);
                            rt.block_on(http.execute(&req)).into()
                        }
                        Err(e) => CallResult::Err(PluginError::other(format!("bad http request: {e}"))),
                    };
                    let bytes = serde_json::to_vec(&result).map_err(|e| wasmi::Error::new(e.to_string()))?;
                    let n = bytes.len() as u32;
                    caller.data_mut().pending = bytes;
                    Ok(n)
                },
            )
            .map_err(link_err)?;

        linker
            .func_wrap(HOST_MODULE, "take", |mut caller: Caller<'_, HostState>, dst: u32| -> Result<(), wasmi::Error> {
                let mem = caller_memory(&caller)?;
                let bytes = std::mem::take(&mut caller.data_mut().pending);
                mem.write(&mut caller, dst as usize, &bytes).map_err(|e| wasmi::Error::new(e.to_string()))
            })
            .map_err(link_err)?;

        linker
            .func_wrap(
                HOST_MODULE,
                "log",
                |caller: Caller<'_, HostState>, level: u32, ptr: u32, len: u32| -> Result<(), wasmi::Error> {
                    let mem = caller_memory(&caller)?;
                    let mut buf = vec![0u8; (len as usize).min(16 * 1024)];
                    mem.read(&caller, ptr as usize, &mut buf).map_err(|e| wasmi::Error::new(e.to_string()))?;
                    let line = String::from_utf8_lossy(&buf);
                    let plugin = &caller.data().plugin;
                    match level {
                        0 => log::debug!("[{plugin}] {line}"),
                        2 => log::warn!("[{plugin}] {line}"),
                        3.. => log::error!("[{plugin}] {line}"),
                        _ => log::info!("[{plugin}] {line}"),
                    }
                    Ok(())
                },
            )
            .map_err(link_err)?;

        linker
            .func_wrap(HOST_MODULE, "site", |mut caller: Caller<'_, HostState>| -> u32 {
                let site = caller.data().site.as_ref().clone();
                let n = site.len() as u32;
                caller.data_mut().pending = site;
                n
            })
            .map_err(link_err)?;

        linker
            .func_wrap(HOST_MODULE, "now", |_: Caller<'_, HostState>| -> i64 { crate::db::now() })
            .map_err(link_err)?;

        Ok(linker)
    }
}

fn caller_memory(caller: &Caller<'_, HostState>) -> Result<Memory, wasmi::Error> {
    memory(caller.get_export("memory")).map_err(|e| wasmi::Error::new(e.to_string()))
}

fn memory(export: Option<Extern>) -> Result<Memory, PluginError> {
    export.and_then(Extern::into_memory).ok_or_else(|| PluginError::other("plugin exports no memory"))
}

fn trap(e: wasmi::Error) -> PluginError {
    if e.as_trap_code() == Some(wasmi::TrapCode::OutOfFuel) {
        PluginError::other("plugin took too long and was stopped")
    } else {
        PluginError::other(format!("plugin crashed: {e}"))
    }
}
