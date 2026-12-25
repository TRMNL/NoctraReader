//! The FFI surface: one object, [`NoctraCore`], exported to Kotlin through UniFFI.
//!
//! Every method is a thin delegation to [`App`]. Async methods run on the
//! core's own Tokio runtime and surface in Kotlin as `suspend` functions.
//! Synchronous methods only touch the local database: they are fast, but
//! the app still calls them off the main thread.

use crate::db::MigrationResult;
use crate::error::Result;
use crate::imaging;
use crate::model::*;
use crate::plugins::extensions::ExtensionHost;
use crate::plugins::local::LocalStorage;
use crate::services::{App, DataFolder, MangaWithChapters, SyncHost};
use std::future::Future;
use std::path::PathBuf;
use std::sync::Arc;

pub use crate::services::Listing;

#[derive(uniffi::Object)]
pub struct NoctraCore {
    rt: tokio::runtime::Runtime,
    app: Arc<App>,
}

impl NoctraCore {
    /// Runs `f` on the core runtime and awaits it from any executor.
    async fn run<T, F, Fut>(&self, f: F) -> Result<T>
    where
        T: Send + 'static,
        F: FnOnce(Arc<App>) -> Fut,
        Fut: Future<Output = Result<T>> + Send + 'static,
    {
        self.rt.spawn(f(self.app.clone())).await?
    }
}

#[uniffi::export]
impl NoctraCore {
    #[uniffi::constructor]
    pub fn new(config: CoreConfig) -> Result<Arc<Self>> {
        init_logging();
        let rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(4)
            .thread_name("noctra-core")
            .enable_all()
            .build()?;
        let app = App::new(config, rt.handle().clone())?;
        log::info!("core started");
        Ok(Arc::new(Self { rt, app }))
    }

    // ---------------------------------------------------------------- plugins

    pub fn plugin_repos(&self) -> Result<Vec<PluginRepo>> {
        self.app.plugins.repos()
    }

    pub async fn add_plugin_repo(&self, url: String) -> Result<PluginRepo> {
        self.run(move |app| async move { app.plugins.add_repo(&url).await }).await
    }

    pub fn remove_plugin_repo(&self, url: String) -> Result<()> {
        self.app.plugins.remove_repo(&url)
    }

    pub async fn plugin_catalog(&self) -> Result<PluginCatalog> {
        self.run(|app| async move { app.plugins.catalog().await }).await
    }

    pub async fn install_plugin(&self, repo_url: String, plugin_id: String) -> Result<SourceItem> {
        self.run(move |app| async move { app.plugins.install(&repo_url, &plugin_id).await }).await
    }

    pub fn uninstall_plugin(&self, plugin_id: String) -> Result<()> {
        self.app.plugins.uninstall(&plugin_id)
    }

    pub fn sources(&self) -> Result<Vec<SourceItem>> {
        self.app.plugins.sources()
    }

    // ---------------------------------------------------------------- browse

    pub async fn browse(&self, source_id: String, listing: Listing, page: u32) -> Result<MangaCardPage> {
        self.run(move |app| async move { app.browse(&source_id, listing, page).await }).await
    }

    pub async fn search(&self, source_id: String, query: String, page: u32) -> Result<MangaCardPage> {
        self.run(move |app| async move { app.search(&source_id, &query, page).await }).await
    }

    /// A search with filter choices; an empty query lists what the filters match.
    pub async fn filtered_search(
        &self,
        source_id: String,
        query: String,
        filters: Vec<FilterSelection>,
        page: u32,
    ) -> Result<MangaCardPage> {
        self.run(move |app| async move { app.filtered_search(&source_id, &query, &filters, page).await }).await
    }

    /// The search filters a source offers; empty when it has none.
    pub async fn source_filters(&self, source_id: String) -> Result<Vec<SourceFilter>> {
        self.run(move |app| async move { app.source_filters(&source_id).await }).await
    }

    pub fn open_manga(&self, card: MangaCard) -> Result<Manga> {
        self.app.open_manga(&card)
    }

    pub fn manga(&self, manga_id: i64) -> Result<MangaWithChapters> {
        self.app.manga_with_chapters(manga_id)
    }

    pub async fn refresh_manga(&self, manga_id: i64) -> Result<MangaWithChapters> {
        self.run(move |app| async move { app.refresh_manga(manga_id).await }).await
    }

    // ---------------------------------------------------------------- library

    pub fn library(&self, sort: LibrarySort, query: Option<String>) -> Result<Vec<LibraryItem>> {
        self.app.db.library(sort, query.as_deref())
    }

    pub fn set_in_library(&self, manga_id: i64, in_library: bool) -> Result<Manga> {
        self.app.set_in_library(manga_id, in_library)
    }

    /// Library entries that look like the same series as `manga_id` (same
    /// title, usually from another source). Checked before adding it.
    pub fn library_duplicates(&self, manga_id: i64) -> Result<Vec<LibraryDuplicate>> {
        self.app.library_duplicates(manga_id)
    }

    /// Moves `from_manga_id` to `to_manga_id`, a series already opened (e.g.
    /// the one whose page is showing), like `migrate_manga`.
    pub async fn migrate_manga_into(
        &self,
        from_manga_id: i64,
        to_manga_id: i64,
        keep_old: bool,
    ) -> Result<MigrationResult> {
        self.run(move |app| async move { app.migrate_manga_into(from_manga_id, to_manga_id, keep_old).await }).await
    }

    /// Library categories in the user's order.
    pub fn categories(&self) -> Result<Vec<Category>> {
        self.app.db.categories()
    }

    pub fn create_category(&self, name: String) -> Result<Category> {
        self.app.db.create_category(&name)
    }

    pub fn rename_category(&self, category_id: i64, name: String) -> Result<()> {
        self.app.db.rename_category(category_id, &name)
    }

    /// Deletes a category; its series stay in the library.
    pub fn delete_category(&self, category_id: i64) -> Result<()> {
        self.app.db.delete_category(category_id)
    }

    /// Saves the order of the categories (all their ids, in the new order).
    pub fn reorder_categories(&self, category_ids: Vec<i64>) -> Result<()> {
        self.app.db.reorder_categories(&category_ids)
    }

    /// The categories a series is in.
    pub fn manga_categories(&self, manga_id: i64) -> Result<Vec<i64>> {
        self.app.db.manga_categories(manga_id)
    }

    /// Puts each series in exactly these categories (none when empty).
    pub fn set_manga_categories(&self, manga_ids: Vec<i64>, category_ids: Vec<i64>) -> Result<()> {
        self.app.db.set_manga_categories(&manga_ids, &category_ids)
    }

    /// Moves a series to `target` on another source, keeping reading progress,
    /// history and tracking. `keep_old` leaves the old entry in the library.
    pub async fn migrate_manga(
        &self,
        from_manga_id: i64,
        target: MangaCard,
        keep_old: bool,
    ) -> Result<MigrationResult> {
        self.run(move |app| async move { app.migrate_manga(from_manga_id, &target, keep_old).await }).await
    }

    /// Checks the library for new chapters. With `skip_completed`, series their source
    /// marks as completed are not checked.
    pub async fn update_library(&self, skip_completed: bool) -> Result<LibraryUpdateResult> {
        self.run(move |app| async move { app.update_library(skip_completed).await }).await
    }

    /// The chapter "Continue reading" should open.
    pub fn next_chapter(&self, manga_id: i64) -> Result<Option<Chapter>> {
        self.app.db.next_chapter(manga_id)
    }

    /// When the next chapter will probably come out, or `None` when there is
    /// no reasonable guess (finished series, too few dated chapters, no rhythm).
    pub fn release_forecast(&self, manga_id: i64) -> Result<Option<ReleaseForecast>> {
        self.app.release_forecast(manga_id)
    }

    // -------------------------------------------------------- page bookmarks

    /// Bookmarks a page (0-based), or changes the note of the bookmark already on it.
    pub fn save_page_bookmark(&self, chapter_id: i64, page: u32, note: String) -> Result<PageBookmark> {
        self.app.db.save_page_bookmark(chapter_id, page, &note)
    }

    pub fn delete_page_bookmark(&self, bookmark_id: i64) -> Result<()> {
        self.app.db.delete_page_bookmark(bookmark_id)
    }

    /// A series' page bookmarks in reading order.
    pub fn page_bookmarks(&self, manga_id: i64) -> Result<Vec<PageBookmark>> {
        self.app.db.page_bookmarks(manga_id)
    }

    pub fn chapter_page_bookmarks(&self, chapter_id: i64) -> Result<Vec<PageBookmark>> {
        self.app.db.chapter_page_bookmarks(chapter_id)
    }

    // ---------------------------------------------------------------- reader

    pub fn chapter(&self, chapter_id: i64) -> Result<Chapter> {
        self.app.db.chapter(chapter_id)
    }

    pub async fn chapter_pages(&self, chapter_id: i64) -> Result<Vec<PageRef>> {
        self.run(move |app| async move { app.chapter_pages(chapter_id).await }).await
    }

    pub async fn render_page(&self, page: PageRef, options: PageRenderOptions) -> Result<RenderedPage> {
        self.run(move |app| async move { app.render_page(&page, options).await }).await
    }

    /// A page's encoded image, for apps that decode with the platform's codecs.
    pub async fn page_bytes(&self, page: PageRef) -> Result<Vec<u8>> {
        self.run(move |app| async move { app.page_bytes(&page).await }).await
    }

    /// Margins to trim from an RGBA preview of a page (see [`crate::imaging::content_bounds`]).
    pub fn content_bounds(&self, rgba: Vec<u8>, width: u32, height: u32) -> Result<Option<PixelRect>> {
        imaging::content_bounds(&rgba, width, height)
    }

    /// The accent colour of a cover image (`0xAARRGGBB`), or `None` when the
    /// cover has too little colour. Uses the cached image when there is one.
    pub async fn cover_accent(&self, url: String, source_id: Option<String>) -> Result<Option<u32>> {
        self.run(move |app| async move {
            let bytes = app.image_bytes(&url, source_id.as_deref()).await?;
            tokio::task::spawn_blocking(move || imaging::accent_color(&bytes)).await?
        })
        .await
    }

    pub async fn image_bytes(&self, url: String, source_id: Option<String>) -> Result<Vec<u8>> {
        self.run(move |app| async move { app.image_bytes(&url, source_id.as_deref()).await }).await
    }

    // -------------------------------------------------------------- downloads

    /// Saves one page for offline reading (skipped when already saved).
    pub async fn download_page(&self, chapter_id: i64, page: PageRef) -> Result<()> {
        self.run(move |app| async move { app.download_page(chapter_id, &page).await }).await
    }

    /// Marks a chapter downloaded once all its pages are saved.
    pub fn finish_download(&self, chapter_id: i64, pages: Vec<PageRef>) -> Result<()> {
        self.app.finish_download(chapter_id, &pages)
    }

    pub fn delete_downloads(&self, chapter_ids: Vec<i64>) -> Result<()> {
        self.app.delete_downloads(&chapter_ids)
    }

    pub fn delete_all_downloads(&self) -> Result<()> {
        self.app.delete_all_downloads()
    }

    pub fn downloads_size(&self) -> u64 {
        self.app.downloads_size()
    }

    // ------------------------------------------------------------ data folder

    /// Sends downloads to the user's data folder from now on, or back to private
    /// storage with `None`. Call right after creating the core when one is set.
    pub fn set_data_folder(&self, folder: Option<Arc<dyn DataFolder>>) {
        self.app.set_data_folder(folder);
    }

    /// Writes the library, settings and the rest to the data folder.
    pub fn save_to_data_folder(&self) -> Result<()> {
        self.app.save_to_data_folder()
    }

    /// What the data folder holds from an earlier install, if anything.
    pub fn data_folder_backup(&self) -> Result<Option<DataFolderBackup>> {
        self.app.data_folder_backup()
    }

    /// Restores the data folder's library and settings (merging) and its downloads.
    pub async fn restore_from_data_folder(&self) -> Result<BackupSummary> {
        self.run(move |app| async move { app.restore_from_data_folder().await }).await
    }

    /// Picks up downloads in the data folder that the library doesn't know about.
    pub fn relink_downloads(&self) -> Result<u32> {
        self.app.relink_downloads()
    }

    /// Moves chapters downloaded to private storage into the data folder.
    pub fn move_downloads_to_data_folder(&self) -> Result<u32> {
        self.app.move_downloads_to_data_folder()
    }

    // ------------------------------------------------------------------ themes

    pub fn theme_repos(&self) -> Result<Vec<ThemeRepo>> {
        self.app.theme_repos()
    }

    pub async fn add_theme_repo(&self, url: String) -> Result<ThemeRepo> {
        self.run(move |app| async move { app.add_theme_repo(&url).await }).await
    }

    pub fn remove_theme_repo(&self, url: String) -> Result<()> {
        self.app.remove_theme_repo(&url)
    }

    pub async fn theme_catalog(&self) -> Result<ThemeCatalog> {
        self.run(move |app| async move { app.theme_catalog().await }).await
    }

    pub async fn install_theme(&self, repo_url: String, theme_id: String) -> Result<InstalledTheme> {
        self.run(move |app| async move { app.install_theme(&repo_url, &theme_id).await }).await
    }

    /// Validates and installs a theme file the user picked.
    pub fn import_theme(&self, json: String) -> Result<InstalledTheme> {
        self.app.import_theme(&json)
    }

    pub fn uninstall_theme(&self, theme_id: String) -> Result<()> {
        self.app.uninstall_theme(&theme_id)
    }

    pub fn installed_themes(&self) -> Result<Vec<InstalledTheme>> {
        self.app.installed_themes()
    }

    // ------------------------------------------------------------------ backup

    /// The library, progress, tracks, repositories, themes and settings as JSON.
    pub fn export_backup(&self) -> Result<String> {
        self.app.export_backup()
    }

    pub async fn import_backup(&self, json: String) -> Result<BackupSummary> {
        self.run(move |app| async move { app.import_backup(&json).await }).await
    }

    /// Recently read series (their latest chapter), newest first.
    pub fn history(&self, limit: u32) -> Result<Vec<HistoryItem>> {
        self.app.db.history(limit)
    }

    /// Removes one series (or all, with None) from the history.
    pub fn clear_history(&self, manga_id: Option<i64>) -> Result<()> {
        self.app.db.clear_history(manga_id)
    }

    /// Records time spent in the reader on a chapter (capped per call), and
    /// whether it was finished. Feeds the reading stats.
    /// Nothing is recorded in incognito mode.
    pub fn record_reading(&self, chapter_id: i64, seconds: u32, pages: u32, finished: bool) -> Result<()> {
        if self.app.incognito() {
            return Ok(());
        }
        self.app.db.record_reading(chapter_id, seconds, pages, finished)
    }

    /// Reading stats for `[from, to)` in Unix seconds; days are counted
    /// `utc_offset_seconds` from UTC (the device's time zone).
    pub fn reading_stats(&self, from: i64, to: i64, utc_offset_seconds: i32) -> Result<ReadingStats> {
        self.app.db.reading_stats(from, to, utc_offset_seconds)
    }

    pub fn set_progress(&self, chapter_id: i64, page: u32) -> Result<()> {
        self.app.set_progress(chapter_id, page)
    }

    pub fn set_chapters_read(&self, chapter_ids: Vec<i64>, read: bool) -> Result<()> {
        self.app.set_chapters_read(&chapter_ids, read)
    }

    pub fn mark_previous_read(&self, chapter_id: i64) -> Result<()> {
        self.app.mark_previous_read(chapter_id)
    }

    pub fn set_bookmarked(&self, chapter_id: i64, bookmarked: bool) -> Result<()> {
        self.app.db.set_bookmarked(chapter_id, bookmarked)
    }

    // ---------------------------------------------------------------- tracking

    /// Tracker services available in this build (e.g. `["myanimelist", "anilist"]`).
    pub fn trackers(&self) -> Vec<String> {
        self.app.trackers.services()
    }

    pub fn tracker_auth_url(&self, service: String) -> Result<String> {
        self.app.trackers.auth_url(&service)
    }

    pub async fn tracker_finish_auth(&self, service: String, callback_url: String) -> Result<TrackerAccount> {
        self.run(move |app| async move { app.trackers.finish_auth(&service, &callback_url).await }).await
    }

    pub fn tracker_account(&self, service: String) -> Result<Option<TrackerAccount>> {
        self.app.trackers.account(&service)
    }

    pub fn tracker_logout(&self, service: String) -> Result<()> {
        self.app.trackers.logout(&service)
    }

    pub async fn tracker_search(&self, service: String, query: String) -> Result<Vec<TrackSearchResult>> {
        self.run(move |app| async move { app.trackers.search(&service, &query).await }).await
    }

    pub async fn tracker_bind(&self, service: String, manga_id: i64, remote_id: i64) -> Result<Track> {
        self.run(move |app| async move { app.trackers.bind(&service, manga_id, remote_id).await }).await
    }

    pub fn tracker_track(&self, service: String, manga_id: i64) -> Result<Option<Track>> {
        self.app.trackers.track(&service, manga_id)
    }

    pub async fn tracker_update(
        &self,
        service: String,
        manga_id: i64,
        status: TrackStatus,
        score: u32,
        chapters_read: u32,
    ) -> Result<Track> {
        self.run(move |app| async move { app.trackers.update(&service, manga_id, status, score, chapters_read).await })
            .await
    }

    pub fn tracker_unbind(&self, service: String, manga_id: i64) -> Result<()> {
        self.app.trackers.unbind(&service, manga_id)
    }

    // ---------------------------------------------------------------- app updates

    /// `nightly`: also offer nightly builds (prereleases), from Settings > About.
    pub async fn check_for_update(&self, nightly: bool) -> Result<Option<UpdateInfo>> {
        self.run(move |app| async move {
            crate::updater::check(&app.http, &app.config.update_repo, &app.config.app_version, nightly).await
        })
        .await
    }

    pub async fn download_update(
        &self,
        info: UpdateInfo,
        dest_path: String,
        progress: Arc<dyn DownloadProgress>,
    ) -> Result<()> {
        self.run(move |app| async move {
            crate::updater::download(&app.http, &info, &PathBuf::from(dest_path), progress.as_ref()).await
        })
        .await
    }

    // ---------------------------------------------------------------- device sync

    /// Loads device sync from `dir`, a folder that is never backed up: it holds the keys
    /// shared with paired devices. Call once, before the other `sync_` functions.
    pub fn sync_open(&self, dir: String, device_name: String, host: Arc<dyn SyncHost>) -> Result<()> {
        self.app.sync_open(&PathBuf::from(dir), &device_name, host)
    }

    pub fn sync_status(&self) -> Result<SyncStatus> {
        self.app.sync_status()
    }

    pub fn sync_set_enabled(&self, enabled: bool) -> Result<()> {
        self.app.sync_set_enabled(enabled)
    }

    /// Lets paired devices find and reach this one, if sync is on. Call while the app is
    /// on screen, and [`Self::sync_stop`] when it no longer is.
    pub fn sync_start(&self) {
        self.app.sync_start()
    }

    pub fn sync_stop(&self) {
        self.app.sync_stop()
    }

    /// Looks for every paired device and syncs with the ones that answer.
    pub async fn sync_now(&self) -> Result<SyncResult> {
        self.run(|app| async move { app.sync_now().await }).await
    }

    /// Makes a code for pairing another device, and waits for that device to use it.
    pub async fn sync_create_code(&self) -> Result<PairingCode> {
        self.run(|app| async move { app.sync_create_code().await }).await
    }

    pub fn sync_cancel_code(&self) {
        self.app.sync_cancel_code()
    }

    /// Pairs with the device showing `code` (typed in, or the text of its QR code), then
    /// syncs with it.
    pub async fn sync_pair(&self, code: String) -> Result<SyncReport> {
        self.run(move |app| async move { app.sync_pair(&code).await }).await
    }

    pub fn sync_remove_device(&self, device_id: String) -> Result<()> {
        self.app.sync_remove_device(&device_id)
    }

    /// Installs the sources synced series need, from this device's plugin lists and the
    /// other devices'. Returns the names of those it couldn't install.
    pub async fn sync_install_sources(&self) -> Result<Vec<String>> {
        self.run(|app| async move { app.sync_install_sources().await }).await
    }

    // ---------------------------------------------------------------- network & storage

    /// Lets the core load pages that block non-browser clients through the
    /// app's WebView. Call once, right after creating the core.
    pub fn set_browser_fetcher(&self, fetcher: Arc<dyn BrowserFetcher>) {
        self.app.http.set_browser_fetcher(fetcher);
    }

    /// Hands cookies from the WebView to the core (after an anti-bot check).
    /// Gives the core the folder the user chose for the Local files source.
    pub fn set_local_storage(&self, storage: Arc<dyn LocalStorage>) {
        self.app.plugins.local.set_storage(storage);
    }

    /// Lets the core run Mihon extensions through the app. Call once, right after
    /// creating the core.
    pub fn set_extension_host(&self, host: Arc<dyn ExtensionHost>) {
        self.app.plugins.set_extension_host(host);
    }

    pub fn set_cookies(&self, url: String, cookie_header: String) -> Result<()> {
        self.app.set_cookies(&url, &cookie_header)
    }

    /// Forgets every cookie the core has, stored and in use.
    pub fn clear_cookies(&self) -> Result<()> {
        self.app.clear_cookies()
    }

    /// The user agent in use: the custom one if set, else the WebView's.
    /// The WebView should use it too, so solved anti-bot checks stay valid.
    pub fn user_agent(&self) -> String {
        self.app.http.user_agent()
    }

    /// The WebView's own user agent, which is used when no custom one is set.
    pub fn default_user_agent(&self) -> String {
        self.app.http.default_user_agent().to_owned()
    }

    /// Stores and applies network settings. `doh` is `cloudflare`, `google`,
    /// `adguard`, `quad9`, or empty for the system's DNS; `user_agent` is
    /// empty for the WebView's.
    pub fn set_network_options(&self, user_agent: String, doh: String) -> Result<()> {
        self.app.set_network_options(&user_agent, &doh)
    }

    /// Data saver: `quality` 1-100 fetches pages and covers recompressed through
    /// wsrv.nl; 0 turns it off. Downloads always keep the original images.
    pub fn set_data_saver(&self, quality: u8) {
        self.app.http.set_data_saver(quality)
    }

    /// Removes series that were only browsed (not in the library, never read,
    /// downloaded or tracked). Returns how many were removed.
    pub fn clean_database(&self) -> Result<u32> {
        self.app.clean_database()
    }

    /// Makes every series use the default reading mode again. Returns how many had their own.
    pub fn reset_series_reader_modes(&self) -> Result<u32> {
        self.app.db.reset_series_reader_modes()
    }

    pub fn image_cache_size(&self) -> u64 {
        self.app.http.image_cache().size()
    }

    pub fn clear_image_cache(&self) {
        self.app.http.image_cache().clear()
    }

    /// How many images the cache holds and their total size.
    pub fn image_cache_usage(&self) -> ImageCacheUsage {
        let stats = self.app.http.image_cache().stats();
        ImageCacheUsage { files: stats.files, bytes: stats.bytes }
    }

    /// The image cache's size limit, age limit and clear-on-start choice.
    pub fn image_cache_options(&self) -> Result<ImageCacheOptions> {
        self.app.image_cache_options()
    }

    /// Stores and applies image cache options; a smaller limit takes effect at once.
    pub fn set_image_cache_options(&self, options: ImageCacheOptions) -> Result<()> {
        self.app.set_image_cache_options(options)
    }

    /// How long a request may take before it fails, in seconds (at most 600); 0 for the default 60.
    pub fn set_network_timeout(&self, secs: u32) -> Result<()> {
        self.app.set_network_timeout(secs)
    }

    pub fn get_setting(&self, key: String) -> Result<Option<String>> {
        self.app.db.get_setting(&key)
    }

    pub fn set_setting(&self, key: String, value: String) -> Result<()> {
        self.app.db.set_setting(&key, &value)
    }
}

fn init_logging() {
    #[cfg(target_os = "android")]
    android_logger::init_once(
        android_logger::Config::default().with_max_level(log::LevelFilter::Info).with_tag("noctra-core"),
    );
}
