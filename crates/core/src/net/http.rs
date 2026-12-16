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

pub struct Http {
    client: reqwest::Client,
    jar: Arc<Jar>,
    user_agent: String,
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
        let client = reqwest::Client::builder()
            .tls_backend_preconfigured(tls_config())
            .user_agent(user_agent)
            .cookie_provider(jar.clone())
            .connect_timeout(Duration::from_secs(15))
            .timeout(Duration::from_secs(60))
            .pool_idle_timeout(Duration::from_secs(90))
            .build()?;
        Ok(Self {
            client,
            jar,
            user_agent: user_agent.to_owned(),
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

    pub fn client(&self) -> &reqwest::Client {
        &self.client
    }

    pub fn user_agent(&self) -> &str {
        &self.user_agent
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
            self.jar.add_cookie_str(&format!("{pair}; Domain={domain}; Path=/"), &url);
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
        let mut builder = self.client.request(method, &req.url).headers(to_header_map(&req.headers));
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

    /// Downloads an image (cover or page), using the disk cache.
    pub async fn image(&self, url: &str, headers: &[(String, String)]) -> Result<Vec<u8>> {
        if let Some(bytes) = self.images.get(url) {
            return Ok(bytes);
        }
        let res = self.client.get(url).headers(to_header_map(headers)).send().await?;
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
    let head = &body[..body.len().min(4096)];
    ["<title>Just a moment...</title>", "challenges.cloudflare.com", "cf-browser-verification", "DDoS-Guard"]
        .iter()
        .any(|marker| head.contains(marker))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn detects_cloudflare_interstitial() {
        let body = "<!DOCTYPE html><html><head><title>Just a moment...</title>";
        assert!(is_challenge(403, &[], body));
        assert!(!is_challenge(200, &[], body), "normal pages that mention it are fine");
        assert!(is_challenge(200, &[("CF-Mitigated".into(), "challenge".into())], ""));
        assert!(!is_challenge(404, &[], "<title>Not found</title>"));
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
