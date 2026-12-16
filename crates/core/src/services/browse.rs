//! Browsing sources and loading manga details.

use super::App;
use crate::error::Result;
use crate::model::{Chapter, Manga, MangaCard, MangaCardPage};
use noctra_plugin_api::{ChapterEntry, MangaDetails, MangaEntry, MangaPage, Request};

/// What the details screen shows.
#[derive(Debug, Clone, uniffi::Record)]
pub struct MangaWithChapters {
    pub manga: Manga,
    pub chapters: Vec<Chapter>,
    /// Chapters that appeared in this refresh.
    pub new_chapters: u32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Listing {
    Popular,
    Latest,
}

impl App {
    pub async fn browse(&self, source_id: &str, listing: Listing, page: u32) -> Result<MangaCardPage> {
        let request = match listing {
            Listing::Popular => Request::Popular { page },
            Listing::Latest => Request::Latest { page },
        };
        let result: MangaPage = self.plugins.call(source_id, request).await?;
        self.to_cards(source_id, result)
    }

    pub async fn search(&self, source_id: &str, query: &str, page: u32) -> Result<MangaCardPage> {
        let request = Request::Search { query: query.trim().to_owned(), page };
        let result: MangaPage = self.plugins.call(source_id, request).await?;
        self.to_cards(source_id, result)
    }

    fn to_cards(&self, source_id: &str, page: MangaPage) -> Result<MangaCardPage> {
        let in_library = self.db.library_keys(source_id)?;
        Ok(MangaCardPage {
            has_next: page.has_next,
            items: page
                .items
                .into_iter()
                .map(|e| MangaCard {
                    in_library: in_library.contains(&e.key),
                    source_id: source_id.to_owned(),
                    key: e.key,
                    title: e.title,
                    cover_url: e.cover_url,
                })
                .collect(),
        })
    }

    /// Returns the local record for a listing card, creating it if needed.
    /// Works offline; call [`App::refresh_manga`] to load details.
    pub fn open_manga(&self, card: &MangaCard) -> Result<Manga> {
        let entry = MangaEntry { key: card.key.clone(), title: card.title.clone(), cover_url: card.cover_url.clone() };
        let id = self.db.ensure_manga(&card.source_id, &entry)?;
        self.db.manga(id)
    }

    pub fn manga_with_chapters(&self, manga_id: i64) -> Result<MangaWithChapters> {
        Ok(MangaWithChapters {
            manga: self.db.manga(manga_id)?,
            chapters: self.db.chapters(manga_id)?,
            new_chapters: 0,
        })
    }

    /// Fetches details and the chapter list from the source.
    pub async fn refresh_manga(&self, manga_id: i64) -> Result<MangaWithChapters> {
        let manga = self.db.manga(manga_id)?;
        let details_req = Request::Details { key: manga.key.clone() };
        let chapters_req = Request::Chapters { key: manga.key.clone() };
        let (details, chapters) = tokio::join!(
            self.plugins.call::<MangaDetails>(&manga.source_id, details_req),
            self.plugins.call::<Vec<ChapterEntry>>(&manga.source_id, chapters_req),
        );
        let mut details = details?;
        details.key = manga.key.clone(); // the record is addressed by the key we asked for
        self.db.save_details(&manga.source_id, &details)?;
        let new_chapters = self.db.sync_chapters(manga_id, &chapters?)?;
        Ok(MangaWithChapters { manga: self.db.manga(manga_id)?, chapters: self.db.chapters(manga_id)?, new_chapters })
    }
}
