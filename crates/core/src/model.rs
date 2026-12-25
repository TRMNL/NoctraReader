//! Records exchanged with the app. They are plain data; behaviour lives in services.

use noctra_plugin_api::PublishStatus;

/// Startup configuration, provided by the app from its build config.
#[derive(Debug, Clone, uniffi::Record)]
pub struct CoreConfig {
    /// Private, persistent directory (database, plugins).
    pub data_dir: String,
    /// Disposable cache directory (images, downloads).
    pub cache_dir: String,
    /// Installed app version, e.g. `1.2.0`.
    pub app_version: String,
    /// `owner/repo` that publishes app releases.
    pub update_repo: String,
    /// Plugin repository added on first launch (URL of an `index.json`).
    pub default_plugin_repo: String,
    /// Theme repository added on first launch (URL of an `index.json`, or `owner/repo`).
    pub default_theme_repo: String,
    /// MyAnimeList API client ID; empty disables MAL.
    pub mal_client_id: String,
    /// Redirect URI registered for the MAL client, e.g. `noctra://mal-auth`.
    pub mal_redirect_uri: String,
    /// AniList API client ID; empty disables AniList. Its redirect URL is set on the client itself.
    pub anilist_client_id: String,
    /// User agent for every request. It must match the WebView's so solved challenges stay valid.
    pub user_agent: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum MangaStatus {
    Unknown,
    Ongoing,
    Completed,
    Hiatus,
    Cancelled,
}

impl From<PublishStatus> for MangaStatus {
    fn from(s: PublishStatus) -> Self {
        match s {
            PublishStatus::Unknown => Self::Unknown,
            PublishStatus::Ongoing => Self::Ongoing,
            PublishStatus::Completed => Self::Completed,
            PublishStatus::Hiatus => Self::Hiatus,
            PublishStatus::Cancelled => Self::Cancelled,
        }
    }
}

impl MangaStatus {
    pub(crate) fn as_str(self) -> &'static str {
        match self {
            Self::Unknown => "unknown",
            Self::Ongoing => "ongoing",
            Self::Completed => "completed",
            Self::Hiatus => "hiatus",
            Self::Cancelled => "cancelled",
        }
    }

    pub(crate) fn from_str(s: &str) -> Self {
        PublishStatus::parse(s).into()
    }
}

/// An installed source, ready to browse.
#[derive(Debug, Clone, uniffi::Record)]
pub struct SourceItem {
    pub id: String,
    pub name: String,
    pub lang: String,
    pub version: String,
    pub base_url: String,
    pub icon_url: Option<String>,
    pub nsfw: bool,
    pub supports_latest: bool,
}

/// A manga in a browse or search listing.
#[derive(Debug, Clone, uniffi::Record)]
pub struct MangaCard {
    pub source_id: String,
    pub key: String,
    pub title: String,
    pub cover_url: Option<String>,
    pub in_library: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct MangaCardPage {
    pub items: Vec<MangaCard>,
    pub has_next: bool,
}

/// A search filter a source offers (genres, status, sort order...).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct SourceFilter {
    pub id: String,
    pub name: String,
    pub kind: FilterKind,
    /// The choices of a select or multi filter; empty for text.
    pub options: Vec<FilterChoice>,
    /// The option a select filter starts on, when the source names one.
    pub default_value: Option<String>,
    /// Whether a multi filter lets options be excluded as well as included.
    pub can_exclude: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FilterKind {
    /// Pick one.
    Select,
    /// Pick any number.
    Multi,
    /// Type text.
    Text,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FilterChoice {
    pub id: String,
    pub name: String,
}

/// The user's choice for one filter: the chosen option (select), the typed text
/// (text) or every included option (multi), and the excluded options.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FilterSelection {
    pub id: String,
    pub values: Vec<String>,
    pub excluded: Vec<String>,
}

/// Full manga record as stored in the database.
#[derive(Debug, Clone, uniffi::Record)]
pub struct Manga {
    pub id: i64,
    pub source_id: String,
    pub key: String,
    pub title: String,
    pub cover_url: Option<String>,
    pub url: Option<String>,
    pub description: Option<String>,
    pub authors: Vec<String>,
    pub artists: Vec<String>,
    pub genres: Vec<String>,
    pub status: MangaStatus,
    pub in_library: bool,
    pub added_at: Option<i64>,
    pub details_fetched_at: Option<i64>,
}

/// A library entry that looks like the same series as one being added.
#[derive(Debug, Clone, uniffi::Record)]
pub struct LibraryDuplicate {
    pub manga: Manga,
    /// Its source's name, or the source id if that source is no longer installed.
    pub source_name: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct Chapter {
    pub id: i64,
    pub manga_id: i64,
    pub key: String,
    pub title: String,
    pub number: Option<f64>,
    pub uploaded_at: Option<i64>,
    pub url: Option<String>,
    pub read: bool,
    pub bookmarked: bool,
    /// Last page viewed (0-based), for resuming.
    pub last_page: u32,
    /// Pages in the chapter, once it has been opened (0 = unknown).
    pub page_count: u32,
    /// Saved on the device for offline reading.
    pub downloaded: bool,
    pub fetched_at: i64,
}

/// How sure a release forecast is, from how regular past releases were.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ForecastConfidence {
    High,
    Medium,
    Low,
}

/// When the next chapter of a series will probably come out.
#[derive(Debug, Clone, uniffi::Record)]
pub struct ReleaseForecast {
    /// Unix seconds.
    pub expected_at: i64,
    pub last_release_at: i64,
    /// Typical days between releases, to one decimal.
    pub interval_days: f64,
    pub confidence: ForecastConfidence,
    /// Later than usual.
    pub overdue: bool,
    /// So late that the series is probably on a break.
    pub on_break: bool,
}

/// A bookmark on one page of a chapter, with an optional note.
#[derive(Debug, Clone, uniffi::Record)]
pub struct PageBookmark {
    pub id: i64,
    pub manga_id: i64,
    pub chapter_id: i64,
    pub chapter_title: String,
    pub chapter_number: Option<f64>,
    /// 0-based.
    pub page: u32,
    /// Empty when there is no note.
    pub note: String,
    pub created_at: i64,
}

/// The last chapter read of a series, for the history screen.
#[derive(Debug, Clone, uniffi::Record)]
pub struct HistoryItem {
    pub manga_id: i64,
    pub source_id: String,
    pub manga_title: String,
    pub cover_url: Option<String>,
    pub chapter_id: i64,
    pub chapter_title: String,
    pub chapter_read: bool,
    pub last_page: u32,
    /// 0 when unknown.
    pub page_count: u32,
    pub read_at: i64,
}

/// A library tile.
#[derive(Debug, Clone, uniffi::Record)]
pub struct LibraryItem {
    pub manga_id: i64,
    pub source_id: String,
    pub title: String,
    pub cover_url: Option<String>,
    pub unread_count: u32,
    pub total_chapters: u32,
    pub last_read_at: Option<i64>,
    pub latest_upload_at: Option<i64>,
    pub added_at: i64,
    /// Unread chapters that a library update found since the series was added.
    pub new_count: u32,
    /// The categories the series is in; empty when it is in none.
    pub category_ids: Vec<i64>,
}

/// Reading stats for a period, for the stats screen and the yearly recap.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ReadingStats {
    /// Chapters finished in the reader (each counts once, the first time).
    pub chapters_read: u32,
    /// Time spent reading, in seconds.
    pub seconds: u64,
    /// Pages turned.
    pub pages: u64,
    /// Series read from.
    pub series_count: u32,
    /// Days with any reading.
    pub days_read: u32,
    /// Most days in a row with reading, within the period.
    pub longest_streak: u32,
    /// Days in a row up to today (or up to yesterday, if nothing yet today), over all time.
    pub current_streak: u32,
    /// Most read series, most chapters first.
    pub top_series: Vec<SeriesStat>,
    /// Most read genres, weighted by chapters read.
    pub top_genres: Vec<String>,
    /// One entry per day with reading, oldest first.
    pub days: Vec<DayStat>,
    /// When the first reading on record happened (all time), to offer past years.
    pub first_read_at: Option<i64>,
}

/// One series in the stats.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct SeriesStat {
    pub manga_id: i64,
    pub source_id: String,
    pub title: String,
    pub cover_url: Option<String>,
    pub chapters_read: u32,
    pub seconds: u64,
}

/// Reading on one local day.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct DayStat {
    /// Days since 1970-01-01, in the device's time zone.
    pub day: i64,
    pub chapters_read: u32,
    pub seconds: u64,
}

/// A user-defined library category, such as "Reading" or "Plan to read".
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Category {
    pub id: i64,
    pub name: String,
    /// Library series in this category.
    pub manga_count: u32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum LibrarySort {
    Title,
    LastRead,
    LatestChapter,
    Unread,
    DateAdded,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct LibraryUpdateResult {
    pub checked: u32,
    /// Completed series left out of the check.
    pub skipped: u32,
    pub new_chapters: u32,
    pub failed: Vec<String>,
    /// New chapters of series the user is reading (has read a chapter of), for
    /// auto-download. Not yet read or downloaded.
    pub to_download: Vec<Chapter>,
    /// Series that got new unread chapters in this check, one entry per series,
    /// for update notifications.
    pub updates: Vec<SeriesUpdate>,
}

/// New chapters found for one library series during an update check.
#[derive(Debug, Clone, uniffi::Record)]
pub struct SeriesUpdate {
    pub manga_id: i64,
    pub title: String,
    pub cover_url: Option<String>,
    pub source_id: String,
    /// The new unread chapters, oldest first.
    pub chapters: Vec<Chapter>,
}

/// One page of a chapter, before download.
#[derive(Debug, Clone, uniffi::Record)]
pub struct PageRef {
    pub index: u32,
    pub url: String,
    pub headers: Vec<HttpHeader>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct HttpHeader {
    pub name: String,
    pub value: String,
}

/// Reader image settings.
#[derive(Debug, Clone, Copy, uniffi::Record)]
pub struct PageRenderOptions {
    /// Target width in pixels (the viewport width). 0 keeps the original size.
    pub target_width: u32,
    /// Trim uniform white/black margins.
    pub trim_borders: bool,
    /// Maximum tile height; tall webtoon strips are split so each tile fits a GPU texture.
    pub max_tile_height: u32,
}

/// A decoded page ready for display: one or more vertically stacked tiles of
/// premultiplied RGBA pixels (Android `ARGB_8888` layout).
#[derive(Debug, Clone, uniffi::Record)]
pub struct RenderedPage {
    pub width: u32,
    pub height: u32,
    pub tiles: Vec<PageTile>,
}

/// A rectangle in image pixels.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct PixelRect {
    pub x: u32,
    pub y: u32,
    pub width: u32,
    pub height: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct PageTile {
    pub width: u32,
    pub height: u32,
    pub pixels: Vec<u8>,
}

/// A plugin listed by a repository, with its local install state.
#[derive(Debug, Clone, uniffi::Record)]
pub struct PluginListing {
    pub id: String,
    pub name: String,
    pub version: String,
    pub lang: String,
    pub nsfw: bool,
    pub description: Option<String>,
    pub icon_url: Option<String>,
    pub repo_url: String,
    pub repo_name: String,
    pub installed_version: Option<String>,
    pub has_update: bool,
    /// False when the plugin targets a newer plugin ABI than this app supports.
    pub compatible: bool,
    /// For a site from an extension list (such as Keiyoushi's): the site's address.
    pub home_url: Option<String>,
    /// For a site from an extension list: the name of the Noctra reader that reads it
    /// (for example "Madara"). `None` when Noctra can't read it, so it opens in the browser.
    pub reader: Option<String>,
    /// A Mihon extension, which installs all of its sources at once. Its id is `ext:`
    /// and the package name.
    pub extension: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct PluginRepo {
    pub url: String,
    pub name: String,
}

/// Plugin catalogue across every configured repository. Repositories that
/// failed to load are reported without hiding the rest.
#[derive(Debug, Clone, uniffi::Record)]
pub struct PluginCatalog {
    pub plugins: Vec<PluginListing>,
    pub errors: Vec<RepoError>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct RepoError {
    pub repo_url: String,
    pub message: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct UpdateInfo {
    pub version: String,
    pub notes: String,
    pub published_at: Option<String>,
    pub download_url: String,
    pub size_bytes: u64,
    pub page_url: String,
}

/// Loads a page in a real browser engine (the app's WebView) and returns the
/// rendered HTML. Some sites challenge every non-browser client on some pages
/// (Cloudflare "managed challenge"); a browser passes those checks normally.
/// Implemented by the app; the core calls it from a background thread only.
#[uniffi::export(with_foreign)]
pub trait BrowserFetcher: Send + Sync {
    /// The page's HTML, or `None` if it could not be loaded in time, for
    /// example because the check needs the user to interact with it.
    fn fetch_html(&self, url: String) -> Option<String>;
}

/// Progress callback for long downloads, implemented by the app.
#[uniffi::export(with_foreign)]
pub trait DownloadProgress: Send + Sync {
    fn on_progress(&self, downloaded: u64, total: u64);
}

// ---- Tracking ----

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum TrackStatus {
    Reading,
    Completed,
    OnHold,
    Dropped,
    PlanToRead,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct TrackerAccount {
    pub service: String,
    pub username: String,
    pub avatar_url: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct TrackSearchResult {
    pub remote_id: i64,
    pub title: String,
    pub cover_url: Option<String>,
    pub total_chapters: Option<u32>,
    pub media_type: Option<String>,
    pub score: Option<f64>,
    pub summary: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct Track {
    pub manga_id: i64,
    pub service: String,
    pub remote_id: i64,
    pub title: String,
    pub status: TrackStatus,
    /// 0-10, 0 = unscored.
    pub score: u32,
    pub chapters_read: u32,
    pub total_chapters: Option<u32>,
    pub remote_url: String,
}

// ---------------------------------------------------------------- themes

#[derive(Debug, Clone, uniffi::Record)]
pub struct ThemeRepo {
    pub url: String,
    pub name: String,
}

/// A theme offered by a repository.
#[derive(Debug, Clone, uniffi::Record)]
pub struct ThemeListing {
    pub repo_url: String,
    pub id: String,
    pub name: String,
    pub author: String,
    pub description: String,
    pub version: String,
    /// A few `#RRGGBB` colors for the store's swatch (accent first).
    pub preview: Vec<String>,
    pub installed_version: Option<String>,
    pub has_update: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ThemeCatalog {
    pub themes: Vec<ThemeListing>,
    pub errors: Vec<RepoError>,
}

/// A theme on this device. `json` is the validated theme file; the app turns it into colors.
#[derive(Debug, Clone, uniffi::Record)]
pub struct InstalledTheme {
    pub id: String,
    pub name: String,
    pub author: String,
    pub version: String,
    /// Repository it came from, or `local` for a file the user imported.
    pub repo_url: String,
    pub json: String,
}

// ---------------------------------------------------------------- backup

/// The backup file found in a data folder, described before restoring it.
#[derive(Debug, Clone, uniffi::Record)]
pub struct DataFolderBackup {
    /// When it was written, in seconds since the Unix epoch.
    pub saved_at: i64,
    pub app_version: String,
    /// Series in its library.
    pub manga: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct BackupSummary {
    pub manga: u32,
    pub chapters: u32,
    /// Sources the backup uses that could not be installed (no repository offers them).
    pub missing_sources: Vec<String>,
}

/// How the image cache (covers and pages read online) is managed.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct ImageCacheOptions {
    /// Size limit in MiB; 0 for no limit.
    pub limit_mb: u32,
    /// Remove images not used for this many days; 0 keeps them until the limit is reached.
    pub max_age_days: u32,
    /// Empty the cache every time the app starts.
    pub clear_on_start: bool,
}

/// How much the image cache holds.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct ImageCacheUsage {
    pub files: u64,
    pub bytes: u64,
}

/// Device sync: whether it is on, and with whom.
#[derive(Debug, Clone, uniffi::Record)]
pub struct SyncStatus {
    pub enabled: bool,
    pub devices: Vec<SyncedDevice>,
    /// Names of sources that library series need but that aren't installed here.
    pub missing_sources: Vec<String>,
}

/// A device paired with this one.
#[derive(Debug, Clone, uniffi::Record)]
pub struct SyncedDevice {
    pub id: String,
    pub name: String,
    /// When the two last synced, in seconds since the Unix epoch.
    pub last_sync: Option<i64>,
}

/// A code that lets one other device pair with this one, once.
#[derive(Debug, Clone, uniffi::Record)]
pub struct PairingCode {
    /// For typing in, in groups of four.
    pub code: String,
    /// For the QR code: the same code, and where to find this device.
    pub qr: String,
    /// How long it works for, in seconds.
    pub valid_for: u32,
}

/// What one sync changed on this device.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SyncReport {
    pub device_name: String,
    pub series_added: u32,
    pub series_removed: u32,
    pub series_updated: u32,
}

/// How looking for every paired device went.
#[derive(Debug, Clone, uniffi::Record)]
pub struct SyncResult {
    pub synced: Vec<SyncReport>,
    /// Names of the devices that didn't answer.
    pub not_found: Vec<String>,
    /// Names of the devices that answered but where the sync broke off.
    pub failed: Vec<String>,
}
