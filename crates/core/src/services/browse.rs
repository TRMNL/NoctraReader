//! Browsing sources and loading manga details.

use super::App;
use crate::error::{CoreError, Result};
use crate::model::{Chapter, FilterChoice, FilterKind, FilterSelection, Manga, MangaCard, MangaCardPage, SourceFilter};
use noctra_plugin_api::{ChapterEntry, Filter, FilterValue, Filters, MangaDetails, MangaEntry, MangaPage, Request};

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
        self.filtered_search(source_id, query, &[], page).await
    }

    /// A search with filter choices; with an empty query it lists what the filters match.
    pub async fn filtered_search(
        &self,
        source_id: &str,
        query: &str,
        filters: &[FilterSelection],
        page: u32,
    ) -> Result<MangaCardPage> {
        let filters = Filters(
            filters
                .iter()
                .map(|f| {
                    let clean = |v: &[String]| -> Vec<String> {
                        v.iter().map(|s| s.trim().to_owned()).filter(|s| !s.is_empty()).collect()
                    };
                    (f.id.clone(), FilterValue { values: clean(&f.values), excluded: clean(&f.excluded) })
                })
                .filter(|(_, v)| !v.values.is_empty() || !v.excluded.is_empty())
                .collect(),
        );
        let request = Request::Search { query: query.trim().to_owned(), page, filters };
        let result: MangaPage = self.plugins.call(source_id, request).await?;
        self.to_cards(source_id, result)
    }

    /// The search filters a source offers. Empty for sources without filters, including
    /// plugins built before filters existed (they answer the request with an error).
    pub async fn source_filters(&self, source_id: &str) -> Result<Vec<SourceFilter>> {
        let filters = match self.plugins.call::<Vec<Filter>>(source_id, Request::Filters).await {
            Ok(filters) => filters,
            Err(CoreError::Source { .. } | CoreError::Plugin { .. }) => return Ok(Vec::new()),
            Err(e) => return Err(e),
        };
        Ok(filters.into_iter().filter_map(to_source_filter).collect())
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

fn to_source_filter(filter: Filter) -> Option<SourceFilter> {
    let choices = |options: Vec<noctra_plugin_api::FilterOption>| -> Vec<FilterChoice> {
        options.into_iter().map(|o| FilterChoice { id: o.id, name: o.name }).collect()
    };
    let filter = match filter {
        Filter::Select { id, name, options, default } => SourceFilter {
            id,
            name,
            kind: FilterKind::Select,
            options: choices(options),
            default_value: default,
            can_exclude: false,
        },
        Filter::Multi { id, name, options, can_exclude } => SourceFilter {
            id,
            name,
            kind: FilterKind::Multi,
            options: choices(options),
            default_value: None,
            can_exclude,
        },
        Filter::Text { id, name } => SourceFilter {
            id,
            name,
            kind: FilterKind::Text,
            options: Vec::new(),
            default_value: None,
            can_exclude: false,
        },
    };
    // A choice filter with nothing to choose (say the site's genre page didn't load) is noise.
    (filter.kind == FilterKind::Text || !filter.options.is_empty()).then_some(filter)
}

#[cfg(test)]
mod tests {
    use super::*;
    use noctra_plugin_api::FilterOption;

    #[test]
    fn filters_convert_and_empty_choices_drop() {
        let select = Filter::Select {
            id: "sort".into(),
            name: "Sort".into(),
            options: vec![FilterOption::new("views", "Most viewed")],
            default: Some("views".into()),
        };
        let f = to_source_filter(select).unwrap();
        assert_eq!(f.kind, FilterKind::Select);
        assert_eq!(f.default_value.as_deref(), Some("views"));
        assert_eq!(f.options, [FilterChoice { id: "views".into(), name: "Most viewed".into() }]);
        let empty = Filter::Multi { id: "genre".into(), name: "Genres".into(), options: vec![], can_exclude: true };
        assert_eq!(to_source_filter(empty), None);
        let text = Filter::Text { id: "author".into(), name: "Author".into() };
        assert_eq!(to_source_filter(text).unwrap().kind, FilterKind::Text);
    }
}
