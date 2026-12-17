use super::{Database, from_json, now, to_json};
use crate::error::{CoreError, Result};
use crate::model::{LibraryItem, LibrarySort, Manga, MangaStatus};
use noctra_plugin_api::{MangaDetails, MangaEntry};
use rusqlite::{OptionalExtension, Row, params};

const MANGA_COLUMNS: &str = "id, source_id, key, title, cover_url, url, description, authors, artists, \
     genres, status, in_library, added_at, details_fetched_at";

fn manga_from_row(r: &Row<'_>) -> rusqlite::Result<Manga> {
    Ok(Manga {
        id: r.get(0)?,
        source_id: r.get(1)?,
        key: r.get(2)?,
        title: r.get(3)?,
        cover_url: r.get(4)?,
        url: r.get(5)?,
        description: r.get(6)?,
        authors: from_json(r.get(7)?),
        artists: from_json(r.get(8)?),
        genres: from_json(r.get(9)?),
        status: MangaStatus::from_str(&r.get::<_, String>(10)?),
        in_library: r.get(11)?,
        added_at: r.get(12)?,
        details_fetched_at: r.get(13)?,
    })
}

impl Database {
    pub fn manga(&self, id: i64) -> Result<Manga> {
        self.with(|c| {
            c.query_row(&format!("SELECT {MANGA_COLUMNS} FROM manga WHERE id = ?1"), [id], manga_from_row)
                .optional()?
                .ok_or_else(|| CoreError::not_found(format!("manga {id}")))
        })
    }

    pub fn find_manga(&self, source_id: &str, key: &str) -> Result<Option<Manga>> {
        self.with(|c| {
            Ok(c.query_row(
                &format!("SELECT {MANGA_COLUMNS} FROM manga WHERE source_id = ?1 AND key = ?2"),
                params![source_id, key],
                manga_from_row,
            )
            .optional()?)
        })
    }

    /// Ensures a row exists for a listing entry and returns its id. Existing
    /// details are kept; only a missing cover is filled in.
    pub fn ensure_manga(&self, source_id: &str, entry: &MangaEntry) -> Result<i64> {
        self.with(|c| {
            c.execute(
                "INSERT INTO manga (source_id, key, title, cover_url) VALUES (?1, ?2, ?3, ?4)
                 ON CONFLICT (source_id, key) DO UPDATE SET
                    cover_url = COALESCE(manga.cover_url, excluded.cover_url)",
                params![source_id, entry.key, entry.title, entry.cover_url],
            )?;
            Ok(c.query_row(
                "SELECT id FROM manga WHERE source_id = ?1 AND key = ?2",
                params![source_id, entry.key],
                |r| r.get(0),
            )?)
        })
    }

    /// Stores freshly fetched details, keeping library state.
    pub fn save_details(&self, source_id: &str, d: &MangaDetails) -> Result<i64> {
        let status = MangaStatus::from(d.status).as_str();
        self.with(|c| {
            c.execute(
                "INSERT INTO manga (source_id, key, title, cover_url, url, description, authors, artists,
                                    genres, status, details_fetched_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11)
                 ON CONFLICT (source_id, key) DO UPDATE SET
                    title = excluded.title,
                    cover_url = COALESCE(excluded.cover_url, manga.cover_url),
                    url = excluded.url,
                    description = excluded.description,
                    authors = excluded.authors,
                    artists = excluded.artists,
                    genres = excluded.genres,
                    status = excluded.status,
                    details_fetched_at = excluded.details_fetched_at",
                params![
                    source_id,
                    d.key,
                    d.title,
                    d.cover_url,
                    d.url,
                    d.description,
                    to_json(&d.authors),
                    to_json(&d.artists),
                    to_json(&d.genres),
                    status,
                    now()
                ],
            )?;
            Ok(c.query_row("SELECT id FROM manga WHERE source_id = ?1 AND key = ?2", params![source_id, d.key], |r| {
                r.get(0)
            })?)
        })
    }

    pub fn set_in_library(&self, manga_id: i64, in_library: bool) -> Result<()> {
        self.with(|c| {
            let changed = c.execute(
                "UPDATE manga SET in_library = ?2,
                    added_at = CASE WHEN ?2 THEN COALESCE(added_at, ?3) ELSE NULL END
                 WHERE id = ?1",
                params![manga_id, in_library, now()],
            )?;
            if changed == 0 {
                return Err(CoreError::not_found(format!("manga {manga_id}")));
            }
            if !in_library {
                c.execute("DELETE FROM manga_categories WHERE manga_id = ?1", [manga_id])?;
            }
            Ok(())
        })
    }

    /// Other library entries that look like the same series as `manga_id`:
    /// the same title, ignoring case, spaces and punctuation. Usually the
    /// series added earlier from another source.
    pub fn library_duplicates(&self, manga_id: i64) -> Result<Vec<Manga>> {
        let key = super::migrate::title_key(&self.manga(manga_id)?.title);
        if key.is_empty() {
            return Ok(Vec::new());
        }
        self.with(|c| {
            let mut stmt = c.prepare_cached(&format!(
                "SELECT {MANGA_COLUMNS} FROM manga WHERE in_library = 1 AND id != ?1 ORDER BY added_at, id"
            ))?;
            let all = stmt.query_map([manga_id], manga_from_row)?.collect::<rusqlite::Result<Vec<_>>>()?;
            Ok(all.into_iter().filter(|m| super::migrate::title_key(&m.title) == key).collect())
        })
    }

    /// Keys of library manga for `source_id`, for marking listing items.
    pub fn library_keys(&self, source_id: &str) -> Result<std::collections::HashSet<String>> {
        self.with(|c| {
            let mut stmt = c.prepare_cached("SELECT key FROM manga WHERE source_id = ?1 AND in_library = 1")?;
            let keys = stmt.query_map([source_id], |r| r.get(0))?.collect::<rusqlite::Result<_>>()?;
            Ok(keys)
        })
    }

    /// Library entries to check for new chapters: (id, source, key). With `skip_completed`,
    /// series their source marks as completed are left out.
    pub fn library_ids(&self, skip_completed: bool) -> Result<Vec<(i64, String, String)>> {
        self.with(|c| {
            let mut stmt = c.prepare(
                "SELECT id, source_id, key FROM manga
                 WHERE in_library = 1 AND NOT (?1 AND status = 'completed')",
            )?;
            let rows = stmt
                .query_map([skip_completed], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))?
                .collect::<rusqlite::Result<_>>()?;
            Ok(rows)
        })
    }

    pub fn library(&self, sort: LibrarySort, query: Option<&str>) -> Result<Vec<LibraryItem>> {
        let order = match sort {
            LibrarySort::Title => "m.title COLLATE NOCASE ASC",
            LibrarySort::LastRead => "last_read_at DESC NULLS LAST, m.title COLLATE NOCASE",
            LibrarySort::LatestChapter => "latest_upload_at DESC NULLS LAST, m.title COLLATE NOCASE",
            LibrarySort::Unread => "unread DESC, m.title COLLATE NOCASE",
            LibrarySort::DateAdded => "m.added_at DESC",
        };
        let pattern = query.map(str::trim).filter(|q| !q.is_empty()).map(|q| format!("%{q}%"));
        self.with(|c| {
            let sql = format!(
                "SELECT m.id, m.source_id, m.title, m.cover_url, m.added_at,
                        COUNT(ch.id) AS total,
                        COALESCE(SUM(ch.read = 0), 0) AS unread,
                        MAX(ch.last_read_at) AS last_read_at,
                        MAX(ch.uploaded_at) AS latest_upload_at,
                        COALESCE(SUM(ch.is_new = 1 AND ch.read = 0), 0) AS new_count,
                        (SELECT GROUP_CONCAT(mc.category_id) FROM manga_categories mc
                          WHERE mc.manga_id = m.id) AS category_ids
                 FROM manga m LEFT JOIN chapters ch ON ch.manga_id = m.id
                 WHERE m.in_library = 1 AND (?1 IS NULL OR m.title LIKE ?1)
                 GROUP BY m.id
                 ORDER BY {order}"
            );
            let mut stmt = c.prepare(&sql)?;
            let items = stmt
                .query_map([pattern], |r| {
                    Ok(LibraryItem {
                        manga_id: r.get(0)?,
                        source_id: r.get(1)?,
                        title: r.get(2)?,
                        cover_url: r.get(3)?,
                        added_at: r.get::<_, Option<i64>>(4)?.unwrap_or_default(),
                        total_chapters: r.get(5)?,
                        unread_count: r.get(6)?,
                        last_read_at: r.get(7)?,
                        latest_upload_at: r.get(8)?,
                        new_count: r.get(9)?,
                        category_ids: r
                            .get::<_, Option<String>>(10)?
                            .map(|ids| ids.split(',').filter_map(|id| id.parse().ok()).collect())
                            .unwrap_or_default(),
                    })
                })?
                .collect::<rusqlite::Result<_>>()?;
            Ok(items)
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn library_duplicates_match_title_across_sources() {
        let db = Database::in_memory().unwrap();
        let add = |src: &str, key: &str, title: &str| {
            db.ensure_manga(src, &MangaEntry { key: key.into(), title: title.into(), cover_url: None }).unwrap()
        };
        let old = add("a", "/x", "Solo Leveling");
        let other = add("a", "/y", "Something Else");
        add("c", "/x", "solo leveling"); // same title, not in the library
        let new = add("b", "/x", "Solo-Leveling ");
        db.set_in_library(old, true).unwrap();
        db.set_in_library(other, true).unwrap();

        let dups: Vec<i64> = db.library_duplicates(new).unwrap().into_iter().map(|m| m.id).collect();
        assert_eq!(dups, vec![old]);
        // The entry itself is never its own duplicate.
        assert!(db.library_duplicates(old).unwrap().is_empty());
    }

    fn entry(key: &str) -> MangaEntry {
        MangaEntry { key: key.into(), title: format!("Title {key}"), cover_url: None }
    }

    #[test]
    fn ensure_then_details_then_library() {
        let db = Database::in_memory().unwrap();
        let id = db.ensure_manga("src", &entry("/a")).unwrap();
        assert_eq!(db.ensure_manga("src", &entry("/a")).unwrap(), id, "idempotent");

        let details = MangaDetails {
            key: "/a".into(),
            title: "Alpha".into(),
            genres: vec!["Action".into()],
            status: noctra_plugin_api::PublishStatus::Ongoing,
            ..Default::default()
        };
        assert_eq!(db.save_details("src", &details).unwrap(), id);
        let m = db.manga(id).unwrap();
        assert_eq!((m.title.as_str(), m.status, m.genres.len()), ("Alpha", MangaStatus::Ongoing, 1));
        assert!(!m.in_library);

        db.set_in_library(id, true).unwrap();
        let lib = db.library(LibrarySort::Title, None).unwrap();
        assert_eq!(lib.len(), 1);
        assert!(db.library_keys("src").unwrap().contains("/a"));
        assert_eq!(db.library(LibrarySort::Title, Some("zzz")).unwrap().len(), 0);

        db.set_in_library(id, false).unwrap();
        assert!(db.library(LibrarySort::Unread, None).unwrap().is_empty());
        assert!(matches!(db.set_in_library(999, true), Err(CoreError::NotFound { .. })));
    }

    #[test]
    fn update_can_skip_completed_series_and_counts_new_chapters() {
        use noctra_plugin_api::{ChapterEntry, PublishStatus};
        let db = Database::in_memory().unwrap();
        let ongoing = db.ensure_manga("src", &entry("/a")).unwrap();
        let done = db.ensure_manga("src", &entry("/b")).unwrap();
        for id in [ongoing, done] {
            db.set_in_library(id, true).unwrap();
        }
        let details = MangaDetails {
            key: "/b".into(),
            title: "Done".into(),
            status: PublishStatus::Completed,
            ..Default::default()
        };
        db.save_details("src", &details).unwrap();

        assert_eq!(db.library_ids(false).unwrap().len(), 2);
        let checked = db.library_ids(true).unwrap();
        assert_eq!(checked.len(), 1);
        assert_eq!(checked[0].0, ongoing, "completed series are skipped");

        let ch = |k: &str| ChapterEntry { key: k.into(), ..Default::default() };
        db.sync_chapters(ongoing, &[ch("/1")]).unwrap();
        let new_count = |db: &Database| {
            db.library(LibrarySort::Title, None).unwrap().into_iter().find(|i| i.manga_id == ongoing).unwrap().new_count
        };
        assert_eq!(new_count(&db), 0, "the first fetch is not news");
        db.sync_chapters(ongoing, &[ch("/3"), ch("/2"), ch("/1")]).unwrap();
        assert_eq!(new_count(&db), 2);
        let newest = db.chapters(ongoing).unwrap()[0].id;
        db.set_chapters_read(&[newest], true).unwrap();
        db.set_chapters_read(&[newest], false).unwrap();
        assert_eq!(new_count(&db), 1, "reading a chapter clears its new flag for good");
        db.mark_previous_read(newest).unwrap();
        assert_eq!(new_count(&db), 0);
    }

    #[test]
    fn new_chapters_download_only_for_series_being_read() {
        use noctra_plugin_api::ChapterEntry;
        let db = Database::in_memory().unwrap();
        let reading = db.ensure_manga("src", &entry("/a")).unwrap();
        let unread = db.ensure_manga("src", &entry("/b")).unwrap();
        let ch = |k: &str| ChapterEntry { key: k.into(), ..Default::default() };
        for id in [reading, unread] {
            db.sync_chapters(id, &[ch("/1")]).unwrap();
        }
        let first = db.chapters(reading).unwrap()[0].id;
        db.set_chapters_read(&[first], true).unwrap();

        let before = db.max_chapter_id(reading).unwrap();
        db.sync_chapters(reading, &[ch("/3"), ch("/2"), ch("/1")]).unwrap();
        let keys: Vec<String> =
            db.new_chapters_to_download(reading, before).unwrap().into_iter().map(|c| c.key).collect();
        assert_eq!(keys, ["/2", "/3"], "oldest new chapter first");
        assert!(db.new_chapters_to_download(reading, db.max_chapter_id(reading).unwrap()).unwrap().is_empty());

        let before = db.max_chapter_id(unread).unwrap();
        db.sync_chapters(unread, &[ch("/2"), ch("/1")]).unwrap();
        assert!(db.new_chapters_to_download(unread, before).unwrap().is_empty(), "not started, so not downloaded");
    }

    #[test]
    fn new_unread_chapters_for_notifications() {
        use noctra_plugin_api::ChapterEntry;
        let db = Database::in_memory().unwrap();
        let id = db.ensure_manga("src", &entry("/a")).unwrap();
        let ch = |k: &str| ChapterEntry { key: k.into(), ..Default::default() };
        let before = db.max_chapter_id(id).unwrap();
        db.sync_chapters(id, &[ch("/1")]).unwrap();
        assert!(db.new_unread_chapters(id, before).unwrap().is_empty(), "the first fetch is not news");

        let before = db.max_chapter_id(id).unwrap();
        db.sync_chapters(id, &[ch("/3"), ch("/2"), ch("/1")]).unwrap();
        let fresh = db.new_unread_chapters(id, before).unwrap();
        let keys: Vec<&str> = fresh.iter().map(|c| c.key.as_str()).collect();
        assert_eq!(keys, ["/2", "/3"], "oldest new chapter first, even for unstarted series");
        db.set_chapters_read(&[fresh[0].id], true).unwrap();
        let keys: Vec<String> = db.new_unread_chapters(id, before).unwrap().into_iter().map(|c| c.key).collect();
        assert_eq!(keys, ["/3"]);
    }
}
