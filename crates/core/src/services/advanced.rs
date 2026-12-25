//! Advanced tools: network options, image cache options and database upkeep.

use super::App;
use crate::error::{CoreError, Result};
use crate::model::ImageCacheOptions;
use crate::net::{DohProvider, NetworkOptions};
use std::time::Duration;

pub(crate) const KEY_USER_AGENT: &str = "network.user_agent";
pub(crate) const KEY_DOH: &str = "network.doh";
pub(crate) const KEY_TIMEOUT: &str = "network.timeout_secs";
/// Image cache size limit in MiB; 0 for no limit.
pub(crate) const KEY_CACHE_LIMIT_MB: &str = "cache.image_limit_mb";
/// Cached images unused for this many days are removed at startup; 0 keeps them.
pub(crate) const KEY_CACHE_MAX_AGE_DAYS: &str = "cache.image_max_age_days";
/// "true" empties the image cache every time the app starts.
pub(crate) const KEY_CACHE_CLEAR_ON_START: &str = "cache.clear_on_start";

/// The image cache limit when none is set.
pub const DEFAULT_IMAGE_CACHE_MB: u32 = 512;
/// Requests can be given at most this long.
const MAX_TIMEOUT_SECS: u32 = 600;
const MIB: u64 = 1024 * 1024;
const DAY: Duration = Duration::from_secs(86_400);

impl App {
    /// Applies the network settings stored in the database.
    pub(crate) fn load_network_options(&self) -> Result<()> {
        let options = NetworkOptions {
            user_agent: self.db.get_setting(KEY_USER_AGENT)?.unwrap_or_default(),
            doh: self.db.get_setting(KEY_DOH)?.as_deref().and_then(DohProvider::from_id),
            timeout_secs: self.db.get_setting(KEY_TIMEOUT)?.and_then(|v| v.parse().ok()).unwrap_or(0),
        };
        if let Err(e) = self.http.set_options(options) {
            // A setting that no longer works must not stop the app from starting.
            log::warn!("ignoring stored network settings: {e}");
        }
        Ok(())
    }

    /// Stores and applies network settings. `doh` is a provider id or empty for
    /// the system's DNS; `user_agent` is empty for the WebView's.
    pub fn set_network_options(&self, user_agent: &str, doh: &str) -> Result<()> {
        let user_agent = user_agent.trim();
        if reqwest::header::HeaderValue::from_str(user_agent).is_err() {
            return Err(CoreError::invalid("The user agent can only use plain text characters"));
        }
        let provider = match doh {
            "" => None,
            id => {
                Some(DohProvider::from_id(id).ok_or_else(|| CoreError::invalid(format!("Unknown DNS provider {id}")))?)
            }
        };
        let timeout_secs = self.http.options().timeout_secs;
        self.http.set_options(NetworkOptions { user_agent: user_agent.to_owned(), doh: provider, timeout_secs })?;
        self.db.set_setting(KEY_USER_AGENT, user_agent)?;
        self.db.set_setting(KEY_DOH, doh)
    }

    /// Stores and applies how long a request may take, in seconds; 0 for the default.
    pub fn set_network_timeout(&self, secs: u32) -> Result<()> {
        if secs > MAX_TIMEOUT_SECS {
            return Err(CoreError::invalid(format!("The timeout can be at most {MAX_TIMEOUT_SECS} seconds")));
        }
        self.http.set_options(NetworkOptions { timeout_secs: secs, ..self.http.options() })?;
        self.db.set_setting(KEY_TIMEOUT, &secs.to_string())
    }

    /// The stored image cache options, or the defaults.
    pub fn image_cache_options(&self) -> Result<ImageCacheOptions> {
        let number = |key: &str| -> Result<Option<u32>> { Ok(self.db.get_setting(key)?.and_then(|v| v.parse().ok())) };
        Ok(ImageCacheOptions {
            limit_mb: number(KEY_CACHE_LIMIT_MB)?.unwrap_or(DEFAULT_IMAGE_CACHE_MB),
            max_age_days: number(KEY_CACHE_MAX_AGE_DAYS)?.unwrap_or(0),
            clear_on_start: self.db.get_setting(KEY_CACHE_CLEAR_ON_START)?.as_deref() == Some("true"),
        })
    }

    /// Stores the image cache options and applies them now: the cache shrinks
    /// to a smaller limit and drops images unused for longer than the new age.
    pub fn set_image_cache_options(&self, options: ImageCacheOptions) -> Result<()> {
        self.db.set_setting(KEY_CACHE_LIMIT_MB, &options.limit_mb.to_string())?;
        self.db.set_setting(KEY_CACHE_MAX_AGE_DAYS, &options.max_age_days.to_string())?;
        self.db.set_setting(KEY_CACHE_CLEAR_ON_START, if options.clear_on_start { "true" } else { "false" })?;
        self.apply_image_cache_options(options, false);
        Ok(())
    }

    /// Applies the stored image cache options. At startup this also empties the
    /// cache if the user asked for that.
    pub(crate) fn load_image_cache_options(&self) -> Result<()> {
        let options = self.image_cache_options()?;
        self.apply_image_cache_options(options, true);
        Ok(())
    }

    fn apply_image_cache_options(&self, options: ImageCacheOptions, starting: bool) {
        let cache = self.http.image_cache();
        if starting && options.clear_on_start {
            cache.clear();
        }
        if options.max_age_days > 0 {
            let freed = cache.remove_unused_for(DAY * options.max_age_days);
            if freed > 0 {
                log::info!("image cache: removed {freed} bytes unused for {} days", options.max_age_days);
            }
        }
        cache.set_max_bytes(u64::from(options.limit_mb) * MIB);
    }

    /// Forgets every cookie, stored and in memory.
    pub fn clear_cookies(&self) -> Result<()> {
        self.db.clear_cookies()?;
        self.http.clear_cookies()
    }

    /// Removes series that were only browsed: not in the library, never read,
    /// with no downloads, tracking or categories. Returns how many were removed.
    pub fn clean_database(&self) -> Result<u32> {
        let removed = self.db.remove_unused_manga()?;
        self.db.vacuum()?;
        log::info!("database clean-up removed {removed} series");
        Ok(removed)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::CoreConfig;
    use std::sync::Arc;

    fn start(dir: &std::path::Path, rt: &tokio::runtime::Runtime) -> Arc<App> {
        let config = CoreConfig {
            data_dir: dir.join("data").to_string_lossy().into(),
            cache_dir: dir.join("cache").to_string_lossy().into(),
            app_version: "1.0.0".into(),
            update_repo: String::new(),
            default_plugin_repo: String::new(),
            default_theme_repo: String::new(),
            mal_client_id: String::new(),
            mal_redirect_uri: String::new(),
            anilist_client_id: String::new(),
            user_agent: "test".into(),
        };
        App::new(config, rt.handle().clone()).unwrap()
    }

    #[test]
    fn image_cache_options_are_kept_and_applied_at_startup() {
        let dir = tempfile::tempdir().unwrap();
        let rt = tokio::runtime::Runtime::new().unwrap();
        let app = start(dir.path(), &rt);
        let defaults = app.image_cache_options().unwrap();
        assert_eq!(
            defaults,
            ImageCacheOptions { limit_mb: DEFAULT_IMAGE_CACHE_MB, max_age_days: 0, clear_on_start: false }
        );
        assert_eq!(app.http.image_cache().max_bytes(), u64::from(DEFAULT_IMAGE_CACHE_MB) * MIB);

        let chosen = ImageCacheOptions { limit_mb: 0, max_age_days: 7, clear_on_start: true };
        app.set_image_cache_options(chosen).unwrap();
        assert_eq!(app.http.image_cache().max_bytes(), crate::net::UNLIMITED_CACHE);
        app.http.image_cache().put("https://example.com/a.jpg", &[1; 10]);
        // Setting the options doesn't clear the cache; the next start does.
        assert_eq!(app.http.image_cache().size(), 10);
        drop(app);

        let app = start(dir.path(), &rt);
        assert_eq!(app.image_cache_options().unwrap(), chosen);
        assert_eq!(app.http.image_cache().size(), 0);
    }

    #[test]
    fn timeout_is_kept_alongside_other_network_options() {
        let dir = tempfile::tempdir().unwrap();
        let rt = tokio::runtime::Runtime::new().unwrap();
        let app = start(dir.path(), &rt);
        app.set_network_timeout(120).unwrap();
        app.set_network_options("Custom/1.0", "quad9").unwrap();
        assert_eq!(app.http.options().timeout_secs, 120);
        assert!(app.set_network_timeout(10_000).is_err());
        drop(app);

        let app = start(dir.path(), &rt);
        let options = app.http.options();
        assert_eq!((options.timeout_secs, options.user_agent.as_str()), (120, "Custom/1.0"));
    }
}
