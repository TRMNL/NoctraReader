//! Offline chapters. The app drives the queue (so it can show progress and
//! respect system limits); the core stores the pages:
//!
//! `<data>/downloads/<chapter id>/<page index>` plus a `pages` manifest that
//! is written last, so a half-finished download is never read as complete.
//!
//! While a data folder is set, new downloads go there instead (see `data_folder.rs`),
//! with the same layout under a folder named after the chapter's origin. Chapters
//! downloaded before stay readable from private storage until they are moved.

use super::App;
use super::data_folder::{DOWNLOADS, origin_dir};
use crate::error::{CoreError, Result};
use crate::imaging;
use crate::model::PageRef;
use std::collections::HashSet;
use std::path::PathBuf;

pub(super) const MANIFEST: &str = "pages";
const FILE_SCHEME: &str = "file://";
/// Pages of a download in the data folder: `noctra-data:downloads/<origin>/<index>`.
const DATA_SCHEME: &str = "noctra-data:";

impl App {
    pub(super) fn downloads_root(&self) -> PathBuf {
        PathBuf::from(&self.config.data_dir).join("downloads")
    }

    fn download_dir(&self, chapter_id: i64) -> PathBuf {
        self.downloads_root().join(chapter_id.to_string())
    }

    /// Saves one page of a chapter. Pages already saved are skipped, so a
    /// download can resume after an interruption.
    pub async fn download_page(&self, chapter_id: i64, page: &PageRef) -> Result<()> {
        if let Some(folder) = self.data_folder() {
            let path = format!("{}/{}", origin_dir(&self.db.chapter_origin(chapter_id)?), page.index);
            if folder.exists(path.clone()) {
                return Ok(());
            }
            let bytes = self.fetch_page(page, false).await?;
            if !folder.write(path, bytes) {
                return Err(CoreError::Io {
                    reason: "can't write to the data folder; pick it again in Settings".into(),
                });
            }
            return Ok(());
        }
        let dir = self.download_dir(chapter_id);
        let path = dir.join(page.index.to_string());
        if tokio::fs::try_exists(&path).await.unwrap_or(false) {
            return Ok(());
        }
        let bytes = self.fetch_page(page, false).await?;
        tokio::fs::create_dir_all(&dir).await?;
        let tmp = dir.join(format!("{}.part", page.index));
        tokio::fs::write(&tmp, &bytes).await?;
        tokio::fs::rename(&tmp, &path).await?;
        Ok(())
    }

    /// Marks a chapter as downloaded once every page is saved.
    pub fn finish_download(&self, chapter_id: i64, pages: &[PageRef]) -> Result<()> {
        let manifest: Vec<String> = pages.iter().map(|p| p.index.to_string()).collect();
        if let Some(folder) = self.data_folder() {
            let dir = origin_dir(&self.db.chapter_origin(chapter_id)?);
            let saved: HashSet<String> = folder.list(dir.clone()).unwrap_or_default().into_iter().collect();
            if let Some(missing) = pages.iter().find(|p| !saved.contains(&p.index.to_string())) {
                return Err(CoreError::Io { reason: format!("page {} of the download is missing", missing.index + 1) });
            }
            if !folder.write(format!("{dir}/{MANIFEST}"), manifest.join("\n").into_bytes()) {
                return Err(CoreError::Io {
                    reason: "can't write to the data folder; pick it again in Settings".into(),
                });
            }
            return self.db.set_downloaded(&[chapter_id], true);
        }
        let dir = self.download_dir(chapter_id);
        if let Some(missing) = pages.iter().find(|p| !dir.join(p.index.to_string()).is_file()) {
            return Err(CoreError::Io { reason: format!("page {} of the download is missing", missing.index + 1) });
        }
        std::fs::write(dir.join(MANIFEST), manifest.join("\n"))?;
        self.db.set_downloaded(&[chapter_id], true)
    }

    pub fn delete_downloads(&self, chapter_ids: &[i64]) -> Result<()> {
        if let Some(folder) = self.data_folder() {
            for id in chapter_ids {
                if let Ok(origin) = self.db.chapter_origin(*id) {
                    folder.delete(origin_dir(&origin));
                }
            }
        }
        for id in chapter_ids {
            let dir = self.download_dir(*id);
            if dir.exists() {
                std::fs::remove_dir_all(&dir)?;
            }
        }
        self.db.set_downloaded(chapter_ids, false)
    }

    pub fn delete_all_downloads(&self) -> Result<()> {
        if let Some(folder) = self.data_folder() {
            folder.delete(DOWNLOADS.into());
        }
        let root = self.downloads_root();
        if root.exists() {
            std::fs::remove_dir_all(&root)?;
        }
        self.db.clear_downloaded()
    }

    /// Bytes used by downloaded chapters.
    pub fn downloads_size(&self) -> u64 {
        fn size(path: &std::path::Path) -> u64 {
            let Ok(entries) = std::fs::read_dir(path) else { return 0 };
            entries
                .flatten()
                .map(|e| match e.metadata() {
                    Ok(m) if m.is_dir() => size(&e.path()),
                    Ok(m) => m.len(),
                    Err(_) => 0,
                })
                .sum()
        }
        let in_folder = self.data_folder().map(|f| f.size(DOWNLOADS.into())).unwrap_or(0);
        size(&self.downloads_root()) + in_folder
    }

    /// Pages of a downloaded chapter, or None if its files are gone.
    pub(super) fn local_pages(&self, chapter_id: i64) -> Option<Vec<PageRef>> {
        if let Some(pages) = self.folder_pages(chapter_id) {
            return Some(pages);
        }
        let dir = self.download_dir(chapter_id);
        let manifest = std::fs::read_to_string(dir.join(MANIFEST)).ok()?;
        let pages: Vec<PageRef> = manifest
            .lines()
            .filter_map(|l| l.trim().parse::<u32>().ok())
            .map(|index| PageRef {
                index,
                url: format!("{FILE_SCHEME}{}", dir.join(index.to_string()).display()),
                headers: Vec::new(),
            })
            .collect();
        (!pages.is_empty()).then_some(pages)
    }

    /// Pages of a chapter downloaded to the data folder.
    fn folder_pages(&self, chapter_id: i64) -> Option<Vec<PageRef>> {
        let folder = self.data_folder()?;
        let dir = origin_dir(&self.db.chapter_origin(chapter_id).ok()?);
        let manifest = String::from_utf8(folder.read(format!("{dir}/{MANIFEST}"))?).ok()?;
        let pages: Vec<PageRef> = manifest
            .lines()
            .filter_map(|l| l.trim().parse::<u32>().ok())
            .map(|index| PageRef { index, url: format!("{DATA_SCHEME}{dir}/{index}"), headers: Vec::new() })
            .collect();
        (!pages.is_empty()).then_some(pages)
    }

    /// Reads a page saved by [`App::download_page`], if `url` points to one.
    pub(super) async fn local_page_bytes(&self, url: &str) -> Option<Result<Vec<u8>>> {
        if let Some(path) = url.strip_prefix(DATA_SCHEME) {
            return Some(self.folder_page_bytes(path));
        }
        let path = PathBuf::from(url.strip_prefix(FILE_SCHEME)?);
        // Only files inside the downloads folder: a plugin cannot point the app at other files.
        if !path.starts_with(self.downloads_root()) {
            return Some(Err(CoreError::Io { reason: "page outside the downloads folder".into() }));
        }
        Some(
            async {
                let bytes = tokio::fs::read(&path).await?;
                imaging::sniff_image(&bytes)?;
                Ok(bytes)
            }
            .await,
        )
    }

    fn folder_page_bytes(&self, path: &str) -> Result<Vec<u8>> {
        // Only downloads: a plugin cannot point the app at other files in the folder.
        if !path.starts_with(&format!("{DOWNLOADS}/")) || path.split('/').any(|p| p == ".." || p.is_empty()) {
            return Err(CoreError::Io { reason: "page outside the downloads folder".into() });
        }
        let folder =
            self.data_folder().ok_or_else(|| CoreError::Io { reason: "the data folder is no longer set".into() })?;
        let bytes = folder
            .read(path.to_owned())
            .ok_or_else(|| CoreError::Io { reason: "can't read the page from the data folder".into() })?;
        imaging::sniff_image(&bytes)?;
        Ok(bytes)
    }
}
