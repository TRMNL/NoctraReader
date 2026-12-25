use super::{Database, now};
use crate::error::{CoreError, Result};
use crate::model::{Chapter, HistoryItem};
use noctra_plugin_api::ChapterEntry;
use rusqlite::{OptionalExtension, Row, params};

const CHAPTER_COLUMNS: &str = "id, manga_id, key, title, number, uploaded_at, url, read, bookmarked, last_page, page_count, downloaded, fetched_at";

fn chapter_from_row(r: &Row<'_>) -> rusqlite::Result<Chapter> {
    Ok(Chapter {
        id: r.get(0)?,
        manga_id: r.get(1)?,
        key: r.get(2)?,
        title: r.get(3)?,
        number: r.get(4)?,
        uploaded_at: r.get(5)?,
        url: r.get(6)?,
        read: r.get(7)?,
        bookmarked: r.get(8)?,
        last_page: r.get(9)?,
        page_count: r.get(10)?,
        downloaded: r.get(11)?,
        fetched_at: r.get(12)?,
    })
}

fn display_title(e: &ChapterEntry) -> String {
    match (&e.title, e.number) {
        (Some(t), _) if !t.trim().is_empty() => t.trim().to_owned(),
        (_, Some(n)) => format!("Chapter {}", format_number(n)),
        _ => e.key.clone(),
    }
}

pub(crate) fn format_number(n: f64) -> String {
    if n.fract() == 0.0 { format!("{}", n as i64) } else { format!("{n}") }
}

impl Database {
    /// Chapters of a manga, newest first (source order).
    pub fn chapters(&self, manga_id: i64) -> Result<Vec<Chapter>> {
        self.with(|c| {
            let mut stmt = c.prepare_cached(&format!(
                "SELECT {CHAPTER_COLUMNS} FROM chapters WHERE manga_id = ?1 ORDER BY source_order ASC"
            ))?;
            let rows = stmt.query_map([manga_id], chapter_from_row)?.collect::<rusqlite::Result<_>>()?;
            Ok(rows)
        })
    }

    pub fn chapter(&self, id: i64) -> Result<Chapter> {
        self.with(|c| {
            c.query_row(&format!("SELECT {CHAPTER_COLUMNS} FROM chapters WHERE id = ?1"), [id], chapter_from_row)
                .optional()?
                .ok_or_else(|| CoreError::not_found(format!("chapter {id}")))
        })
    }

    /// Replaces the chapter list with what the source returned, keeping read
    /// state for chapters that still exist. Returns how many are new.
    /// Saves a series' chapter list and returns how many chapters are new. Chapters that
    /// appear after the first fetch are flagged new until they are read.
    pub fn sync_chapters(&self, manga_id: i64, entries: &[ChapterEntry]) -> Result<u32> {
        let fetched_at = now();
        self.with(|c| {
            let tx = c.transaction()?;
            let mut added = 0;
            {
                let existing: std::collections::HashSet<String> = tx
                    .prepare_cached("SELECT key FROM chapters WHERE manga_id = ?1")?
                    .query_map([manga_id], |r| r.get(0))?
                    .collect::<rusqlite::Result<_>>()?;
                let mut upsert = tx.prepare_cached(
                    "INSERT INTO chapters (manga_id, key, title, number, uploaded_at, url, source_order, fetched_at, is_new)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)
                     ON CONFLICT (manga_id, key) DO UPDATE SET
                        title = excluded.title,
                        number = excluded.number,
                        uploaded_at = COALESCE(chapters.uploaded_at, excluded.uploaded_at),
                        url = excluded.url,
                        source_order = excluded.source_order,
                        fetched_at = excluded.fetched_at",
                )?;
                for (order, e) in entries.iter().enumerate() {
                    let is_new = !existing.contains(&e.key);
                    if is_new {
                        added += 1;
                    }
                    upsert.execute(params![
                        manga_id,
                        e.key,
                        display_title(e),
                        e.number,
                        e.uploaded_at,
                        e.url,
                        order as i64,
                        fetched_at,
                        // The first fetch of a series is its back catalogue, not news.
                        is_new && !existing.is_empty()
                    ])?;
                }
                // Chapters the source no longer lists were removed upstream.
                let listed: std::collections::HashSet<&str> = entries.iter().map(|e| e.key.as_str()).collect();
                let mut delete = tx.prepare_cached("DELETE FROM chapters WHERE manga_id = ?1 AND key = ?2")?;
                for gone in existing.iter().filter(|k| !listed.contains(k.as_str())) {
                    delete.execute(params![manga_id, gone])?;
                }
            }
            tx.commit()?;
            Ok(added)
        })
    }

    /// The highest chapter id of a series (0 when it has none). Chapters added
    /// later get higher ids, so this marks where a sync starts.
    pub fn max_chapter_id(&self, manga_id: i64) -> Result<i64> {
        self.with(|c| {
            Ok(c.query_row("SELECT COALESCE(MAX(id), 0) FROM chapters WHERE manga_id = ?1", [manga_id], |r| r.get(0))?)
        })
    }

    /// Chapters added to a series after `after_id` that are new and unread, oldest
    /// first, for update notifications.
    pub fn new_unread_chapters(&self, manga_id: i64, after_id: i64) -> Result<Vec<Chapter>> {
        self.with(|c| {
            let mut stmt = c.prepare_cached(&format!(
                "SELECT {CHAPTER_COLUMNS} FROM chapters
                 WHERE manga_id = ?1 AND id > ?2 AND is_new = 1 AND read = 0
                 ORDER BY source_order DESC"
            ))?;
            let rows =
                stmt.query_map(params![manga_id, after_id], chapter_from_row)?.collect::<rusqlite::Result<_>>()?;
            Ok(rows)
        })
    }

    /// Chapters added to a series after `after_id` that are new, unread and not yet
    /// downloaded, newest last. Empty unless the user has read at least one chapter of
    /// the series, so only series being read are auto-downloaded.
    pub fn new_chapters_to_download(&self, manga_id: i64, after_id: i64) -> Result<Vec<Chapter>> {
        self.with(|c| {
            let mut stmt = c.prepare_cached(&format!(
                "SELECT {CHAPTER_COLUMNS} FROM chapters
                 WHERE manga_id = ?1 AND id > ?2 AND is_new = 1 AND read = 0 AND downloaded = 0
                   AND EXISTS (SELECT 1 FROM chapters r WHERE r.manga_id = ?1 AND r.read = 1)
                 ORDER BY source_order DESC"
            ))?;
            let rows =
                stmt.query_map(params![manga_id, after_id], chapter_from_row)?.collect::<rusqlite::Result<_>>()?;
            Ok(rows)
        })
    }

    pub fn set_chapters_read(&self, ids: &[i64], read: bool) -> Result<()> {
        self.set_chapters_read_with(ids, read, true)
    }

    /// Like [`Self::set_chapters_read`]; with `history` false, marking read
    /// leaves the reading history untouched (incognito mode).
    pub fn set_chapters_read_with(&self, ids: &[i64], read: bool, history: bool) -> Result<()> {
        self.with(|c| {
            let tx = c.transaction()?;
            {
                let mut stmt = tx.prepare_cached(
                    "UPDATE chapters SET read = ?2, last_page = CASE WHEN ?2 THEN last_page ELSE 0 END,
                        last_read_at = CASE WHEN ?2 AND ?4 THEN ?3 ELSE last_read_at END,
                        is_new = CASE WHEN ?2 THEN 0 ELSE is_new END,
                        -- For device sync: marking unread also undoes the other device's progress.
                        progress_at = CAST(unixepoch('subsec') * 1000 AS INTEGER),
                        reset_at = CASE WHEN ?2 THEN reset_at ELSE CAST(unixepoch('subsec') * 1000 AS INTEGER) END
                     WHERE id = ?1",
                )?;
                for id in ids {
                    stmt.execute(params![id, read, now(), history])?;
                }
            }
            tx.commit()?;
            Ok(())
        })
    }

    /// Marks every chapter numbered at or below `chapter_id`'s as read ("mark previous as read").
    pub fn mark_previous_read(&self, chapter_id: i64) -> Result<()> {
        self.mark_previous_read_with(chapter_id, true)
    }

    /// Like [`Self::mark_previous_read`]; with `history` false the reading history is left alone.
    pub fn mark_previous_read_with(&self, chapter_id: i64, history: bool) -> Result<()> {
        self.with(|c| {
            c.execute(
                "UPDATE chapters SET read = 1, is_new = 0,
                    last_read_at = CASE WHEN ?3 THEN COALESCE(last_read_at, ?2) ELSE last_read_at END
                 WHERE manga_id = (SELECT manga_id FROM chapters WHERE id = ?1)
                   AND source_order >= (SELECT source_order FROM chapters WHERE id = ?1)",
                params![chapter_id, now(), history],
            )?;
            Ok(())
        })
    }

    pub fn set_bookmarked(&self, chapter_id: i64, bookmarked: bool) -> Result<()> {
        self.with(|c| {
            c.execute("UPDATE chapters SET bookmarked = ?2 WHERE id = ?1", params![chapter_id, bookmarked])?;
            Ok(())
        })
    }

    pub fn set_progress(&self, chapter_id: i64, page: u32) -> Result<()> {
        self.with(|c| {
            c.execute(
                "UPDATE chapters SET last_page = ?2, last_read_at = ?3 WHERE id = ?1",
                params![chapter_id, page, now()],
            )?;
            Ok(())
        })
    }

    /// Remembers how many pages a chapter has, for progress bars.
    pub fn set_page_count(&self, chapter_id: i64, count: u32) -> Result<()> {
        self.with(|c| {
            c.execute("UPDATE chapters SET page_count = ?2 WHERE id = ?1", params![chapter_id, count])?;
            Ok(())
        })
    }

    pub fn set_downloaded(&self, chapter_ids: &[i64], downloaded: bool) -> Result<()> {
        self.with(|c| {
            let tx = c.transaction()?;
            {
                let mut stmt = tx.prepare_cached("UPDATE chapters SET downloaded = ?2 WHERE id = ?1")?;
                for id in chapter_ids {
                    stmt.execute(params![id, downloaded])?;
                }
            }
            tx.commit()?;
            Ok(())
        })
    }

    /// Where a chapter comes from: its source, its series' key and its own key. These stay
    /// the same across reinstalls and restores, unlike the chapter's id.
    pub fn chapter_origin(&self, chapter_id: i64) -> Result<ChapterOrigin> {
        self.with(|c| {
            Ok(c.query_row(
                "SELECT ch.id, m.source_id, m.key, ch.key, ch.downloaded
                 FROM chapters ch JOIN manga m ON m.id = ch.manga_id WHERE ch.id = ?1",
                params![chapter_id],
                ChapterOrigin::from_row,
            )?)
        })
    }

    /// [`Database::chapter_origin`] of every chapter.
    pub fn chapter_origins(&self) -> Result<Vec<ChapterOrigin>> {
        self.with(|c| {
            let mut stmt = c.prepare(
                "SELECT ch.id, m.source_id, m.key, ch.key, ch.downloaded
                 FROM chapters ch JOIN manga m ON m.id = ch.manga_id",
            )?;
            let rows = stmt.query_map([], ChapterOrigin::from_row)?;
            Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
        })
    }

    /// Forgets every download (after the files were deleted).
    pub fn clear_downloaded(&self) -> Result<()> {
        self.with(|c| {
            c.execute("UPDATE chapters SET downloaded = 0 WHERE downloaded = 1", [])?;
            Ok(())
        })
    }

    /// The most recently read chapter of each series, newest first.
    pub fn history(&self, limit: u32) -> Result<Vec<HistoryItem>> {
        self.with(|c| {
            let mut stmt = c.prepare_cached(
                "SELECT m.id, m.source_id, m.title, m.cover_url, ch.id, ch.title, ch.read, ch.last_page, ch.last_read_at, ch.page_count
                 FROM chapters ch JOIN manga m ON m.id = ch.manga_id
                 WHERE ch.id = (SELECT c2.id FROM chapters c2
                                WHERE c2.manga_id = ch.manga_id AND c2.last_read_at IS NOT NULL
                                ORDER BY c2.last_read_at DESC, c2.number DESC, c2.id DESC LIMIT 1)
                 ORDER BY ch.last_read_at DESC
                 LIMIT ?1",
            )?;
            let items = stmt
                .query_map([limit], |r| {
                    Ok(HistoryItem {
                        manga_id: r.get(0)?,
                        source_id: r.get(1)?,
                        manga_title: r.get(2)?,
                        cover_url: r.get(3)?,
                        chapter_id: r.get(4)?,
                        chapter_title: r.get(5)?,
                        chapter_read: r.get(6)?,
                        last_page: r.get(7)?,
                        read_at: r.get(8)?,
                        page_count: r.get(9)?,
                    })
                })?
                .collect::<rusqlite::Result<_>>()?;
            Ok(items)
        })
    }

    /// Forgets when a series (or, with None, every series) was read. Read
    /// marks and page positions are kept.
    pub fn clear_history(&self, manga_id: Option<i64>) -> Result<()> {
        self.with(|c| {
            c.execute("UPDATE chapters SET last_read_at = NULL WHERE ?1 IS NULL OR manga_id = ?1", [manga_id])?;
            Ok(())
        })
    }

    /// Highest chapter number marked read, for tracker sync.
    pub fn max_read_number(&self, manga_id: i64) -> Result<Option<f64>> {
        self.with(|c| {
            Ok(c.query_row("SELECT MAX(number) FROM chapters WHERE manga_id = ?1 AND read = 1", [manga_id], |r| {
                r.get(0)
            })?)
        })
    }

    /// The chapter to continue with: the oldest unread one, else the most recently read.
    pub fn next_chapter(&self, manga_id: i64) -> Result<Option<Chapter>> {
        // In order: the unfinished chapter opened most recently; the oldest unread
        // chapter after the newest one read; any unread chapter; the last one read.
        const QUERIES: [&str; 3] = [
            "WHERE manga_id = ?1 AND read = 0 AND last_read_at IS NOT NULL
             ORDER BY last_read_at DESC, source_order DESC",
            "WHERE manga_id = ?1 AND read = 0 AND source_order <
                 COALESCE((SELECT MIN(source_order) FROM chapters WHERE manga_id = ?1 AND read = 1), 9223372036854775807)
             ORDER BY source_order DESC",
            "WHERE manga_id = ?1
             ORDER BY read ASC, CASE WHEN read = 0 THEN -source_order ELSE 0 END ASC, last_read_at DESC",
        ];
        self.with(|c| {
            for filter in QUERIES {
                let found = c
                    .query_row(
                        &format!("SELECT {CHAPTER_COLUMNS} FROM chapters {filter} LIMIT 1"),
                        [manga_id],
                        chapter_from_row,
                    )
                    .optional()?;
                if found.is_some() {
                    return Ok(found);
                }
            }
            Ok(None)
        })
    }
}

/// See [`Database::chapter_origin`].
#[derive(Debug, Clone)]
pub struct ChapterOrigin {
    pub chapter_id: i64,
    pub source_id: String,
    pub manga_key: String,
    pub chapter_key: String,
    pub downloaded: bool,
}

impl ChapterOrigin {
    fn from_row(r: &rusqlite::Row<'_>) -> rusqlite::Result<Self> {
        Ok(Self {
            chapter_id: r.get(0)?,
            source_id: r.get(1)?,
            manga_key: r.get(2)?,
            chapter_key: r.get(3)?,
            downloaded: r.get(4)?,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use noctra_plugin_api::MangaEntry;

    fn ch(key: &str, n: f64) -> ChapterEntry {
        ChapterEntry { key: key.into(), number: Some(n), ..Default::default() }
    }

    #[test]
    fn sync_keeps_read_state_and_counts_new() {
        let db = Database::in_memory().unwrap();
        let m = db.ensure_manga("s", &MangaEntry { key: "/m".into(), title: "M".into(), cover_url: None }).unwrap();

        assert_eq!(db.sync_chapters(m, &[ch("/2", 2.0), ch("/1", 1.0)]).unwrap(), 2);
        let list = db.chapters(m).unwrap();
        assert_eq!(list[0].title, "Chapter 2");
        db.set_chapters_read(&[list[1].id], true).unwrap();

        assert_eq!(db.sync_chapters(m, &[ch("/3", 3.0), ch("/2", 2.0), ch("/1", 1.0)]).unwrap(), 1);
        let list = db.chapters(m).unwrap();
        assert_eq!(list.len(), 3);
        assert!(list[2].read, "read state survives a refresh");
        assert_eq!(db.max_read_number(m).unwrap(), Some(1.0));
        assert_eq!(db.next_chapter(m).unwrap().unwrap().key, "/2", "oldest unread");
        db.set_progress(list[0].id, 4).unwrap();
        assert_eq!(db.next_chapter(m).unwrap().unwrap().key, "/3", "the chapter being read comes first");
        db.clear_history(Some(m)).unwrap();

        db.mark_previous_read(list[0].id).unwrap();
        assert!(db.chapters(m).unwrap().iter().all(|c| c.read));

        assert_eq!(db.sync_chapters(m, &[ch("/3", 3.0)]).unwrap(), 0);
        assert_eq!(db.chapters(m).unwrap().len(), 1, "chapters removed upstream are dropped");
    }

    #[test]
    fn marking_read_without_history_leaves_history_alone() {
        let db = Database::in_memory().unwrap();
        let m = db.ensure_manga("s", &MangaEntry { key: "/m".into(), title: "M".into(), cover_url: None }).unwrap();
        db.sync_chapters(m, &[ch("/2", 2.0), ch("/1", 1.0)]).unwrap();
        let list = db.chapters(m).unwrap();

        db.set_chapters_read_with(&[list[1].id], true, false).unwrap();
        db.mark_previous_read_with(list[0].id, false).unwrap();
        assert!(db.chapters(m).unwrap().iter().all(|c| c.read), "read marks are still saved");
        assert!(db.history(10).unwrap().is_empty(), "but nothing shows in history");

        db.set_chapters_read(&[list[0].id], true).unwrap();
        assert_eq!(db.history(10).unwrap().len(), 1);
    }

    #[test]
    fn history_lists_the_latest_chapter_per_series() {
        let db = Database::in_memory().unwrap();
        let a = db.ensure_manga("s", &MangaEntry { key: "/a".into(), title: "A".into(), cover_url: None }).unwrap();
        let b = db.ensure_manga("s", &MangaEntry { key: "/b".into(), title: "B".into(), cover_url: None }).unwrap();
        db.sync_chapters(a, &[ch("/a2", 2.0), ch("/a1", 1.0)]).unwrap();
        db.sync_chapters(b, &[ch("/b1", 1.0)]).unwrap();
        let (a_ch, b_ch) = (db.chapters(a).unwrap(), db.chapters(b).unwrap());
        assert!(db.history(10).unwrap().is_empty(), "nothing read yet");

        db.set_progress(a_ch[1].id, 3).unwrap(); // a1
        db.set_progress(a_ch[0].id, 5).unwrap(); // a2, later
        db.set_progress(b_ch[0].id, 1).unwrap();
        let history = db.history(10).unwrap();
        assert_eq!(history.len(), 2, "one entry per series");
        assert!(history.iter().any(|h| h.manga_id == a && h.chapter_id == a_ch[0].id && h.last_page == 5));

        db.clear_history(Some(a)).unwrap();
        assert_eq!(db.history(10).unwrap().iter().map(|h| h.manga_id).collect::<Vec<_>>(), [b]);
        db.clear_history(None).unwrap();
        assert!(db.history(10).unwrap().is_empty());
    }
}
