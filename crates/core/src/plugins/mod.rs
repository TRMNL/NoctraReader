//! Source plugins: WebAssembly modules fetched from repositories, plus the
//! built-in source for manga files on the device.

pub mod extensions;
pub mod local;
mod manager;
pub mod mihon;
pub mod repository;
mod runtime;

pub use manager::PluginManager;
pub(crate) use manager::is_newer;
pub use runtime::{LoadedPlugin, PluginRuntime};
