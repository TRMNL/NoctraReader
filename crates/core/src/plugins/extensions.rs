//! Mihon extensions: Android packages (APKs) from extension lists such as Keiyoushi's.
//!
//! The core can't run them: they are Android code. The app installs and runs them
//! through [`ExtensionHost`], and the core treats each of their sources like any other
//! installed source. A source's requests and answers cross the boundary as the same
//! JSON that plugins use ([`Request`](noctra_plugin_api::Request) in,
//! [`CallResult`](noctra_plugin_api::CallResult) out).

use serde::{Deserialize, Serialize};

/// Page addresses of extension sources start with this, followed by the Mihon source
/// id and a `/`. Their images can only be loaded through the extension.
pub const PAGE_SCHEME: &str = "mihon-page://";

/// Versions of the extension API (Keiyoushi's `extensions-lib`) the app implements.
pub const SUPPORTED_LIBS: &[&str] = &["1.6"];

/// Runs Mihon extensions, implemented by the app. The core calls it from background
/// threads only, and every call may block on the network.
#[uniffi::export(with_foreign)]
pub trait ExtensionHost: Send + Sync {
    /// Downloads the APK at `apk_url`, checks that it is the extension `package_name` and
    /// that its signing certificate's SHA-256 (lowercase hex) is `signing_key`, then
    /// installs it in place of any older copy and loads it.
    fn install(&self, package_name: String, apk_url: String, signing_key: String) -> ExtensionInstall;
    /// Removes an installed extension's APK. Its settings stay, for a reinstall.
    fn uninstall(&self, package_name: String);
    /// Runs a JSON `Request` against source `source_id` (Mihon's numeric id) of an
    /// installed extension and returns a JSON `CallResult`.
    fn call(&self, package_name: String, source_id: String, request: String) -> String;
    /// The bytes of a page image (a `mihon-page://` address from `Pages`) or a cover,
    /// loaded with the source's own client.
    fn image(&self, package_name: String, source_id: String, url: String) -> ExtensionImage;
}

/// The result of [`ExtensionHost::install`].
#[derive(Debug, Clone, Default, uniffi::Record)]
pub struct ExtensionInstall {
    /// The installed version name, such as "1.6.1".
    pub version: String,
    pub sources: Vec<ExtensionSourceInfo>,
    /// Why it couldn't be installed, in words for the user. Set means nothing changed.
    pub error: Option<String>,
}

#[derive(Debug, Clone, Default, PartialEq, uniffi::Record)]
pub struct ExtensionSourceInfo {
    /// Mihon's numeric source id.
    pub id: String,
    pub name: String,
    pub lang: String,
    pub base_url: String,
    pub supports_latest: bool,
}

/// The result of [`ExtensionHost::image`].
#[derive(Debug, Clone, Default, uniffi::Record)]
pub struct ExtensionImage {
    pub bytes: Vec<u8>,
    /// Set when the image couldn't be loaded.
    pub error: Option<String>,
}

/// What the `site` column of an installed source holds for an extension's source.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExtensionRecord {
    /// The extension's package name.
    pub extension: String,
}

impl ExtensionRecord {
    /// Reads a `site` column; `None` for plugins and template copies.
    pub fn parse(site: Option<&str>) -> Option<Self> {
        serde_json::from_str(site?).ok()
    }
}

/// The Mihon source id in a `mihon-page://` address.
pub fn page_source(url: &str) -> Option<&str> {
    let rest = url.strip_prefix(PAGE_SCHEME)?;
    rest.split('/').next().filter(|id| !id.is_empty())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn records_tell_extensions_from_template_copies() {
        let json = serde_json::to_string(&ExtensionRecord { extension: "eu.kanade.x".into() }).unwrap();
        assert_eq!(ExtensionRecord::parse(Some(&json)).unwrap().extension, "eu.kanade.x");
        let site = r#"{"id":"mihon-1","name":"A","base_url":"https://a","lang":"en"}"#;
        assert_eq!(ExtensionRecord::parse(Some(site)), None);
        assert_eq!(ExtensionRecord::parse(None), None);
    }

    #[test]
    fn page_addresses_name_their_source() {
        assert_eq!(page_source("mihon-page://123/4?u=x"), Some("123"));
        assert_eq!(page_source("mihon-page:///4"), None);
        assert_eq!(page_source("https://x/1.jpg"), None);
    }
}
