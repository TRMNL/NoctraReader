//! Database upkeep for the Advanced settings.

use super::Database;
use crate::error::Result;

const SERIES_READER_MODE_PREFIX: &str = "reader.mode.series.";

impl Database {
    /// Removes series that were only browsed: not in the library, never read,
    /// bookmarked or downloaded, and with no tracking or categories. Their
    /// chapters go with them. Returns how many series were removed.
    pub fn remove_unused_manga(&self) -> Result<u32> {
        self.with(|c| {
            let n = c.execute(
                "DELETE FROM manga
                 WHERE in_library = 0
                   AND NOT EXISTS (SELECT 1 FROM chapters ch
                                   WHERE ch.manga_id = manga.id
                                     AND (ch.read = 1 OR ch.last_read_at IS NOT NULL OR ch.last_page > 0
                                          OR ch.downloaded = 1 OR ch.bookmarked = 1))
                   AND NOT EXISTS (SELECT 1 FROM tracks t WHERE t.manga_id = manga.id)
                   AND NOT EXISTS (SELECT 1 FROM manga_categories mc WHERE mc.manga_id = manga.id)
                   AND NOT EXISTS (SELECT 1 FROM reading_sessions rs WHERE rs.manga_id = manga.id)
                   AND NOT EXISTS (SELECT 1 FROM chapter_reads cr WHERE cr.manga_id = manga.id)
                   AND NOT EXISTS (SELECT 1 FROM page_bookmarks pb JOIN chapters ch ON ch.id = pb.chapter_id
                                   WHERE ch.manga_id = manga.id)",
                [],
            )?;
            // Reading modes kept for series that no longer exist.
            c.execute(
                "DELETE FROM kv WHERE substr(key, 1, length(?1)) = ?1
                   AND CAST(substr(key, length(?1) + 1) AS INTEGER) NOT IN (SELECT id FROM manga)",
                [SERIES_READER_MODE_PREFIX],
            )?;
            Ok(n as u32)
        })
    }

    /// Gives back the space freed by deletes.
    pub fn vacuum(&self) -> Result<()> {
        self.with(|c| Ok(c.execute_batch("VACUUM")?))
    }

    /// Forgets the reading mode chosen for each series. Returns how many there were.
    pub fn reset_series_reader_modes(&self) -> Result<u32> {
        self.with(|c| {
            Ok(c.execute("DELETE FROM kv WHERE substr(key, 1, length(?1)) = ?1", [SERIES_READER_MODE_PREFIX])? as u32)
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn seeded() -> Database {
        let db = Database::in_memory().unwrap();
        db.with(|c| {
            c.execute_batch(
                "INSERT INTO manga (id, source_id, key, title, in_library) VALUES
                   (1, 's', 'browsed', 'Browsed', 0),
                   (2, 's', 'lib', 'In library', 1),
                   (3, 's', 'read', 'Read once', 0),
                   (4, 's', 'tracked', 'Tracked', 0),
                   (5, 's', 'dl', 'Downloaded', 0),
                   (6, 's', 'pin', 'Page bookmark', 0),
                   (7, 's', 'stats', 'Reading time', 0);
                 INSERT INTO chapters (manga_id, key, title, fetched_at) VALUES (1, 'c', 'c', 0), (2, 'c', 'c', 0);
                 INSERT INTO chapters (manga_id, key, title, fetched_at, last_read_at) VALUES (3, 'c', 'c', 0, 5);
                 INSERT INTO chapters (manga_id, key, title, fetched_at, downloaded) VALUES (5, 'c', 'c', 0, 1);
                 INSERT INTO chapters (id, manga_id, key, title, fetched_at) VALUES (60, 6, 'c', 'c', 0);
                 INSERT INTO page_bookmarks (chapter_id, page, created_at) VALUES (60, 3, 0);
                 INSERT INTO reading_sessions (manga_id, started_at, seconds) VALUES (7, 0, 60);
                 INSERT INTO tracks (manga_id, service, remote_id, title, status) VALUES (4, 'mal', 1, 't', 'reading');
                 INSERT INTO kv (key, value) VALUES
                   ('reader.mode.series.1', 'Webtoon'), ('reader.mode.series.2', 'PagedLtr'), ('reader.mode', 'Webtoon');",
            )?;
            Ok(())
        })
        .unwrap();
        db
    }

    fn ids(db: &Database) -> Vec<i64> {
        db.with(|c| {
            let mut stmt = c.prepare("SELECT id FROM manga ORDER BY id")?;
            Ok(stmt.query_map([], |r| r.get(0))?.collect::<rusqlite::Result<_>>()?)
        })
        .unwrap()
    }

    #[test]
    fn clean_up_removes_only_series_that_were_just_browsed() {
        let db = seeded();
        assert_eq!(db.remove_unused_manga().unwrap(), 1);
        assert_eq!(ids(&db), vec![2, 3, 4, 5, 6, 7]);
        assert_eq!(db.get_setting("reader.mode.series.1").unwrap(), None);
        assert_eq!(db.get_setting("reader.mode.series.2").unwrap().as_deref(), Some("PagedLtr"));
        db.vacuum().unwrap();
    }

    #[test]
    fn reset_reader_modes_keeps_the_default_mode() {
        let db = seeded();
        assert_eq!(db.reset_series_reader_modes().unwrap(), 2);
        assert_eq!(db.get_setting("reader.mode").unwrap().as_deref(), Some("Webtoon"));
    }
}
