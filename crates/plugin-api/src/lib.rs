//! Wire contract between the Noctra host and source plugins.
//!
//! Plugins are WebAssembly modules. Every value that crosses the boundary is
//! one of the types below, encoded as JSON. Both sides depend on this crate,
//! so the contract has exactly one definition.
//!
//! ## ABI (version [`ABI_VERSION`])
//!
//! Plugin exports:
//! * `noctra_abi_version() -> u32`
//! * `noctra_alloc(len: u32) -> u32` / `noctra_dealloc(ptr: u32, len: u32)`
//! * `noctra_call(ptr: u32, len: u32) -> u64`: takes a JSON [`Request`],
//!   returns `(ptr << 32) | len` of a JSON [`CallResult`].
//!
//! Host imports (module [`HOST_MODULE`]):
//! * `http(ptr: u32, len: u32) -> u32`: runs a JSON [`HttpRequest`] and returns
//!   the byte length of a JSON `CallResult<HttpResponse>` that is waiting on the host.
//! * `take(dst: u32)`: copies that waiting result into plugin memory.
//! * `log(level: u32, ptr: u32, len: u32)`: writes a UTF-8 log line.
//! * `now() -> i64`: current Unix time in seconds (wasm has no clock of its own).
//! * `site() -> u32`: puts a JSON `Option<SiteConfig>` waiting on the host, like
//!   `http`, and returns its byte length; `take` copies it. Template plugins use it to
//!   learn which site they are reading. Hosts older than this import can't load them.
//!
//! Compatible changes (new optional fields, new [`Request`] variants) keep the
//! ABI version. Anything else bumps it.

use serde::{Deserialize, Serialize};

/// Bump on any breaking change to the protocol described above.
pub const ABI_VERSION: u32 = 1;

/// Wasm import module name for host functions.
pub const HOST_MODULE: &str = "noctra";

/// Static description of a source, returned by [`Request::Info`].
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct SourceInfo {
    pub id: String,
    pub name: String,
    pub version: String,
    pub base_url: String,
    pub lang: String,
    #[serde(default)]
    pub nsfw: bool,
    #[serde(default = "yes")]
    pub supports_latest: bool,
}

fn yes() -> bool {
    true
}

/// The site a template plugin reads, chosen by the host when it installs one copy of
/// the template per site (for example every site built on the Madara WordPress theme).
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct SiteConfig {
    pub id: String,
    pub name: String,
    pub base_url: String,
    pub lang: String,
    #[serde(default)]
    pub nsfw: bool,
    /// Template-specific settings, such as a site's own selectors or URL paths.
    #[serde(default)]
    pub options: std::collections::BTreeMap<String, String>,
}

/// A manga as it appears in listings.
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct MangaEntry {
    /// Stable, source-specific identifier (usually a URL path).
    pub key: String,
    pub title: String,
    #[serde(default)]
    pub cover_url: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct MangaPage {
    pub items: Vec<MangaEntry>,
    pub has_next: bool,
}

#[derive(Debug, Clone, Copy, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum PublishStatus {
    #[default]
    Unknown,
    Ongoing,
    Completed,
    Hiatus,
    Cancelled,
}

impl PublishStatus {
    /// Lenient parser for the free-form labels sites use.
    pub fn parse(label: &str) -> Self {
        match label.trim().to_ascii_lowercase().as_str() {
            "ongoing" | "on going" | "publishing" | "releasing" => Self::Ongoing,
            "completed" | "complete" | "finished" | "ended" => Self::Completed,
            "hiatus" | "on hiatus" | "paused" => Self::Hiatus,
            "dropped" | "cancelled" | "canceled" => Self::Cancelled,
            _ => Self::Unknown,
        }
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct MangaDetails {
    pub key: String,
    pub title: String,
    #[serde(default)]
    pub cover_url: Option<String>,
    #[serde(default)]
    pub url: Option<String>,
    #[serde(default)]
    pub description: Option<String>,
    #[serde(default)]
    pub authors: Vec<String>,
    #[serde(default)]
    pub artists: Vec<String>,
    #[serde(default)]
    pub genres: Vec<String>,
    #[serde(default)]
    pub status: PublishStatus,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct ChapterEntry {
    pub key: String,
    #[serde(default)]
    pub title: Option<String>,
    /// Chapter number when the source exposes one; used for ordering and tracking.
    #[serde(default)]
    pub number: Option<f64>,
    /// Unix seconds.
    #[serde(default)]
    pub uploaded_at: Option<i64>,
    #[serde(default)]
    pub url: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct PageEntry {
    pub index: u32,
    pub url: String,
    /// Extra headers to send when downloading the image (e.g. `Referer`).
    #[serde(default)]
    pub headers: Vec<(String, String)>,
}

/// A search filter a source offers, such as genres, status or sort order.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum Filter {
    /// Pick one option, such as a status or a sort order. With no choice the source
    /// uses `default` (or its own default when that is `None`).
    Select {
        id: String,
        name: String,
        options: Vec<FilterOption>,
        #[serde(default)]
        default: Option<String>,
    },
    /// Pick any number of options, such as genres. When `can_exclude` is set the user
    /// can also exclude options.
    Multi {
        id: String,
        name: String,
        options: Vec<FilterOption>,
        #[serde(default)]
        can_exclude: bool,
    },
    /// Free text, such as an author or a year.
    Text { id: String, name: String },
}

impl Filter {
    pub fn id(&self) -> &str {
        match self {
            Self::Select { id, .. } | Self::Multi { id, .. } | Self::Text { id, .. } => id,
        }
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct FilterOption {
    /// What the plugin receives back, often the site's own value.
    pub id: String,
    /// What the user sees.
    pub name: String,
}

impl FilterOption {
    pub fn new(id: impl Into<String>, name: impl Into<String>) -> Self {
        Self { id: id.into(), name: name.into() }
    }
}

/// The user's choice for one filter. A select or text filter uses the first entry of
/// `values`; a multi filter uses all of them, and `excluded` when it allows exclusion.
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct FilterValue {
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub values: Vec<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub excluded: Vec<String>,
}

/// The user's filter choices, by filter id. Filters left at their default are absent.
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(transparent)]
pub struct Filters(pub std::collections::BTreeMap<String, FilterValue>);

impl Filters {
    pub fn is_empty(&self) -> bool {
        self.0.values().all(|v| v.values.is_empty() && v.excluded.is_empty())
    }

    /// The chosen option of a select filter, or the text of a text filter.
    pub fn get(&self, id: &str) -> Option<&str> {
        self.0.get(id)?.values.first().map(String::as_str).filter(|v| !v.trim().is_empty())
    }

    /// The included options of a multi filter.
    pub fn included(&self, id: &str) -> &[String] {
        self.0.get(id).map(|v| v.values.as_slice()).unwrap_or_default()
    }

    /// The excluded options of a multi filter.
    pub fn excluded(&self, id: &str) -> &[String] {
        self.0.get(id).map(|v| v.excluded.as_slice()).unwrap_or_default()
    }

    /// Sets a filter; for building requests and tests.
    pub fn with(mut self, id: &str, values: &[&str]) -> Self {
        let entry = self.0.entry(id.to_owned()).or_default();
        entry.values = values.iter().map(|v| (*v).to_owned()).collect();
        self
    }
}

/// A call from the host into a plugin.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(tag = "method", content = "params", rename_all = "snake_case")]
pub enum Request {
    Info,
    Popular {
        page: u32,
    },
    Latest {
        page: u32,
    },
    /// A text search, or a filtered listing when `query` is empty. `filters` holds the
    /// user's choices for the filters [`Request::Filters`] returned; plugins that predate
    /// filters ignore it.
    Search {
        query: String,
        page: u32,
        #[serde(default, skip_serializing_if = "Filters::is_empty")]
        filters: Filters,
    },
    /// The search filters the source offers (`Vec<Filter>`). Plugins that predate filters
    /// answer with an error, which hosts read as "no filters".
    Filters,
    Details {
        key: String,
    },
    Chapters {
        key: String,
    },
    Pages {
        chapter_key: String,
    },
}

/// Errors a plugin (or the host on its behalf) can report.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum PluginError {
    /// Network failure or non-success status.
    Http {
        status: Option<u16>,
        message: String,
    },
    /// The site answered with an anti-bot challenge; the user must open `url` in a browser.
    Challenge {
        url: String,
    },
    /// The page could not be parsed; the site layout probably changed.
    Parse {
        message: String,
    },
    /// The plugin does not implement this request.
    Unsupported {
        method: String,
    },
    Other {
        message: String,
    },
}

impl PluginError {
    pub fn parse(message: impl Into<String>) -> Self {
        Self::Parse { message: message.into() }
    }
    pub fn other(message: impl Into<String>) -> Self {
        Self::Other { message: message.into() }
    }
}

impl std::fmt::Display for PluginError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Http { status: Some(s), message } => write!(f, "HTTP {s}: {message}"),
            Self::Http { status: None, message } => write!(f, "network error: {message}"),
            Self::Challenge { url } => write!(f, "anti-bot challenge at {url}"),
            Self::Parse { message } => write!(f, "parse error: {message}"),
            Self::Unsupported { method } => write!(f, "unsupported: {method}"),
            Self::Other { message } => f.write_str(message),
        }
    }
}

impl std::error::Error for PluginError {}

/// Envelope for every result crossing the boundary.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "snake_case")]
pub enum CallResult<T> {
    Ok(T),
    Err(PluginError),
}

impl<T> From<Result<T, PluginError>> for CallResult<T> {
    fn from(r: Result<T, PluginError>) -> Self {
        match r {
            Ok(v) => Self::Ok(v),
            Err(e) => Self::Err(e),
        }
    }
}

impl<T> From<CallResult<T>> for Result<T, PluginError> {
    fn from(r: CallResult<T>) -> Self {
        match r {
            CallResult::Ok(v) => Ok(v),
            CallResult::Err(e) => Err(e),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct HttpRequest {
    #[serde(default = "get")]
    pub method: String,
    pub url: String,
    #[serde(default)]
    pub headers: Vec<(String, String)>,
    #[serde(default)]
    pub body: Option<String>,
}

fn get() -> String {
    "GET".into()
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct HttpResponse {
    pub status: u16,
    /// Final URL after redirects.
    pub url: String,
    pub headers: Vec<(String, String)>,
    pub body: String,
}

/// Entry in a plugin repository's `index.json`.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct RepoIndex {
    pub schema: u32,
    pub name: String,
    pub plugins: Vec<RepoPluginEntry>,
    /// Template plugins: one reader for every site built on a common site theme. They
    /// are not listed as sources themselves; the host installs a copy per site.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub templates: Vec<RepoPluginEntry>,
    /// Path (relative to the index) of a [`TemplateSites`] file: which sites of other
    /// extension lists can be read with these templates.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub sites: Option<String>,
}

/// Sites of Mihon-style extension lists that a template plugin can read, keyed by
/// the extension's package name (for example `eu.kanade.tachiyomi.extension.en.toonily`).
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct TemplateSites {
    pub sites: std::collections::BTreeMap<String, TemplateSite>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct TemplateSite {
    /// Id of the template plugin in [`RepoIndex::templates`].
    pub template: String,
    #[serde(default, skip_serializing_if = "std::collections::BTreeMap::is_empty")]
    pub options: std::collections::BTreeMap<String, String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct RepoPluginEntry {
    pub id: String,
    pub name: String,
    pub version: String,
    pub abi: u32,
    pub lang: String,
    #[serde(default)]
    pub nsfw: bool,
    pub base_url: String,
    #[serde(default)]
    pub description: Option<String>,
    /// Path of the `.wasm` file, relative to the index URL.
    pub file: String,
    /// Path of the icon, relative to the index URL.
    #[serde(default)]
    pub icon: Option<String>,
    /// Lowercase hex SHA-256 of the wasm file.
    pub sha256: String,
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn request_wire_format_is_stable() {
        let search = Request::Search { query: "solo".into(), page: 2, filters: Filters::default() };
        let json = serde_json::to_string(&search).unwrap();
        assert_eq!(json, r#"{"method":"search","params":{"query":"solo","page":2}}"#);
        // Plugins built before filters still read a filtered search.
        let filtered =
            Request::Search { query: String::new(), page: 1, filters: Filters::default().with("status", &["ongoing"]) };
        let json = serde_json::to_string(&filtered).unwrap();
        assert_eq!(
            json,
            r#"{"method":"search","params":{"query":"","page":1,"filters":{"status":{"values":["ongoing"]}}}}"#
        );
        assert_eq!(serde_json::from_str::<Request>(&json).unwrap(), filtered);
        let info: Request = serde_json::from_str(r#"{"method":"info"}"#).unwrap();
        assert_eq!(info, Request::Info);
    }

    #[test]
    fn result_envelope_round_trips() {
        let ok: CallResult<u32> = CallResult::Ok(7);
        assert_eq!(serde_json::to_string(&ok).unwrap(), r#"{"ok":7}"#);
        let err: CallResult<u32> = CallResult::Err(PluginError::Challenge { url: "https://x".into() });
        let s = serde_json::to_string(&err).unwrap();
        assert_eq!(s, r#"{"err":{"kind":"challenge","url":"https://x"}}"#);
        assert_eq!(serde_json::from_str::<CallResult<u32>>(&s).unwrap(), err);
    }

    #[test]
    fn filter_wire_format() {
        let f = Filter::Multi {
            id: "genre".into(),
            name: "Genres".into(),
            options: vec![FilterOption::new("action", "Action")],
            can_exclude: false,
        };
        let json = serde_json::to_string(&f).unwrap();
        assert_eq!(
            json,
            r#"{"type":"multi","id":"genre","name":"Genres","options":[{"id":"action","name":"Action"}],"can_exclude":false}"#
        );
        let text: Filter = serde_json::from_str(r#"{"type":"text","id":"author","name":"Author"}"#).unwrap();
        assert_eq!(text.id(), "author");
        let chosen = Filters::default().with("sort", &["views"]).with("genre", &["a", "b"]).with("empty", &[]);
        assert_eq!(chosen.get("sort"), Some("views"));
        assert_eq!(chosen.included("genre"), ["a", "b"]);
        assert!(chosen.excluded("genre").is_empty());
        assert!(!chosen.is_empty());
        assert!(Filters::default().with("x", &[]).is_empty());
    }

    #[test]
    fn status_parsing_is_lenient() {
        assert_eq!(PublishStatus::parse(" Ongoing "), PublishStatus::Ongoing);
        assert_eq!(PublishStatus::parse("COMPLETED"), PublishStatus::Completed);
        assert_eq!(PublishStatus::parse("???"), PublishStatus::Unknown);
    }
}
