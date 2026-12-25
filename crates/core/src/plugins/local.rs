//! The built-in "Local files" source: manga stored on the phone.
//!
//! The user picks one folder. Inside it, each sub-folder is a series and each
//! book file or folder of images inside a series is a chapter. A book file
//! straight in the chosen folder is a series of one chapter, and so is a series
//! folder that holds images directly. Book files are comic archives (`.cbz`,
//! `.zip`, `.cbr`, `.rar`), EPUBs of pictures and PDFs.
//!
//! ```text
//! Manga/
//!   One Series/
//!     cover.jpg            (optional; otherwise the first page is the cover)
//!     details.json         (optional, Mihon format: title, author, description, genre, status)
//!     Chapter 1.cbz
//!     Chapter 2.cbr
//!     Chapter 3/001.jpg …
//!   Single Volume.epub
//!   Artbook.pdf
//! ```
//!
//! The app owns the folder (Android hands out access to it as a document tree),
//! so the core sees it through [`LocalStorage`], with paths relative to the
//! chosen folder. Keys are those relative paths, so picking the same folder
//! again keeps the library. Page and cover URLs use the `local://` scheme and
//! are read by [`LocalSource::read_image`]. Archives are read here; the app
//! draws PDF pages, since Android has a PDF renderer built in.

mod epub;
mod rar;

use crate::error::{CoreError, Result};
use crate::imaging;
use crate::model::SourceItem;
use noctra_plugin_api::{ChapterEntry, MangaDetails, MangaEntry, MangaPage, PageEntry, PublishStatus, Request};
use percent_encoding::{NON_ALPHANUMERIC, percent_decode_str, utf8_percent_encode};
use rar::RarBook;
use std::cmp::Ordering;
use std::fs::File;
use std::io::{Read, Seek, SeekFrom};
use std::path::PathBuf;
use std::sync::{Arc, Mutex, RwLock};

pub const LOCAL_SOURCE_ID: &str = "local";
pub const LOCAL_SCHEME: &str = "local://";
/// Archives of pictures. A file is read by what it holds, so a `.cbr` that is really a ZIP still opens.
const ARCHIVES: &[&str] = &["cbz", "zip", "cbr", "rar", "epub"];
const IMAGES: &[&str] = &["jpg", "jpeg", "png", "webp", "gif"];
/// Largest page read out of an archive; anything bigger is not a manga page.
const MAX_PAGE_BYTES: u64 = 64 * 1024 * 1024;

/// One entry of a folder on the device.
#[derive(Debug, Clone, uniffi::Record)]
pub struct LocalFile {
    pub name: String,
    pub is_dir: bool,
    pub size: u64,
    /// Last change, in milliseconds since the Unix epoch; 0 when unknown.
    pub modified_ms: i64,
}

/// The folder the user chose for local manga, implemented by the app. Paths are
/// relative to that folder, with `/` between parts; `""` is the folder itself.
/// The core calls these from background threads only.
#[uniffi::export(with_foreign)]
pub trait LocalStorage: Send + Sync {
    /// The chosen folder's name, or `None` when no folder is chosen (or access to it was lost).
    fn folder_name(&self) -> Option<String>;
    /// The entries of a folder, or `None` when it doesn't exist.
    fn list(&self, path: String) -> Option<Vec<LocalFile>>;
    /// Opens a file for reading and returns its file descriptor, which the core
    /// takes over and closes; a negative number when the file can't be opened.
    fn open(&self, path: String) -> i32;
    /// How many pages the PDF at `path` has, or `None` when it can't be opened
    /// (damaged, or locked with a password).
    fn pdf_page_count(&self, path: String) -> Option<u32>;
    /// Page `index` (from 0) of the PDF at `path`, drawn as a JPEG or PNG about
    /// `width` pixels wide (wider for pages in landscape, narrower for very long
    /// ones, to keep memory in check), or `None` when it can't be drawn.
    fn render_pdf_page(&self, path: String, index: u32, width: u32) -> Option<Vec<u8>>;
}

#[derive(Default)]
pub struct LocalSource {
    storage: RwLock<Option<Arc<dyn LocalStorage>>>,
    /// A cache folder for unpacking solid RAR archives; `None` decodes page by page.
    scratch: RwLock<Option<PathBuf>>,
    /// The book pages were last read from: readers go through a chapter page by page.
    open_book: Mutex<Option<OpenBook>>,
}

struct OpenBook {
    path: String,
    /// Picture entries, in reading order.
    pages: Vec<String>,
    kind: BookKind,
    /// Title, authors and so on, for an EPUB.
    epub: Option<epub::Epub>,
}

enum BookKind {
    Zip(zip::ZipArchive<File>),
    Rar(Arc<RarBook>),
}

/// What reading an entry needs once the book's lock is let go.
enum Entry {
    Read(Vec<u8>),
    /// RAR members decode outside the lock, so one slow page doesn't hold up the rest.
    Rar(Arc<RarBook>, Vec<String>),
}

impl LocalSource {
    pub fn set_storage(&self, storage: Arc<dyn LocalStorage>) {
        *self.storage.write().unwrap_or_else(|p| p.into_inner()) = Some(storage);
        self.forget_book();
    }

    /// Where solid RAR archives are unpacked while they're read. Clears what an
    /// earlier run left there.
    pub fn set_scratch_dir(&self, dir: PathBuf) {
        let _ = std::fs::remove_dir_all(&dir);
        *self.scratch.write().unwrap_or_else(|p| p.into_inner()) = Some(dir);
    }

    fn storage(&self) -> Result<Arc<dyn LocalStorage>> {
        self.storage
            .read()
            .unwrap_or_else(|p| p.into_inner())
            .clone()
            .ok_or_else(|| CoreError::Source { reason: "Local files aren't available".into() })
    }

    fn forget_book(&self) {
        let old = self.open_book.lock().unwrap_or_else(|p| p.into_inner()).take();
        drop(old); // outside the lock: dropping a RAR book stops its unpacking
    }

    /// The source as the Browse list shows it, while a folder is chosen.
    /// Blocking: asks the app for the folder.
    pub fn source_item(&self) -> Option<SourceItem> {
        let folder = self.storage().ok()?.folder_name()?;
        Some(SourceItem {
            id: LOCAL_SOURCE_ID.into(),
            name: "Local files".into(),
            lang: "all".into(),
            version: folder,
            base_url: String::new(),
            icon_url: None,
            nsfw: false,
            supports_latest: true,
        })
    }

    /// Answers a source request. Blocking: run it off the async runtime.
    pub fn handle(&self, request: Request) -> Result<serde_json::Value> {
        let value = match request {
            Request::Info => return Err(CoreError::Source { reason: "Local files is built in".into() }),
            Request::Popular { .. } => serde_json::to_value(self.series(SeriesOrder::Name, "")?)?,
            Request::Latest { .. } => serde_json::to_value(self.series(SeriesOrder::Modified, "")?)?,
            Request::Search { query, .. } => serde_json::to_value(self.series(SeriesOrder::Name, &query)?)?,
            Request::Filters => serde_json::Value::Array(Vec::new()),
            Request::Details { key } => serde_json::to_value(self.details(&key)?)?,
            Request::Chapters { key } => serde_json::to_value(self.chapters(&key)?)?,
            Request::Pages { chapter_key } => {
                // The chapter may have changed on disk since it was last opened.
                self.forget_book();
                serde_json::to_value(self.pages(&chapter_key)?)?
            }
        };
        Ok(value)
    }

    fn list(&self, path: &str) -> Result<Vec<LocalFile>> {
        let storage = self.storage()?;
        if storage.folder_name().is_none() {
            return Err(CoreError::Source { reason: "Choose a folder for local files first".into() });
        }
        storage.list(path.to_owned()).ok_or_else(|| {
            CoreError::not_found(if path.is_empty() { "the local folder".into() } else { path.to_owned() })
        })
    }

    fn series(&self, order: SeriesOrder, query: &str) -> Result<MangaPage> {
        let query = query.trim().to_lowercase();
        let mut found: Vec<LocalFile> = self
            .list("")?
            .into_iter()
            .filter(|f| !hidden(&f.name) && (f.is_dir || is_book(&f.name)))
            .filter(|f| query.is_empty() || title_of(f).to_lowercase().contains(&query))
            .collect();
        match order {
            SeriesOrder::Name => found.sort_by(|a, b| natural_cmp(&a.name, &b.name)),
            SeriesOrder::Modified => found.sort_by_key(|f| std::cmp::Reverse(f.modified_ms)),
        }
        let items = found
            .iter()
            .map(|f| MangaEntry { key: f.name.clone(), title: title_of(f), cover_url: Some(cover_url(&f.name)) })
            .collect();
        Ok(MangaPage { items, has_next: false })
    }

    fn details(&self, key: &str) -> Result<MangaDetails> {
        check_path(key)?;
        let name = file_name(key);
        let mut details = MangaDetails {
            key: key.to_owned(),
            title: title_of_name(name),
            cover_url: Some(cover_url(key)),
            ..Default::default()
        };
        if is_epub_name(key) {
            // A book on its own: its own title, authors and blurb.
            match self.with_book(key, |book| Ok(book.epub.take())) {
                Ok(Some(epub)) => {
                    if let Some(title) = epub.title {
                        details.title = title;
                    }
                    details.authors = epub.authors;
                    details.description = epub.description;
                    details.genres = epub.subjects;
                }
                Ok(None) => {}
                Err(e) => log::warn!("couldn't read the details of {key}: {e}"),
            }
        } else if !is_book(key)
            && let Some(file) = self.list(key)?.into_iter().find(|f| f.name.eq_ignore_ascii_case("details.json"))
        {
            let bytes = self.read_file(&join(key, &file.name))?;
            match serde_json::from_slice::<DetailsJson>(&bytes) {
                Ok(json) => json.apply(&mut details),
                Err(e) => log::warn!("ignoring {key}/details.json: {e}"),
            }
        }
        Ok(details)
    }

    fn chapters(&self, key: &str) -> Result<Vec<ChapterEntry>> {
        check_path(key)?;
        let series = file_name(key);
        let chapter = |file: &LocalFile, key: String| {
            let title = title_of(file);
            ChapterEntry {
                number: chapter_number(&title, &title_of_name(series)),
                title: Some(title),
                uploaded_at: (file.modified_ms > 0).then_some(file.modified_ms / 1000),
                url: None,
                key,
            }
        };
        if is_book(key) {
            let file = self
                .list(parent(key))?
                .into_iter()
                .find(|f| f.name == series)
                .ok_or_else(|| CoreError::not_found(key.to_owned()))?;
            return Ok(vec![chapter(&file, key.to_owned())]);
        }
        let files = self.list(key)?;
        let mut chapters: Vec<(&LocalFile, String)> = files
            .iter()
            .filter(|f| !hidden(&f.name) && (f.is_dir || is_book(&f.name)))
            .map(|f| (f, join(key, &f.name)))
            .collect();
        chapters.sort_by(|a, b| natural_cmp(&b.0.name, &a.0.name)); // newest first, like online sources
        let mut out: Vec<ChapterEntry> = chapters.into_iter().map(|(f, k)| chapter(f, k)).collect();
        // Images straight in the series folder read as one chapter.
        if files.iter().any(|f| !f.is_dir && is_image(&f.name)) {
            let newest = files.iter().map(|f| f.modified_ms).max().unwrap_or(0);
            let me = LocalFile { name: series.to_owned(), is_dir: true, size: 0, modified_ms: newest };
            out.push(chapter(&me, key.to_owned()));
        }
        Ok(out)
    }

    fn pages(&self, key: &str) -> Result<Vec<PageEntry>> {
        check_path(key)?;
        let urls: Vec<String> = if is_pdf(key) {
            (0..self.pdf_page_count(key)?).map(|i| pdf_url(key, i)).collect()
        } else if is_book(key) {
            self.book_pages(key)?.into_iter().map(|entry| page_url(key, &entry)).collect()
        } else {
            self.folder_images(key)?.iter().map(|name| file_url(&join(key, name))).collect()
        };
        if urls.is_empty() {
            let reason = if is_epub_name(key) {
                format!("{} has no pictures. Noctra reads comics and manga, not text-only books.", file_name(key))
            } else {
                format!("No pages found in {}", file_name(key))
            };
            return Err(CoreError::Source { reason });
        }
        Ok(urls
            .into_iter()
            .enumerate()
            .map(|(i, url)| PageEntry { index: i as u32, url, headers: Vec::new() })
            .collect())
    }

    /// The images straight inside a folder, in reading order.
    fn folder_images(&self, path: &str) -> Result<Vec<String>> {
        let mut images: Vec<String> =
            self.list(path)?.into_iter().filter(|f| !f.is_dir && is_image(&f.name)).map(|f| f.name).collect();
        images.sort_by(|a, b| natural_cmp(a, b));
        Ok(images)
    }

    /// The picture entries of a book file, in reading order.
    fn book_pages(&self, path: &str) -> Result<Vec<String>> {
        self.with_book(path, |book| Ok(book.pages.clone()))
    }

    fn with_book<T>(&self, path: &str, f: impl FnOnce(&mut OpenBook) -> Result<T>) -> Result<T> {
        let mut slot = self.open_book.lock().unwrap_or_else(|p| p.into_inner());
        if slot.as_ref().is_none_or(|open| open.path != path) {
            let old = slot.take();
            drop(old);
            *slot = Some(self.open_book_file(path)?);
        }
        f(slot.as_mut().expect("just opened"))
    }

    /// Opens a comic archive or EPUB, going by what the file holds rather than its name.
    fn open_book_file(&self, path: &str) -> Result<OpenBook> {
        let name = file_name(path);
        let mut file = self.open(path)?;
        let mut magic = [0u8; 8];
        let read = read_up_to(&mut file, &mut magic)?;
        file.seek(SeekFrom::Start(0))?;
        let magic = &magic[..read];
        if magic.starts_with(b"Rar!\x1a\x07") {
            let scratch = self.scratch.read().unwrap_or_else(|p| p.into_inner()).clone();
            let rar = RarBook::open(file, name, scratch)?;
            let mut pages: Vec<String> =
                rar.names().filter(|n| is_image(n) && !n.split('/').any(hidden)).map(str::to_owned).collect();
            pages.sort_by(|a, b| natural_cmp(a, b));
            return Ok(OpenBook { path: path.to_owned(), pages, kind: BookKind::Rar(Arc::new(rar)), epub: None });
        }
        let mut zip = zip::ZipArchive::new(file).map_err(|e| CoreError::Source {
            reason: if magic.starts_with(b"%PDF") {
                format!("{name} is a PDF; rename it to end in .pdf")
            } else {
                format!("{name} isn't a readable archive: {e}")
            },
        })?;
        let (pages, epub) = if is_epub_name(path) || epub::is_epub(&mut zip) {
            let mut book = epub::read(&mut zip, name)?;
            (std::mem::take(&mut book.pages), Some(book))
        } else {
            let mut names: Vec<String> = zip
                .file_names()
                .filter_map(|n| n.ok().map(|n| n.into_owned()))
                .filter(|n| !n.ends_with('/') && is_image(n) && !n.split('/').any(hidden))
                .collect();
            names.sort_by(|a, b| natural_cmp(a, b));
            (names, None)
        };
        Ok(OpenBook { path: path.to_owned(), pages, kind: BookKind::Zip(zip), epub })
    }

    fn open(&self, path: &str) -> Result<File> {
        check_path(path)?;
        let fd = self.storage()?.open(path.to_owned());
        if fd < 0 {
            return Err(CoreError::not_found(path.to_owned()));
        }
        file_from_fd(fd)
    }

    fn read_file(&self, path: &str) -> Result<Vec<u8>> {
        let mut bytes = Vec::new();
        self.open(path)?.read_to_end(&mut bytes)?;
        Ok(bytes)
    }

    fn read_entry(&self, book: &str, entry: &str) -> Result<Vec<u8>> {
        let found = self.with_book(book, |open| match &mut open.kind {
            BookKind::Zip(zip) => {
                let file = zip.by_name(entry).map_err(|e| CoreError::not_found(format!("{entry} in {book}: {e}")))?;
                let mut bytes = Vec::with_capacity(file.size().min(MAX_PAGE_BYTES) as usize);
                file.take(MAX_PAGE_BYTES).read_to_end(&mut bytes)?;
                Ok(Entry::Read(bytes))
            }
            BookKind::Rar(rar) => Ok(Entry::Rar(rar.clone(), open.pages.clone())),
        })?;
        match found {
            Entry::Read(bytes) => Ok(bytes),
            Entry::Rar(rar, pages) => rar.read(entry, &pages),
        }
    }

    fn pdf_page_count(&self, path: &str) -> Result<u32> {
        check_path(path)?;
        self.storage()?.pdf_page_count(path.to_owned()).ok_or_else(|| CoreError::Source {
            reason: format!("{} can't be opened. It may be damaged or locked with a password.", file_name(path)),
        })
    }

    fn pdf_page(&self, path: &str, index: u32, width: u32) -> Result<Vec<u8>> {
        check_path(path)?;
        self.storage()?.render_pdf_page(path.to_owned(), index, width).ok_or_else(|| CoreError::Source {
            reason: format!("couldn't draw page {} of {}", index + 1, file_name(path)),
        })
    }

    /// The image a `local://` URL points to, or `None` for any other URL.
    /// Blocking: run it off the async runtime.
    pub fn read_image(&self, url: &str) -> Option<Result<Vec<u8>>> {
        let rest = url.strip_prefix(LOCAL_SCHEME)?;
        let result = (|| {
            let bytes = match rest.split('/').collect::<Vec<_>>().as_slice() {
                ["file", path] => self.read_file(&decode(path)?)?,
                // `zip` is the address older versions gave archive pages.
                ["page" | "zip", book, entry] => self.read_entry(&decode(book)?, &decode_entry(entry)?)?,
                ["pdf", book, index] => {
                    let index = index.parse().map_err(|_| CoreError::invalid(format!("bad local address {url}")))?;
                    self.pdf_page(&decode(book)?, index, PDF_PAGE_WIDTH)?
                }
                ["cover", series] => self.cover(&decode(series)?)?,
                _ => return Err(CoreError::invalid(format!("bad local address {url}"))),
            };
            imaging::sniff_image(&bytes)?;
            Ok(bytes)
        })();
        Some(result)
    }

    /// A `cover.*` image in the series folder, else the first page of its first chapter.
    fn cover(&self, series: &str) -> Result<Vec<u8>> {
        check_path(series)?;
        if !is_book(series) {
            let files = self.list(series)?;
            if let Some(cover) =
                files.iter().find(|f| !f.is_dir && is_image(&f.name) && stem(&f.name).eq_ignore_ascii_case("cover"))
            {
                return self.read_file(&join(series, &cover.name));
            }
        }
        let first =
            self.chapters(series)?.pop().ok_or_else(|| CoreError::not_found(format!("chapters of {series}")))?;
        let no_pages = || CoreError::not_found(format!("pages of {}", first.key));
        if is_pdf(&first.key) {
            self.pdf_page(&first.key, 0, PDF_COVER_WIDTH)
        } else if is_book(&first.key) {
            let page = self.book_pages(&first.key)?.into_iter().next().ok_or_else(no_pages)?;
            self.read_entry(&first.key, &page)
        } else {
            let page = self.folder_images(&first.key)?.into_iter().next().ok_or_else(no_pages)?;
            self.read_file(&join(&first.key, &page))
        }
    }
}

#[derive(Clone, Copy)]
enum SeriesOrder {
    Name,
    Modified,
}

/// `details.json` as Mihon's local source writes it.
#[derive(serde::Deserialize)]
struct DetailsJson {
    title: Option<String>,
    author: Option<String>,
    artist: Option<String>,
    description: Option<String>,
    #[serde(default)]
    genre: Vec<String>,
    status: Option<serde_json::Value>,
}

impl DetailsJson {
    fn apply(self, details: &mut MangaDetails) {
        let people = |s: Option<String>| -> Vec<String> {
            s.map(|s| s.split(',').map(|p| p.trim().to_owned()).filter(|p| !p.is_empty()).collect()).unwrap_or_default()
        };
        if let Some(title) = self.title.filter(|t| !t.trim().is_empty()) {
            details.title = title;
        }
        details.authors = people(self.author);
        details.artists = people(self.artist);
        details.description = self.description.filter(|d| !d.trim().is_empty());
        details.genres = self.genre;
        // Mihon: 0 unknown, 1 ongoing, 2 completed, 3 licensed, 4 publishing finished, 5 cancelled, 6 hiatus.
        details.status = match self.status {
            Some(serde_json::Value::String(s)) => match s.trim() {
                "1" => PublishStatus::Ongoing,
                "2" | "4" => PublishStatus::Completed,
                "5" => PublishStatus::Cancelled,
                "6" => PublishStatus::Hiatus,
                other => PublishStatus::parse(other),
            },
            Some(serde_json::Value::Number(n)) => match n.as_i64() {
                Some(1) => PublishStatus::Ongoing,
                Some(2 | 4) => PublishStatus::Completed,
                Some(5) => PublishStatus::Cancelled,
                Some(6) => PublishStatus::Hiatus,
                _ => PublishStatus::Unknown,
            },
            _ => PublishStatus::Unknown,
        };
    }
}

#[cfg(unix)]
fn file_from_fd(fd: i32) -> Result<File> {
    use std::os::fd::FromRawFd;
    // SAFETY: the app hands over a freshly opened descriptor it no longer owns.
    Ok(unsafe { File::from_raw_fd(fd) })
}

#[cfg(not(unix))]
fn file_from_fd(_fd: i32) -> Result<File> {
    Err(CoreError::Io { reason: "local files need a Unix file descriptor".into() })
}

fn encode(s: &str) -> String {
    utf8_percent_encode(s, NON_ALPHANUMERIC).to_string()
}

fn decode(s: &str) -> Result<String> {
    let path = percent_decode_str(s).decode_utf8().map_err(|_| CoreError::invalid("bad local address"))?.into_owned();
    check_path(&path)?;
    Ok(path)
}

/// An entry name inside an archive: any name, since nothing outside the archive is reached through it.
fn decode_entry(s: &str) -> Result<String> {
    Ok(percent_decode_str(s).decode_utf8().map_err(|_| CoreError::invalid("bad local address"))?.into_owned())
}

/// Reads until `buf` is full or the file ends; returns how much was read.
fn read_up_to(file: &mut File, buf: &mut [u8]) -> Result<usize> {
    let mut read = 0;
    while read < buf.len() {
        match file.read(&mut buf[read..])? {
            0 => break,
            n => read += n,
        }
    }
    Ok(read)
}

fn file_url(path: &str) -> String {
    format!("{LOCAL_SCHEME}file/{}", encode(path))
}

fn page_url(book: &str, entry: &str) -> String {
    format!("{LOCAL_SCHEME}page/{}/{}", encode(book), encode(entry))
}

/// How wide PDF pages are drawn for reading: sharp enough to zoom into on a phone.
const PDF_PAGE_WIDTH: u32 = 1600;
/// How wide the first page of a PDF is drawn when it stands in as a cover.
const PDF_COVER_WIDTH: u32 = 480;

fn pdf_url(book: &str, index: u32) -> String {
    format!("{LOCAL_SCHEME}pdf/{}/{index}", encode(book))
}

fn cover_url(series: &str) -> String {
    format!("{LOCAL_SCHEME}cover/{}", encode(series))
}

/// Keys come back from the database and URLs from page lists: keep them inside the chosen folder.
fn check_path(path: &str) -> Result<()> {
    if path.is_empty() || path.starts_with('/') || path.split('/').any(|p| p.is_empty() || p == "." || p == "..") {
        return Err(CoreError::invalid(format!("bad local path {path:?}")));
    }
    Ok(())
}

fn join(dir: &str, name: &str) -> String {
    format!("{dir}/{name}")
}

fn parent(path: &str) -> &str {
    path.rsplit_once('/').map_or("", |(dir, _)| dir)
}

fn file_name(path: &str) -> &str {
    path.rsplit_once('/').map_or(path, |(_, name)| name)
}

fn extension(name: &str) -> Option<String> {
    let name = file_name(name);
    name.rsplit_once('.').filter(|(stem, _)| !stem.is_empty()).map(|(_, ext)| ext.to_ascii_lowercase())
}

fn stem(name: &str) -> &str {
    let name = file_name(name);
    match name.rsplit_once('.') {
        Some((stem, _)) if !stem.is_empty() => stem,
        _ => name,
    }
}

fn is_archive(name: &str) -> bool {
    extension(name).is_some_and(|e| ARCHIVES.contains(&e.as_str()))
}

fn is_pdf(name: &str) -> bool {
    extension(name).is_some_and(|e| e == "pdf")
}

fn is_epub_name(name: &str) -> bool {
    extension(name).is_some_and(|e| e == "epub")
}

/// A file that is a chapter on its own: an archive, an EPUB or a PDF.
fn is_book(name: &str) -> bool {
    is_archive(name) || is_pdf(name)
}

fn is_image(name: &str) -> bool {
    extension(name).is_some_and(|e| IMAGES.contains(&e.as_str()))
}

fn hidden(name: &str) -> bool {
    name.starts_with('.') || name == "__MACOSX"
}

fn title_of_name(name: &str) -> String {
    if is_book(name) { stem(name).to_owned() } else { name.to_owned() }
}

fn title_of(file: &LocalFile) -> String {
    if file.is_dir { file.name.clone() } else { title_of_name(&file.name) }
}

/// The chapter number in a chapter's file name: after "chapter", "ch" or "c" when
/// present, otherwise the first number that isn't a volume number.
fn chapter_number(title: &str, series: &str) -> Option<f64> {
    let lower = title.to_lowercase();
    let series = series.to_lowercase();
    // "Series Name 12" → look at "12", so a number in the series name doesn't count.
    let text = lower.strip_prefix(series.as_str()).filter(|_| !series.is_empty()).unwrap_or(&lower);
    let numbers = numbers_in(text);
    let after = |at: usize, word: &str| -> bool {
        let before = text[..at].trim_end_matches([' ', '.', '_', '-', '#']);
        before.ends_with(word)
            && before[..before.len() - word.len()].chars().next_back().is_none_or(|c| !c.is_alphabetic())
    };
    if let Some((_, n)) = numbers.iter().find(|(at, _)| ["chapter", "chap", "ch", "c"].iter().any(|w| after(*at, w))) {
        return Some(*n);
    }
    numbers.iter().find(|(at, _)| !["volume", "vol", "v"].iter().any(|w| after(*at, w))).map(|(_, n)| *n)
}

/// Each number in `text` with its byte offset: digits, optionally followed by `.digits`.
fn numbers_in(text: &str) -> Vec<(usize, f64)> {
    let bytes = text.as_bytes();
    let mut out = Vec::new();
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i].is_ascii_digit() {
            let start = i;
            while i < bytes.len() && bytes[i].is_ascii_digit() {
                i += 1;
            }
            if i + 1 < bytes.len() && bytes[i] == b'.' && bytes[i + 1].is_ascii_digit() {
                i += 1;
                while i < bytes.len() && bytes[i].is_ascii_digit() {
                    i += 1;
                }
            }
            if let Ok(n) = text[start..i].parse() {
                out.push((start, n));
            }
        } else {
            i += 1;
        }
    }
    out
}

/// Compares names the way people read them: "page 2" before "page 10", case ignored.
fn natural_cmp(a: &str, b: &str) -> Ordering {
    let (mut a, mut b) = (a.chars().peekable(), b.chars().peekable());
    loop {
        match (a.peek().copied(), b.peek().copied()) {
            (None, None) => return Ordering::Equal,
            (None, Some(_)) => return Ordering::Less,
            (Some(_), None) => return Ordering::Greater,
            (Some(x), Some(y)) if x.is_ascii_digit() && y.is_ascii_digit() => {
                let take = |it: &mut std::iter::Peekable<std::str::Chars>| {
                    let mut s = String::new();
                    while let Some(c) = it.peek().copied().filter(char::is_ascii_digit) {
                        s.push(c);
                        it.next();
                    }
                    s
                };
                let (x, y) = (take(&mut a), take(&mut b));
                let (xt, yt) = (x.trim_start_matches('0'), y.trim_start_matches('0'));
                let order = xt.len().cmp(&yt.len()).then_with(|| xt.cmp(yt)).then_with(|| x.len().cmp(&y.len()));
                if order != Ordering::Equal {
                    return order;
                }
            }
            (Some(x), Some(y)) => {
                let order = x.to_lowercase().cmp(y.to_lowercase());
                if order != Ordering::Equal {
                    return order;
                }
                a.next();
                b.next();
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;
    use std::path::{Path, PathBuf};

    /// A folder on disk standing in for the one the user picked.
    struct Folder(PathBuf);

    impl LocalStorage for Folder {
        fn folder_name(&self) -> Option<String> {
            Some("Manga".into())
        }
        fn list(&self, path: String) -> Option<Vec<LocalFile>> {
            let entries = std::fs::read_dir(self.0.join(&path)).ok()?;
            Some(
                entries
                    .flatten()
                    .map(|e| {
                        let meta = e.metadata().unwrap();
                        LocalFile {
                            name: e.file_name().to_string_lossy().into_owned(),
                            is_dir: meta.is_dir(),
                            size: meta.len(),
                            modified_ms: 0,
                        }
                    })
                    .collect(),
            )
        }
        fn open(&self, path: String) -> i32 {
            use std::os::fd::IntoRawFd;
            File::open(self.0.join(path)).map_or(-1, |f| f.into_raw_fd())
        }
        // A stand-in for Android's PDF renderer: a "PDF" here is "%PDF" and then one shade per line.
        fn pdf_page_count(&self, path: String) -> Option<u32> {
            Some(fake_pdf(&self.0.join(path))?.len() as u32)
        }
        fn render_pdf_page(&self, path: String, index: u32, _width: u32) -> Option<Vec<u8>> {
            Some(png(*fake_pdf(&self.0.join(path))?.get(index as usize)?))
        }
    }

    fn fake_pdf(path: &Path) -> Option<Vec<u8>> {
        let text = std::fs::read_to_string(path).ok()?;
        let mut lines = text.lines();
        (lines.next()? == "%PDF").then(|| lines.map(|l| l.parse().unwrap()).collect())
    }

    fn write_cbr(path: &Path, pages: &[(&str, u8)], solid: bool) {
        let mut rar = rars::Builder::new(rars::ArchiveVersion::Rar50).solid(solid);
        rar.add_bytes(b"ComicInfo.xml".to_vec(), b"<ComicInfo/>".to_vec(), None, None).unwrap();
        for (name, shade) in pages {
            rar.add_bytes(name.as_bytes().to_vec(), png(*shade), None, None).unwrap();
        }
        std::fs::write(path, rar.to_bytes().unwrap()).unwrap();
    }

    /// An EPUB whose spine puts the pages in a different order than their names.
    fn write_epub(path: &Path, pages: &[(&str, u8)], text_only: bool) {
        let mut zip = zip::ZipWriter::new(File::create(path).unwrap());
        let options = zip::write::SimpleFileOptions::default();
        let mut add = |name: &str, bytes: &[u8]| {
            zip.start_file(name, options).unwrap();
            zip.write_all(bytes).unwrap();
        };
        add("mimetype", b"application/epub+zip");
        add(
            "META-INF/container.xml",
            br#"<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
            <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"#,
        );
        let mut manifest = String::new();
        let mut spine = String::new();
        for (i, (name, shade)) in pages.iter().enumerate() {
            let body = if text_only {
                "<p>Once upon a time&nbsp;…</p>".to_owned()
            } else {
                format!(r#"<div><img src="../images/{name}" alt=""/></div>"#)
            };
            add(&format!("OEBPS/text/s{i}.xhtml"), format!("<html><body>{body}</body></html>").as_bytes());
            add(&format!("OEBPS/images/{name}"), &png(*shade));
            manifest += &format!(r#"<item id="s{i}" href="text/s{i}.xhtml" media-type="application/xhtml+xml"/>"#);
            spine += &format!(r#"<itemref idref="s{i}"/>"#);
        }
        let opf = format!(
            r#"<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0">
            <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Moon Book</dc:title>
            <dc:creator>C. Author</dc:creator><dc:description>&lt;p&gt;A &lt;b&gt;tale&lt;/b&gt;.&lt;/p&gt;</dc:description>
            <dc:subject>Fantasy</dc:subject></metadata><manifest>{manifest}</manifest><spine>{spine}</spine></package>"#
        );
        add("OEBPS/content.opf", opf.as_bytes());
        zip.finish().unwrap();
    }

    fn png(shade: u8) -> Vec<u8> {
        let img = image::RgbImage::from_pixel(2, 3, image::Rgb([shade, shade, shade]));
        let mut out = std::io::Cursor::new(Vec::new());
        img.write_to(&mut out, image::ImageFormat::Png).unwrap();
        out.into_inner()
    }

    fn write_cbz(path: &Path, pages: &[(&str, u8)]) {
        let mut zip = zip::ZipWriter::new(File::create(path).unwrap());
        let options = zip::write::SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);
        zip.start_file("ComicInfo.xml", options).unwrap();
        zip.write_all(b"<ComicInfo/>").unwrap();
        for (name, shade) in pages {
            zip.start_file(*name, options).unwrap();
            zip.write_all(&png(*shade)).unwrap();
        }
        zip.finish().unwrap();
    }

    fn source() -> (tempfile::TempDir, LocalSource) {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path();
        let series = root.join("Blue Sky");
        std::fs::create_dir_all(series.join("Chapter 2")).unwrap();
        write_cbz(&series.join("Chapter 1.cbz"), &[("p10.png", 10), ("p2.png", 2), ("__MACOSX/._p2.png", 0)]);
        write_cbz(&series.join("Chapter 10.zip"), &[("01.png", 100)]);
        std::fs::write(series.join("Chapter 2/1.png"), png(21)).unwrap();
        std::fs::write(series.join("Chapter 2/notes.txt"), "not a page").unwrap();
        std::fs::write(
            series.join("details.json"),
            r#"{"title":"Blue Sky!","author":"A, B","description":"Clouds.","genre":["Drama"],"status":"2"}"#,
        )
        .unwrap();
        write_cbz(&root.join("One Shot.cbz"), &[("a.png", 7)]);
        std::fs::create_dir_all(root.join("Loose Pages")).unwrap();
        std::fs::write(root.join("Loose Pages/2.png"), png(2)).unwrap();
        std::fs::write(root.join("Loose Pages/1.png"), png(1)).unwrap();
        std::fs::write(root.join("readme.txt"), "ignored").unwrap();
        std::fs::create_dir_all(root.join(".thumbnails")).unwrap();

        let local = LocalSource::default();
        local.set_storage(Arc::new(Folder(root.to_owned())));
        (dir, local)
    }

    fn call<T: serde::de::DeserializeOwned>(local: &LocalSource, request: Request) -> T {
        serde_json::from_value(local.handle(request).unwrap()).unwrap()
    }

    fn shade(bytes: &[u8]) -> u8 {
        image::load_from_memory(bytes).unwrap().to_rgb8().get_pixel(0, 0).0[0]
    }

    #[test]
    fn lists_series_chapters_and_pages() {
        let (_dir, local) = source();
        let page: MangaPage = call(&local, Request::Popular { page: 1 });
        let titles: Vec<&str> = page.items.iter().map(|m| m.title.as_str()).collect();
        assert_eq!(titles, ["Blue Sky", "Loose Pages", "One Shot"]);
        assert!(!page.has_next);

        let found: MangaPage =
            call(&local, Request::Search { query: "shot".into(), page: 1, filters: Default::default() });
        assert_eq!(found.items.len(), 1);
        assert_eq!(found.items[0].key, "One Shot.cbz");

        let details: MangaDetails = call(&local, Request::Details { key: "Blue Sky".into() });
        assert_eq!(details.title, "Blue Sky!");
        assert_eq!(details.authors, ["A", "B"]);
        assert_eq!(details.status, PublishStatus::Completed);

        let chapters: Vec<ChapterEntry> = call(&local, Request::Chapters { key: "Blue Sky".into() });
        let keys: Vec<&str> = chapters.iter().map(|c| c.key.as_str()).collect();
        assert_eq!(keys, ["Blue Sky/Chapter 10.zip", "Blue Sky/Chapter 2", "Blue Sky/Chapter 1.cbz"]);
        let numbers: Vec<Option<f64>> = chapters.iter().map(|c| c.number).collect();
        assert_eq!(numbers, [Some(10.0), Some(2.0), Some(1.0)]);

        let pages: Vec<PageEntry> = call(&local, Request::Pages { chapter_key: "Blue Sky/Chapter 1.cbz".into() });
        assert_eq!(pages.len(), 2, "only images, no macOS metadata");
        let shades: Vec<u8> = pages.iter().map(|p| shade(&local.read_image(&p.url).unwrap().unwrap())).collect();
        assert_eq!(shades, [2, 10], "natural order: p2 before p10");

        let pages: Vec<PageEntry> = call(&local, Request::Pages { chapter_key: "Blue Sky/Chapter 2".into() });
        assert_eq!(pages.len(), 1);
        assert_eq!(shade(&local.read_image(&pages[0].url).unwrap().unwrap()), 21);

        // An archive in the chosen folder is a one-chapter series; so is a folder of images.
        let one: Vec<ChapterEntry> = call(&local, Request::Chapters { key: "One Shot.cbz".into() });
        assert_eq!(one.len(), 1);
        let loose: Vec<ChapterEntry> = call(&local, Request::Chapters { key: "Loose Pages".into() });
        assert_eq!(loose.len(), 1);
        let pages: Vec<PageEntry> = call(&local, Request::Pages { chapter_key: loose[0].key.clone() });
        assert_eq!(shade(&local.read_image(&pages[0].url).unwrap().unwrap()), 1);
    }

    #[test]
    fn covers_come_from_the_first_chapter() {
        let (_dir, local) = source();
        let page: MangaPage = call(&local, Request::Popular { page: 1 });
        let covers: Vec<u8> = page
            .items
            .iter()
            .map(|m| shade(&local.read_image(m.cover_url.as_ref().unwrap()).unwrap().unwrap()))
            .collect();
        assert_eq!(covers, [2, 1, 7]);
    }

    #[test]
    fn stays_inside_the_folder() {
        let (_dir, local) = source();
        assert!(local.read_image("https://example.com/a.png").is_none());
        assert!(local.read_image(&file_url("../secret.png")).unwrap().is_err());
        assert!(local.read_image(&format!("{LOCAL_SCHEME}file/%2Fetc%2Fpasswd")).unwrap().is_err());
        assert!(local.handle(Request::Chapters { key: "Blue Sky/../..".into() }).is_err());
    }

    fn page_shades(local: &LocalSource, chapter: &str) -> Vec<u8> {
        let pages: Vec<PageEntry> = call(local, Request::Pages { chapter_key: chapter.into() });
        pages.iter().map(|p| shade(&local.read_image(&p.url).unwrap().unwrap())).collect()
    }

    #[test]
    fn reads_cbr_epub_and_pdf() {
        let (dir, local) = source();
        let root = dir.path();
        let series = root.join("Night Train");
        std::fs::create_dir_all(&series).unwrap();
        write_cbr(&series.join("Chapter 1.cbr"), &[("p10.png", 10), ("p2.png", 2), ("p1.png", 1)], false);
        write_cbr(&series.join("Chapter 2.cbr"), &[("b.png", 22), ("a.png", 21)], true);
        // A .cbr that is really a ZIP, which happens a lot.
        write_cbz(&series.join("Chapter 3.cbr"), &[("1.png", 31)]);
        write_epub(&series.join("Chapter 4.epub"), &[("z.png", 41), ("a.png", 42)], false);
        std::fs::write(series.join("Chapter 5.pdf"), "%PDF\n51\n52\n53\n").unwrap();
        write_epub(&root.join("Moon Book.epub"), &[("cover.png", 90), ("p1.png", 91)], false);
        write_epub(&root.join("Novel.epub"), &[("x.png", 1)], true);
        std::fs::write(root.join("Art.pdf"), "%PDF\n70\n").unwrap();

        let page: MangaPage = call(&local, Request::Popular { page: 1 });
        let titles: Vec<&str> = page.items.iter().map(|m| m.title.as_str()).collect();
        assert_eq!(titles, ["Art", "Blue Sky", "Loose Pages", "Moon Book", "Night Train", "Novel", "One Shot"]);

        let chapters: Vec<ChapterEntry> = call(&local, Request::Chapters { key: "Night Train".into() });
        let numbers: Vec<Option<f64>> = chapters.iter().map(|c| c.number).collect();
        assert_eq!(numbers, [Some(5.0), Some(4.0), Some(3.0), Some(2.0), Some(1.0)]);

        assert_eq!(page_shades(&local, "Night Train/Chapter 1.cbr"), [1, 2, 10]);
        assert_eq!(page_shades(&local, "Night Train/Chapter 3.cbr"), [31]);
        assert_eq!(page_shades(&local, "Night Train/Chapter 4.epub"), [41, 42], "spine order, not name order");
        assert_eq!(page_shades(&local, "Night Train/Chapter 5.pdf"), [51, 52, 53]);
        // Solid archives decode page by page without a scratch folder, and unpack in one pass with one.
        assert_eq!(page_shades(&local, "Night Train/Chapter 2.cbr"), [21, 22]);
        let scratch = tempfile::tempdir().unwrap();
        local.set_scratch_dir(scratch.path().join("local"));
        assert_eq!(page_shades(&local, "Night Train/Chapter 2.cbr"), [21, 22]);
        assert_eq!(page_shades(&local, "Night Train/Chapter 1.cbr"), [1, 2, 10]);
        // The unpacking thread removes its folder once it sees it was cancelled, so give it a moment.
        let unpacked = scratch.path().join("local");
        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(5);
        while std::fs::read_dir(&unpacked).unwrap().next().is_some() && std::time::Instant::now() < deadline {
            std::thread::sleep(std::time::Duration::from_millis(10));
        }
        assert!(std::fs::read_dir(&unpacked).unwrap().next().is_none(), "moving on cleans up the unpacked pages");

        let details: MangaDetails = call(&local, Request::Details { key: "Moon Book.epub".into() });
        assert_eq!(details.title, "Moon Book");
        assert_eq!(details.authors, ["C. Author"]);
        assert_eq!(details.description.as_deref(), Some("A tale."));
        assert_eq!(details.genres, ["Fantasy"]);

        let covers: Vec<u8> = ["Night Train", "Moon Book.epub", "Art.pdf"]
            .iter()
            .map(|key| shade(&local.read_image(&cover_url(key)).unwrap().unwrap()))
            .collect();
        assert_eq!(covers, [1, 90, 70]);

        let novel = local.handle(Request::Pages { chapter_key: "Novel.epub".into() }).unwrap_err();
        assert!(novel.to_string().contains("not text-only books"), "{novel}");
    }

    #[test]
    fn locked_pdfs_say_so() {
        let (dir, local) = source();
        // The fake renderer can't open this, as Android's can't open a PDF locked with a password.
        std::fs::write(dir.path().join("Locked.pdf"), "%PDF-1.7 encrypted").unwrap();
        let err = local.handle(Request::Pages { chapter_key: "Locked.pdf".into() }).unwrap_err();
        assert!(err.to_string().contains("locked with a password"), "{err}");
        assert!(local.read_image(&pdf_url("Locked.pdf", 0)).unwrap().is_err());
    }

    #[test]
    fn chapter_numbers() {
        assert_eq!(chapter_number("Chapter 12.5", "X"), Some(12.5));
        assert_eq!(chapter_number("Vol.02 Ch.010", "X"), Some(10.0));
        assert_eq!(chapter_number("v03 c007", "X"), Some(7.0));
        assert_eq!(chapter_number("Series 2 - 015", "Series 2"), Some(15.0));
        assert_eq!(chapter_number("Volume 3", "X"), None);
        assert_eq!(chapter_number("Extra", "X"), None);
    }

    #[test]
    fn natural_order() {
        let mut names = vec!["page 10", "Page 2", "page 1", "page 01b", "cover"];
        names.sort_by(|a, b| natural_cmp(a, b));
        assert_eq!(names, ["cover", "page 1", "page 01b", "Page 2", "page 10"]);
    }
}
