//! Noctra plugin SDK.
//!
//! A plugin is a `cdylib` crate built for `wasm32-unknown-unknown` that
//! implements [`Source`] and registers it with [`export_source!`]:
//!
//! ```ignore
//! use noctra_plugin_sdk::prelude::*;
//!
//! struct MySite;
//!
//! impl Source for MySite {
//!     fn info() -> SourceInfo { /* ... */ }
//!     fn popular(&self, page: u32) -> Result<MangaPage> { /* ... */ }
//!     // ...
//! }
//!
//! export_source!(MySite);
//! ```
//!
//! Parsing helpers live in [`html`] and [`text`]. Networking goes through
//! [`http`], which the host runs with its shared cookie jar and user agent.

pub mod html;
pub mod http;
pub mod text;

#[doc(hidden)]
pub mod __private;
mod host;

pub use noctra_plugin_api as api;
pub use scraper;

pub use api::{
    ChapterEntry, Filter, FilterOption, FilterValue, Filters, MangaDetails, MangaEntry, MangaPage, PageEntry,
    PluginError, PublishStatus, SiteConfig, SourceInfo,
};

pub type Result<T, E = PluginError> = std::result::Result<T, E>;

/// A manga source. Only [`Source::info`] and [`Source::new`] are required;
/// every other method defaults to an `Unsupported` error.
pub trait Source: Sized {
    fn info() -> SourceInfo;

    fn new() -> Self;

    fn popular(&self, page: u32) -> Result<MangaPage> {
        let _ = page;
        Err(unsupported("popular"))
    }

    fn latest(&self, page: u32) -> Result<MangaPage> {
        let _ = page;
        Err(unsupported("latest"))
    }

    fn search(&self, query: &str, page: u32) -> Result<MangaPage> {
        let _ = (query, page);
        Err(unsupported("search"))
    }

    /// The search filters this source offers (genres, status, sort order...). The user's
    /// choices arrive in [`Source::filtered_search`]. None by default.
    fn filters(&self) -> Result<Vec<Filter>> {
        Ok(Vec::new())
    }

    /// A search with the user's filter choices. `query` may be empty: then it is a
    /// filtered listing. Sources without filters keep the default, which runs
    /// [`Source::search`] (or [`Source::popular`] for an empty query).
    fn filtered_search(&self, query: &str, page: u32, filters: &Filters) -> Result<MangaPage> {
        let _ = filters;
        if query.trim().is_empty() { self.popular(page) } else { self.search(query, page) }
    }

    fn details(&self, key: &str) -> Result<MangaDetails> {
        let _ = key;
        Err(unsupported("details"))
    }

    fn chapters(&self, key: &str) -> Result<Vec<ChapterEntry>> {
        let _ = key;
        Err(unsupported("chapters"))
    }

    fn pages(&self, chapter_key: &str) -> Result<Vec<PageEntry>> {
        let _ = chapter_key;
        Err(unsupported("pages"))
    }
}

fn unsupported(method: &str) -> PluginError {
    PluginError::Unsupported { method: method.to_owned() }
}

/// Current Unix time in seconds, from the host clock.
pub fn now() -> i64 {
    host::now()
}

/// The site this plugin was installed for, when it is a template plugin (one reader
/// for every site built on a common theme). `None` for ordinary plugins, in unit
/// tests, and in hosts that don't install templates.
pub fn site() -> Option<SiteConfig> {
    serde_json::from_slice(&host::site()).ok().flatten()
}

/// Logs a line to the host log (logcat on Android).
pub fn log(message: impl AsRef<str>) {
    host::log(1, message.as_ref());
}

/// Generates the wasm exports for a [`Source`] implementation.
#[macro_export]
macro_rules! export_source {
    ($source:ty) => {
        #[unsafe(no_mangle)]
        pub extern "C" fn noctra_abi_version() -> u32 {
            $crate::api::ABI_VERSION
        }

        #[unsafe(no_mangle)]
        pub extern "C" fn noctra_alloc(len: u32) -> u32 {
            $crate::__private::alloc(len)
        }

        #[unsafe(no_mangle)]
        pub unsafe extern "C" fn noctra_dealloc(ptr: u32, len: u32) {
            unsafe { $crate::__private::dealloc(ptr, len) }
        }

        #[unsafe(no_mangle)]
        pub unsafe extern "C" fn noctra_call(ptr: u32, len: u32) -> u64 {
            unsafe { $crate::__private::call::<$source>(ptr, len) }
        }
    };
}

/// Common imports for plugin crates.
pub mod prelude {
    pub use crate::html::{DocumentExt, ElementExt, selector};
    pub use crate::http::{self, Response};
    pub use crate::text::{absolute_url, parse_chapter_number, parse_relative_date};
    pub use crate::{
        ChapterEntry, Filter, FilterOption, Filters, MangaDetails, MangaEntry, MangaPage, PageEntry, PluginError,
        PublishStatus, Result, SiteConfig, Source, SourceInfo, export_source,
    };
    pub use scraper::{ElementRef, Html, Selector};
}
