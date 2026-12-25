//! Application services: the use cases the UI calls, composed from the
//! lower layers (database, network, plugins, trackers). Each file covers one
//! feature area as an `impl App` block.

mod advanced;
mod backup;
mod browse;
mod data_folder;
mod device_sync;
mod downloads;
mod forecast;
mod library;
mod reader;
mod themes;

use crate::db::Database;
use crate::error::Result;
use crate::model::CoreConfig;
use crate::net::{DiskCache, Http};
use crate::plugins::{PluginManager, PluginRuntime};
use crate::tracker::Trackers;
use std::path::PathBuf;
use std::sync::{Arc, RwLock};

pub use browse::{Listing, MangaWithChapters};
pub use data_folder::DataFolder;
pub use device_sync::SyncHost;

const KEY_REPOS_SEEDED: &str = "plugins.default_repo_seeded";

pub struct App {
    pub config: CoreConfig,
    pub db: Arc<Database>,
    pub http: Arc<Http>,
    pub plugins: PluginManager,
    pub trackers: Trackers,
    /// Runtime for background work started from synchronous (FFI) calls.
    pub rt: tokio::runtime::Handle,
    /// Where downloads go while the user has a data folder set; private storage otherwise.
    data_folder: RwLock<Option<Arc<dyn DataFolder>>>,
    device_sync: device_sync::DeviceSync,
}

impl App {
    pub fn new(config: CoreConfig, rt: tokio::runtime::Handle) -> Result<Arc<Self>> {
        let data = PathBuf::from(&config.data_dir);
        let cache = PathBuf::from(&config.cache_dir);
        std::fs::create_dir_all(&data)?;

        let db = Arc::new(Database::open(&data.join("noctra.db"))?);
        let images = DiskCache::new(cache.join("images"))?;
        let http = Arc::new(Http::new(&config.user_agent, images)?);
        for (url, header) in db.all_cookies()? {
            if let Err(e) = http.set_cookies(&url, &header) {
                log::warn!("dropping stored cookies for {url}: {e}");
            }
        }

        let runtime = PluginRuntime::new(http.clone(), rt.clone());
        let plugins = PluginManager::new(db.clone(), http.clone(), runtime, data.join("plugins"))?;
        plugins.local.set_scratch_dir(cache.join("local"));
        let trackers = Trackers::new(
            db.clone(),
            http.clone(),
            config.mal_client_id.clone(),
            config.mal_redirect_uri.clone(),
            config.anilist_client_id.clone(),
        );

        let app = Arc::new(Self {
            config,
            db,
            http,
            plugins,
            trackers,
            rt,
            data_folder: RwLock::new(None),
            device_sync: Default::default(),
        });
        app.load_network_options()?;
        app.load_image_cache_options()?;
        app.seed_default_repo()?;
        app.seed_default_theme_repo()?;
        Ok(app)
    }

    /// Adds the official repository once, on first launch. Users may remove it.
    fn seed_default_repo(&self) -> Result<()> {
        let url = self.config.default_plugin_repo.trim();
        if url.is_empty() || self.db.get_setting(KEY_REPOS_SEEDED)?.is_some() {
            return Ok(());
        }
        self.db.upsert_repo(url, "Noctra plugins")?;
        self.db.set_setting(KEY_REPOS_SEEDED, "1")
    }

    /// Stores cookies obtained in the WebView (e.g. after an anti-bot check).
    pub fn set_cookies(&self, url: &str, header: &str) -> Result<()> {
        self.http.set_cookies(url, header)?;
        self.db.save_cookies(url, header)
    }
}
