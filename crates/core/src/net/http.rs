//! The single HTTP client shared by plugins, image loading, trackers and the updater.
//!
//! * TLS is rustls with the bundled Mozilla root store, so no Android-specific
//!   certificate plumbing is needed.
//! * One cookie jar is shared by every request. Cookies solved in the app's
//!   WebView are added with [`Http::set_cookies`] and persisted by the caller.
//! * When a page answers with an anti-bot challenge (Cloudflare and similar),
//!   a GET is retried through the app's [`BrowserFetcher`] (a hidden WebView).
//!   If that is unavailable or fails, the result is [`PluginError::Challenge`],
//!   which the UI turns into a "verify in browser" action.

use super::DiskCache;
use super::doh::{DohProvider, DohResolver};
use crate::error::{CoreError, Result};
use crate::model::BrowserFetcher;
use noctra_plugin_api::{HttpRequest, HttpResponse, PluginError};
use reqwest::cookie::Jar;
use reqwest::header::{HeaderMap, HeaderName, HeaderValue};
use std::collections::HashMap;
use std::sync::{Arc, Mutex, RwLock};
use std::time::{Duration, Instant};
use url::Url;

/// How long a page loaded through the browser is reused. A series page is
/// usually requested twice in a row (details, then chapters).
const BROWSER_PAGE_TTL: Duration = Duration::from_secs(120);

/// How long a site section that answered with a challenge goes straight to
/// the browser, skipping a direct request that would be challenged again.
const CHALLENGED_SECTION_TTL: Duration = Duration::from_secs(15 * 60);

/// Settings that change how requests are made. Changing them rebuilds the client.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct NetworkOptions {
    /// User agent to send instead of the WebView's; empty for the WebView's.
    pub user_agent: String,
    /// DNS over HTTPS resolver, or None for the system's DNS.
    pub doh: Option<DohProvider>,
    /// Longest a request may take, in seconds; 0 for [`DEFAULT_TIMEOUT_SECS`].
    pub timeout_secs: u32,
}

/// How long a request may take when no other limit is set.
pub const DEFAULT_TIMEOUT_SECS: u32 = 60;

pub struct Http {
    client: RwLock<reqwest::Client>,
    jar: RwLock<Arc<Jar>>,
    /// The WebView's user agent, used when no custom one is set.
    default_user_agent: String,
    options: RwLock<NetworkOptions>,
    /// Data saver image quality (1-100), or 0 when pages load as the site sends them.
    data_saver_quality: std::sync::atomic::AtomicU8,
    images: DiskCache,
    browser: RwLock<Option<Arc<dyn BrowserFetcher>>>,
    browser_pages: Mutex<HashMap<String, (Instant, String)>>,
    /// One browser load at a time, so concurrent requests for a page share it.
    browser_lock: tokio::sync::Mutex<()>,
    /// Site sections (`host/first-path-segment`) recently seen behind a challenge.
    challenged: Mutex<HashMap<String, Instant>>,
}

impl Http {
    pub fn new(user_agent: &str, image_cache: DiskCache) -> Result<Self> {
        let jar = Arc::new(Jar::default());
        let options = NetworkOptions::default();
        let client = build_client(user_agent, &options, jar.clone())?;
        Ok(Self {
            client: RwLock::new(client),
            jar: RwLock::new(jar),
            default_user_agent: user_agent.to_owned(),
            options: RwLock::new(options),
            data_saver_quality: std::sync::atomic::AtomicU8::new(0),
            images: image_cache,
            browser: RwLock::new(None),
            browser_pages: Mutex::new(HashMap::new()),
            browser_lock: tokio::sync::Mutex::new(()),
            challenged: Mutex::new(HashMap::new()),
        })
    }

    /// Lets challenged GET requests be retried in a real browser.
    pub fn set_browser_fetcher(&self, fetcher: Arc<dyn BrowserFetcher>) {
        *self.browser.write().unwrap_or_else(|e| e.into_inner()) = Some(fetcher);
    }

    /// The current client. Cheap to clone; a request keeps using the client it
    /// started with even if the settings change meanwhile.
    pub fn client(&self) -> reqwest::Client {
        self.client.read().unwrap_or_else(|e| e.into_inner()).clone()
    }

    /// The user agent requests are sent with (and the WebView should use).
    pub fn user_agent(&self) -> String {
        effective_user_agent(&self.default_user_agent, &self.options.read().unwrap_or_else(|e| e.into_inner()))
    }

    /// The WebView's own user agent.
    pub fn default_user_agent(&self) -> &str {
        &self.default_user_agent
    }

    /// The network settings in use.
    pub fn options(&self) -> NetworkOptions {
        self.options.read().unwrap_or_else(|e| e.into_inner()).clone()
    }

    /// Applies new network settings. Cookies are kept.
    pub fn set_options(&self, options: NetworkOptions) -> Result<()> {
        let mut current = self.options.write().unwrap_or_else(|e| e.into_inner());
        if *current == options {
            return Ok(());
        }
        let jar = self.jar.read().unwrap_or_else(|e| e.into_inner()).clone();
        let client = build_client(&self.default_user_agent, &options, jar)?;
        *self.client.write().unwrap_or_else(|e| e.into_inner()) = client;
        *current = options;
        Ok(())
    }

    /// Forgets every cookie, including ones loaded at startup.
    pub fn clear_cookies(&self) -> Result<()> {
        let jar = Arc::new(Jar::default());
        let options = self.options.read().unwrap_or_else(|e| e.into_inner()).clone();
        let client = build_client(&self.default_user_agent, &options, jar.clone())?;
        *self.jar.write().unwrap_or_else(|e| e.into_inner()) = jar;
        *self.client.write().unwrap_or_else(|e| e.into_inner()) = client;
        Ok(())
    }

    pub fn image_cache(&self) -> &DiskCache {
        &self.images
    }

    /// Adds cookies from a `Cookie`-style header (`a=1; b=2`) for `url`'s
    /// domain and its subdomains.
    pub fn set_cookies(&self, url: &str, header: &str) -> Result<()> {
        let url = Url::parse(url).map_err(|e| CoreError::Network { reason: format!("bad url: {e}") })?;
        let domain = url.host_str().unwrap_or_default().trim_start_matches("www.").to_owned();
        for pair in header.split(';').map(str::trim).filter(|p| p.contains('=')) {
            self.jar
                .read()
                .unwrap_or_else(|e| e.into_inner())
                .add_cookie_str(&format!("{pair}; Domain={domain}; Path=/"), &url);
        }
        Ok(())
    }

    /// Executes a plugin's request. Never fails with a Rust error: problems are
    /// reported to the plugin as a [`PluginError`].
    pub async fn execute(&self, req: &HttpRequest) -> Result<HttpResponse, PluginError> {
        let method = reqwest::Method::from_bytes(req.method.as_bytes())
            .map_err(|_| PluginError::other(format!("bad method {}", req.method)))?;
        let is_get = method == reqwest::Method::GET;
        if is_get
            && self.recently_challenged(&req.url)
            && let Some(body) = self.fetch_in_browser(&req.url).await
        {
            return Ok(HttpResponse { status: 200, url: req.url.clone(), headers: Vec::new(), body });
        }
        let mut builder = self.client().request(method, &req.url).headers(to_header_map(&req.headers));
        if let Some(body) = &req.body {
            builder = builder.body(body.clone());
        }
        let res = builder.send().await.map_err(network_error)?;
        let status = res.status().as_u16();
        let url = res.url().to_string();
        let headers = res
            .headers()
            .iter()
            .filter_map(|(k, v)| Some((k.as_str().to_owned(), v.to_str().ok()?.to_owned())))
            .collect::<Vec<_>>();
        let body = res.text().await.map_err(network_error)?;
        if is_challenge(status, &headers, &body) {
            self.mark_challenged(&req.url);
            if is_get && let Some(body) = self.fetch_in_browser(&url).await {
                return Ok(HttpResponse { status: 200, url, headers: Vec::new(), body });
            }
            return Err(PluginError::Challenge { url });
        }
        Ok(HttpResponse { status, url, headers, body })
    }

    fn recently_challenged(&self, url: &str) -> bool {
        let Some(section) = site_section(url) else { return false };
        let mut map = self.challenged.lock().unwrap_or_else(|e| e.into_inner());
        map.retain(|_, at| at.elapsed() < CHALLENGED_SECTION_TTL);
        map.contains_key(&section)
    }

    fn mark_challenged(&self, url: &str) {
        if let Some(section) = site_section(url) {
            self.challenged.lock().unwrap_or_else(|e| e.into_inner()).insert(section, Instant::now());
        }
    }

    fn cached_browser_page(&self, url: &str) -> Option<String> {
        let mut pages = self.browser_pages.lock().unwrap_or_else(|e| e.into_inner());
        pages.retain(|_, (at, _)| at.elapsed() < BROWSER_PAGE_TTL);
        pages.get(url).map(|(_, html)| html.clone())
    }

    /// Loads `url` in the app's browser, reusing a recent copy if there is one.
    async fn fetch_in_browser(&self, url: &str) -> Option<String> {
        if let Some(html) = self.cached_browser_page(url) {
            return Some(html);
        }
        let fetcher = self.browser.read().unwrap_or_else(|e| e.into_inner()).clone()?;
        // A request that waited here may find the page another one just loaded.
        let _turn = self.browser_lock.lock().await;
        if let Some(html) = self.cached_browser_page(url) {
            return Some(html);
        }
        let target = url.to_owned();
        // The app's implementation blocks while the page loads.
        let html = tokio::task::spawn_blocking(move || fetcher.fetch_html(target)).await.ok()??;
        if is_challenge(403, &[], &html) {
            return None;
        }
        self.browser_pages
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .insert(url.to_owned(), (Instant::now(), html.clone()));
        Some(html)
    }

    /// Turns image compression on (`quality` 1-100) or off (0). See [`Http::image_saving_data`].
    pub fn set_data_saver(&self, quality: u8) {
        self.data_saver_quality.store(quality.min(100), std::sync::atomic::Ordering::Relaxed);
    }

    /// Like [`Http::image`], but while the data saver is on, the image is first
    /// fetched recompressed (WebP, at most `max_width` pixels wide) through the
    /// public wsrv.nl image service. Images it can't get, such as ones a site
    /// only serves with its own Referer, are loaded directly instead.
    pub async fn image_saving_data(&self, url: &str, headers: &[(String, String)], max_width: u32) -> Result<Vec<u8>> {
        let quality = self.data_saver_quality.load(std::sync::atomic::Ordering::Relaxed);
        // A full-quality copy already on the device costs nothing.
        if quality > 0
            && let Some(bytes) = self.images.get(url)
        {
            return Ok(bytes);
        }
        if quality > 0
            && (url.starts_with("https://") || url.starts_with("http://"))
            && let Some(proxied) = data_saver_url(url, quality, max_width)
        {
            match self.image(&proxied, &[]).await {
                Ok(bytes) => return Ok(bytes),
                Err(e) => log::info!("data saver couldn't get {url}, loading it directly: {e}"),
            }
        }
        self.image(url, headers).await
    }

    /// Downloads an image (cover or page), using the disk cache.
    pub async fn image(&self, url: &str, headers: &[(String, String)]) -> Result<Vec<u8>> {
        if let Some(bytes) = self.images.get(url) {
            return Ok(bytes);
        }
        let res = self.client().get(url).headers(to_header_map(headers)).send().await?;
        let status = res.status().as_u16();
        let final_url = res.url().to_string();
        let is_html = res
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .is_some_and(|v| v.contains("text/html"));
        let challenge_header = res.headers().get("cf-mitigated").is_some();
        let bytes = res.bytes().await?.to_vec();
        if (is_html && matches!(status, 403 | 429 | 503)) || challenge_header {
            return Err(CoreError::Challenge { url: final_url });
        }
        if !(200..300).contains(&status) {
            return Err(CoreError::Network { reason: format!("{url} returned {status}") });
        }
        self.images.put(url, &bytes);
        Ok(bytes)
    }
}

/// The wsrv.nl address of `url` recompressed to WebP at `quality`, no wider than `max_width`.
fn data_saver_url(url: &str, quality: u8, max_width: u32) -> Option<String> {
    let mut proxied = Url::parse("https://wsrv.nl/").ok()?;
    proxied
        .query_pairs_mut()
        .append_pair("url", url)
        .append_pair("output", "webp")
        .append_pair("q", &quality.to_string())
        .append_pair("w", &max_width.to_string())
        // Never enlarge, and keep animated images' first frame only.
        .append_pair("we", "")
        .append_pair("n", "1");
    Some(proxied.into())
}

fn effective_user_agent(default: &str, options: &NetworkOptions) -> String {
    let custom = options.user_agent.trim();
    if custom.is_empty() { default.to_owned() } else { custom.to_owned() }
}

fn build_client(default_user_agent: &str, options: &NetworkOptions, jar: Arc<Jar>) -> Result<reqwest::Client> {
    let timeout_secs = u64::from(if options.timeout_secs == 0 { DEFAULT_TIMEOUT_SECS } else { options.timeout_secs });
    let mut builder = reqwest::Client::builder()
        .tls_backend_preconfigured(tls_config())
        .user_agent(effective_user_agent(default_user_agent, options))
        .cookie_provider(jar)
        .connect_timeout(Duration::from_secs(15.min(timeout_secs)))
        .timeout(Duration::from_secs(timeout_secs))
        .pool_idle_timeout(Duration::from_secs(90));
    if let Some(provider) = options.doh {
        builder = builder.dns_resolver(DohResolver::new(provider, tls_config())?);
    }
    Ok(builder.build()?)
}

// ring instead of aws-lc-rs: it cross-compiles for every Android ABI with just
// the NDK (no cmake/NASM). Its default provider is deprecated only because it
// lacks post-quantum key exchange, which reading manga does not need.
#[allow(deprecated)]
fn tls_config() -> rustls::ClientConfig {
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let roots = rustls::RootCertStore { roots: webpki_roots::TLS_SERVER_ROOTS.to_vec() };
    let mut config = rustls::ClientConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .expect("ring supports the default protocol versions")
        .with_root_certificates(roots)
        .with_no_client_auth();
    config.alpn_protocols = vec![b"h2".to_vec(), b"http/1.1".to_vec()];
    config
}

fn to_header_map(headers: &[(String, String)]) -> HeaderMap {
    headers
        .iter()
        .filter_map(|(k, v)| Some((HeaderName::from_bytes(k.as_bytes()).ok()?, HeaderValue::from_str(v).ok()?)))
        .collect()
}

fn network_error(e: reqwest::Error) -> PluginError {
    PluginError::Http { status: e.status().map(|s| s.as_u16()), message: e.to_string() }
}

/// Recognises interstitial bot-check pages from the usual providers.
/// `host/first-path-segment` (e.g. `asurascans.com/comics`): the unit a
/// challenge is remembered for. Sites usually protect sections, not single pages.
fn site_section(url: &str) -> Option<String> {
    let url = Url::parse(url).ok()?;
    let first = url.path_segments().and_then(|mut s| s.next()).unwrap_or_default();
    Some(format!("{}/{first}", url.host_str()?))
}

pub(crate) fn is_challenge(status: u16, headers: &[(String, String)], body: &str) -> bool {
    let header = |name: &str| headers.iter().find(|(k, _)| k.eq_ignore_ascii_case(name)).map(|(_, v)| v.as_str());
    if header("cf-mitigated") == Some("challenge") {
        return true;
    }
    if !matches!(status, 403 | 429 | 503) {
        return false;
    }
    // Cloudflare's own error pages for blocked or unchecked visitors are HTML
    // from its servers; the site's real 403s and 503s come from the site.
    let from_cloudflare = header("server").is_some_and(|s| s.to_ascii_lowercase().starts_with("cloudflare"));
    let html = header("content-type").is_some_and(|t| t.contains("text/html"));
    if from_cloudflare && html && matches!(status, 403 | 503) {
        return true;
    }
    let head = &body[..floor_char_boundary(body, 8192)];
    [
        "<title>Just a moment...</title>",
        "challenges.cloudflare.com",
        "cdn-cgi/challenge-platform",
        "_cf_chl_opt",
        "cf-browser-verification",
        "cf-turnstile",
        "Attention Required! | Cloudflare",
        "DDoS-Guard",
    ]
    .iter()
    .any(|marker| head.contains(marker))
}

/// The largest char boundary at or below `at`, so slicing never splits a character.
fn floor_char_boundary(s: &str, at: usize) -> usize {
    let mut i = at.min(s.len());
    while !s.is_char_boundary(i) {
        i -= 1;
    }
    i
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn data_saver_url_encodes_the_page_address() {
        let u = data_saver_url("https://cdn.example.com/a b/1.jpg?x=1&y=2", 60, 1080).unwrap();
        assert_eq!(
            u,
            "https://wsrv.nl/?url=https%3A%2F%2Fcdn.example.com%2Fa+b%2F1.jpg%3Fx%3D1%26y%3D2&output=webp&q=60&w=1080&we=&n=1"
        );
    }

    #[test]
    fn custom_user_agent_replaces_the_webview_one() {
        let dir = tempfile::tempdir().unwrap();
        let http = Http::new("WebView UA", DiskCache::new(dir.path().to_path_buf()).unwrap()).unwrap();
        assert_eq!(http.user_agent(), "WebView UA");
        http.set_options(NetworkOptions {
            user_agent: "Custom/1.0".into(),
            doh: Some(DohProvider::Quad9),
            timeout_secs: 0,
        })
        .unwrap();
        assert_eq!(http.user_agent(), "Custom/1.0");
        http.set_options(NetworkOptions { user_agent: "  ".into(), doh: None, timeout_secs: 0 }).unwrap();
        assert_eq!(http.user_agent(), "WebView UA");
        http.clear_cookies().unwrap();
    }

    #[test]
    fn detects_cloudflare_interstitial() {
        let body = "<!DOCTYPE html><html><head><title>Just a moment...</title>";
        assert!(is_challenge(403, &[], body));
        assert!(!is_challenge(200, &[], body), "normal pages that mention it are fine");
        assert!(is_challenge(200, &[("CF-Mitigated".into(), "challenge".into())], ""));
        assert!(!is_challenge(404, &[], "<title>Not found</title>"));
    }

    #[test]
    fn detects_cloudflare_block_pages_by_server() {
        let cf = |status| {
            is_challenge(
                status,
                &[("Server".into(), "cloudflare".into()), ("Content-Type".into(), "text/html; charset=UTF-8".into())],
                "<html>…</html>",
            )
        };
        assert!(cf(403));
        assert!(cf(503));
        assert!(!cf(404));
        let json_403 = [("server".into(), "cloudflare".into()), ("content-type".into(), "application/json".into())];
        assert!(!is_challenge(403, &json_403, "{}"), "an API's own refusal is not a check");
        assert!(is_challenge(403, &[], "<script src=\"/cdn-cgi/challenge-platform/h/b/orchestrate\"></script>"));
    }

    #[test]
    fn long_bodies_are_cut_on_a_character_boundary() {
        let body = "é".repeat(5000);
        assert!(!is_challenge(503, &[], &body));
    }

    #[test]
    fn challenges_are_remembered_per_section() {
        assert_eq!(
            site_section("https://asurascans.com/comics/x-1/chapter/2").as_deref(),
            Some("asurascans.com/comics")
        );
        assert_eq!(site_section("https://asurascans.com/").as_deref(), Some("asurascans.com/"));
        assert_eq!(site_section("not a url"), None);
    }
}
