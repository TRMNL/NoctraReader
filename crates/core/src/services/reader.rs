//! Reading: page lists, page images, progress and tracker sync.

use super::App;
use crate::error::Result;
use crate::imaging;
use crate::model::{HttpHeader, PageRef, PageRenderOptions, RenderedPage};
use crate::plugins::local::LOCAL_SCHEME;
use noctra_plugin_api::{PageEntry, Request};
use std::sync::Arc;

/// Widest page the data saver asks for: sharp on phones, too small for nothing.
const PAGE_MAX_WIDTH: u32 = 1080;
/// Widest cover the data saver asks for.
const COVER_MAX_WIDTH: u32 = 400;
/// Settings key for incognito mode, shared with the app's Settings screen.
pub const INCOGNITO_KEY: &str = "privacy.incognito";

impl App {
    /// A chapter's pages: from the device when downloaded, otherwise from the source.
    pub async fn chapter_pages(&self, chapter_id: i64) -> Result<Vec<PageRef>> {
        let chapter = self.db.chapter(chapter_id)?;
        if chapter.downloaded {
            match self.local_pages(chapter_id) {
                Some(pages) => return Ok(pages),
                // The files were removed (e.g. storage cleared): fall back to the source.
                None => self.db.set_downloaded(&[chapter_id], false)?,
            }
        }
        let manga = self.db.manga(chapter.manga_id)?;
        let pages: Vec<PageEntry> =
            self.plugins.call(&manga.source_id, Request::Pages { chapter_key: chapter.key }).await?;
        let pages: Vec<PageRef> = pages
            .into_iter()
            .map(|p| PageRef {
                index: p.index,
                url: p.url,
                headers: p.headers.into_iter().map(|(name, value)| HttpHeader { name, value }).collect(),
            })
            .collect();
        if chapter.page_count != pages.len() as u32 {
            self.db.set_page_count(chapter_id, pages.len() as u32)?;
        }
        Ok(pages)
    }

    /// Downloads (or loads from cache) and renders one page for display.
    pub async fn render_page(&self, page: &PageRef, options: PageRenderOptions) -> Result<RenderedPage> {
        let bytes = self.page_bytes(page).await?;
        tokio::task::spawn_blocking(move || imaging::render_page(&bytes, options)).await?
    }

    /// The page's encoded image (cached on disk), checked to really be an image.
    /// While the data saver is on, pages are fetched compressed; see [`Http::image_saving_data`].
    pub async fn page_bytes(&self, page: &PageRef) -> Result<Vec<u8>> {
        self.fetch_page(page, true).await
    }

    /// `save_data` false always fetches the original image (for downloads, which are kept).
    pub(crate) async fn fetch_page(&self, page: &PageRef, save_data: bool) -> Result<Vec<u8>> {
        if let Some(local) = self.local_page_bytes(&page.url).await {
            return local;
        }
        if let Some(local) = self.local_file_bytes(&page.url).await {
            return local;
        }
        if let Some(image) = self.plugins.extension_image(&page.url, None).await {
            let bytes = image?;
            imaging::sniff_image(&bytes)?;
            return Ok(bytes);
        }
        let headers: Vec<(String, String)> = page.headers.iter().map(|h| (h.name.clone(), h.value.clone())).collect();
        let bytes = if save_data {
            self.http.image_saving_data(&page.url, &headers, PAGE_MAX_WIDTH).await?
        } else {
            self.http.image(&page.url, &headers).await?
        };
        imaging::sniff_image(&bytes)?;
        Ok(bytes)
    }

    /// Raw image bytes (covers, icons), cached on disk. `source_id` adds the source's Referer.
    pub async fn image_bytes(&self, url: &str, source_id: Option<&str>) -> Result<Vec<u8>> {
        if let Some(local) = self.local_file_bytes(url).await {
            return local;
        }
        if let Some(image) = self.plugins.extension_image(url, source_id).await {
            return image;
        }
        let referer = match source_id {
            Some(id) => self.db.installed_plugin(id)?.map(|p| format!("{}/", p.base_url.trim_end_matches('/'))),
            None => None,
        };
        let headers: Vec<(String, String)> = referer.into_iter().map(|r| ("Referer".to_owned(), r)).collect();
        self.http.image_saving_data(url, &headers, COVER_MAX_WIDTH).await
    }

    /// Reads a page or cover from the Local files source, if `url` points to one.
    async fn local_file_bytes(&self, url: &str) -> Option<Result<Vec<u8>>> {
        if !url.starts_with(LOCAL_SCHEME) {
            return None;
        }
        let (local, url) = (self.plugins.local.clone(), url.to_owned());
        Some(match tokio::task::spawn_blocking(move || local.read_image(&url)).await {
            Ok(result) => result?,
            Err(e) => Err(e.into()),
        })
    }

    /// Incognito mode: reading leaves no history, saves no page position and
    /// is not sent to trackers. Read marks set by hand are still kept.
    pub fn incognito(&self) -> bool {
        matches!(self.db.get_setting(INCOGNITO_KEY), Ok(Some(v)) if v == "true")
    }

    pub fn set_progress(&self, chapter_id: i64, page: u32) -> Result<()> {
        if self.incognito() {
            return Ok(());
        }
        self.db.set_progress(chapter_id, page)
    }

    /// Marks chapters read/unread and pushes progress to trackers in the background.
    pub fn set_chapters_read(self: &Arc<Self>, chapter_ids: &[i64], read: bool) -> Result<()> {
        self.db.set_chapters_read_with(chapter_ids, read, !self.incognito())?;
        if read {
            self.sync_trackers_for(chapter_ids.first().copied());
        }
        Ok(())
    }

    pub fn mark_previous_read(self: &Arc<Self>, chapter_id: i64) -> Result<()> {
        self.db.mark_previous_read_with(chapter_id, !self.incognito())?;
        self.sync_trackers_for(Some(chapter_id));
        Ok(())
    }

    fn sync_trackers_for(self: &Arc<Self>, chapter_id: Option<i64>) {
        if self.incognito() {
            return;
        }
        let Some(manga_id) = chapter_id.and_then(|id| self.db.chapter(id).ok()).map(|c| c.manga_id) else { return };
        let app = self.clone();
        self.rt.spawn(async move { app.trackers.sync_progress(manga_id).await });
    }
}
