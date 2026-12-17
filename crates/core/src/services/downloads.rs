//! Offline chapters. The app drives the queue (so it can show progress and
//! respect system limits); the core stores the pages:
//!
//! `<data>/downloads/<chapter id>/<page index>` plus a `pages` manifest that
//! is written last, so a half-finished download is never read as complete.

use super::App;
use crate::error::{CoreError, Result};
use crate::imaging;
use crate::model::PageRef;
use std::path::PathBuf;

const MANIFEST: &str = "pages";
const FILE_SCHEME: &str = "file://";

impl App {
    fn downloads_root(&self) -> PathBuf {
        PathBuf::from(&self.config.data_dir).join("downloads")
    }

    fn download_dir(&self, chapter_id: i64) -> PathBuf {
        self.downloads_root().join(chapter_id.to_string())
    }

    /// Saves one page of a chapter. Pages already saved are skipped, so a
    /// download can resume after an interruption.
    pub async fn download_page(&self, chapter_id: i64, page: &PageRef) -> Result<()> {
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
        let dir = self.download_dir(chapter_id);
        if let Some(missing) = pages.iter().find(|p| !dir.join(p.index.to_string()).is_file()) {
            return Err(CoreError::Io { reason: format!("page {} of the download is missing", missing.index + 1) });
        }
        let manifest: Vec<String> = pages.iter().map(|p| p.index.to_string()).collect();
        std::fs::write(dir.join(MANIFEST), manifest.join("\n"))?;
        self.db.set_downloaded(&[chapter_id], true)
    }

    pub fn delete_downloads(&self, chapter_ids: &[i64]) -> Result<()> {
        for id in chapter_ids {
            let dir = self.download_dir(*id);
            if dir.exists() {
                std::fs::remove_dir_all(&dir)?;
            }
        }
        self.db.set_downloaded(chapter_ids, false)
    }

    pub fn delete_all_downloads(&self) -> Result<()> {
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
        size(&self.downloads_root())
    }

    /// Pages of a downloaded chapter, or None if its files are gone.
    pub(super) fn local_pages(&self, chapter_id: i64) -> Option<Vec<PageRef>> {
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

    /// Reads a page saved by [`App::download_page`], if `url` points to one.
    pub(super) async fn local_page_bytes(&self, url: &str) -> Option<Result<Vec<u8>>> {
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
}
