//! Source plugins: WebAssembly modules fetched from repositories.

mod manager;
pub mod mihon;
pub mod repository;
mod runtime;

pub use manager::PluginManager;
pub(crate) use manager::is_newer;
pub use runtime::{LoadedPlugin, PluginRuntime};
