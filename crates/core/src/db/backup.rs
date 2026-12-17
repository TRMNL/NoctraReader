//! Library export and restore for backups. The file format lives in
//! `services/backup.rs`; these are the rows it is made of.

use super::{Database, from_json, now, to_json};
use crate::error::Result;
#[cfg(test)]
use rusqlite::OptionalExtension;
use rusqlite::params;
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BackupManga {
    pub source_id: String,
    pub key: String,
    pub title: String,
    #[serde(default)]
    pub cover_url: Option<String>,
    #[serde(default)]
    pub url: Option<String>,
    #[serde(default)]
    pub description: Option<String>,
    #[serde(default)]
    pub authors: Vec<String>,
    #[serde(default)]
    pub artists: Vec<String>,
    #[serde(default)]
    pub genres: Vec<String>,
    #[serde(default)]
    pub status: String,
    #[serde(default)]
    pub added_at: Option<i64>,
    #[serde(default)]
    pub chapters: Vec<BackupChapter>,
    #[serde(default)]
    pub tracks: Vec<BackupTrack>,
    /// Names of the library categories the series is in.
    #[serde(default)]
    pub categories: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BackupChapter {
    pub key: String,
    pub title: String,
    #[serde(default)]
    pub number: Option<f64>,
    #[serde(default)]
    pub uploaded_at: Option<i64>,
    #[serde(default)]
    pub url: Option<String>,
    #[serde(default)]
    pub source_order: i64,
    #[serde(default)]
    pub read: bool,
    #[serde(default)]
    pub bookmarked: bool,
    #[serde(default)]
    pub last_page: u32,
    #[serde(default)]
    pub page_count: u32,
    #[serde(default)]
    pub last_read_at: Option<i64>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub page_bookmarks: Vec<BackupPageBookmark>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BackupPageBookmark {
    pub page: u32,
    #[serde(default)]
    pub note: String,
    #[serde(default)]
    pub created_at: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BackupTrack {
    pub service: String,
    pub remote_id: i64,
    pub title: String,
    pub status: String,
    #[serde(default)]
    pub score: u32,
    #[serde(default)]
    pub chapters_read: u32,
    #[serde(default)]
    pub total_chapters: Option<u32>,
}

/// Reading stats for one series: time in the reader and chapters finished there.
/// Kept apart from [`BackupManga`] because stats also belong to series that were
/// read without being added to the library.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BackupSeriesStats {
    pub source_id: String,
    pub key: String,
    pub title: String,
    #[serde(default)]
    pub cover_url: Option<String>,
    #[serde(default)]
    pub genres: Vec<String>,
    #[serde(default)]
    pub sessions: Vec<BackupReadingSession>,
    #[serde(default)]
    pub chapter_reads: Vec<BackupChapterRead>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BackupReadingSession {
    pub started_at: i64,
    pub seconds: u32,
    #[serde(default)]
    pub pages: u32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BackupChapterRead {
    pub chapter_key: String,
    pub read_at: i64,
}

impl Database {
    /// Every series with reading stats, library or not.
    pub fn backup_reading_stats(&self) -> Result<Vec<BackupSeriesStats>> {
        self.with(|c| {
            let mut manga_stmt = c.prepare(
                "SELECT id, source_id, key, title, cover_url, genres FROM manga
                 WHERE id IN (SELECT manga_id FROM reading_sessions UNION SELECT manga_id FROM chapter_reads)
                 ORDER BY id",
            )?;
            let mut session_stmt = c.prepare(
                "SELECT started_at, seconds, pages FROM reading_sessions WHERE manga_id = ?1 ORDER BY started_at, id",
            )?;
            let mut read_stmt =
                c.prepare("SELECT chapter_key, read_at FROM chapter_reads WHERE manga_id = ?1 ORDER BY read_at")?;
            let rows: Vec<(i64, BackupSeriesStats)> = manga_stmt
                .query_map([], |r| {
                    Ok((
                        r.get(0)?,
                        BackupSeriesStats {
                            source_id: r.get(1)?,
                            key: r.get(2)?,
                            title: r.get(3)?,
                            cover_url: r.get(4)?,
                            genres: from_json(r.get(5)?),
                            sessions: Vec::new(),
                            chapter_reads: Vec::new(),
                        },
                    ))
                })?
                .collect::<rusqlite::Result<_>>()?;
            let mut out = Vec::with_capacity(rows.len());
            for (id, mut stats) in rows {
                stats.sessions = session_stmt
                    .query_map([id], |r| {
                        Ok(BackupReadingSession { started_at: r.get(0)?, seconds: r.get(1)?, pages: r.get(2)? })
                    })?
                    .collect::<rusqlite::Result<_>>()?;
                stats.chapter_reads = read_stmt
                    .query_map([id], |r| Ok(BackupChapterRead { chapter_key: r.get(0)?, read_at: r.get(1)? }))?
                    .collect::<rusqlite::Result<_>>()?;
                out.push(stats);
            }
            Ok(out)
        })
    }

    /// Adds a series' backed-up stats. Restoring the same backup twice counts
    /// nothing twice: sessions already here are skipped, and a chapter keeps the
    /// first time it was finished. Series that aren't here yet are added outside
    /// the library, so their stats have somewhere to live.
    pub fn restore_reading_stats(&self, s: &BackupSeriesStats) -> Result<()> {
        self.with(|c| {
            let tx = c.transaction()?;
            tx.execute(
                "INSERT INTO manga (source_id, key, title, cover_url, genres) VALUES (?1, ?2, ?3, ?4, ?5)
                 ON CONFLICT (source_id, key) DO UPDATE SET
                    cover_url = COALESCE(manga.cover_url, excluded.cover_url),
                    genres = CASE WHEN manga.genres = '[]' THEN excluded.genres ELSE manga.genres END",
                params![s.source_id, s.key, s.title, s.cover_url, to_json(&s.genres)],
            )?;
            let manga_id: i64 = tx.query_row(
                "SELECT id FROM manga WHERE source_id = ?1 AND key = ?2",
                params![s.source_id, s.key],
                |r| r.get(0),
            )?;
            {
                let mut session = tx.prepare_cached(
                    "INSERT INTO reading_sessions (manga_id, started_at, seconds, pages)
                     SELECT ?1, ?2, ?3, ?4 WHERE NOT EXISTS (
                        SELECT 1 FROM reading_sessions
                        WHERE manga_id = ?1 AND started_at = ?2 AND seconds = ?3 AND pages = ?4)",
                )?;
                for r in &s.sessions {
                    session.execute(params![
                        manga_id,
                        r.started_at,
                        r.seconds.min(super::stats::MAX_SESSION_SECONDS),
                        r.pages
                    ])?;
                }
                let mut read = tx.prepare_cached(
                    "INSERT INTO chapter_reads (manga_id, chapter_key, read_at) VALUES (?1, ?2, ?3)
                     ON CONFLICT (manga_id, chapter_key) DO UPDATE SET read_at = MIN(read_at, excluded.read_at)",
                )?;
                for r in &s.chapter_reads {
                    read.execute(params![manga_id, r.chapter_key, r.read_at])?;
                }
            }
            tx.commit()?;
            Ok(())
        })
    }

    /// Every library series with its chapters' reading state and tracks.
    pub fn backup_library(&self) -> Result<Vec<BackupManga>> {
        self.with(|c| {
            let mut manga_stmt = c.prepare(
                "SELECT id, source_id, key, title, cover_url, url, description, authors, artists, genres, status, added_at
                 FROM manga WHERE in_library = 1 ORDER BY id",
            )?;
            let mut chapter_stmt = c.prepare(
                "SELECT key, title, number, uploaded_at, url, source_order, read, bookmarked, last_page, page_count, last_read_at
                 FROM chapters WHERE manga_id = ?1 ORDER BY source_order",
            )?;
            let mut track_stmt = c.prepare(
                "SELECT service, remote_id, title, status, score, chapters_read, total_chapters
                 FROM tracks WHERE manga_id = ?1",
            )?;
            let mut page_bookmark_stmt = c.prepare(
                "SELECT b.page, b.note, b.created_at FROM page_bookmarks b JOIN chapters ch ON ch.id = b.chapter_id
                 WHERE ch.manga_id = ?1 AND ch.key = ?2 ORDER BY b.page",
            )?;
            let mut category_stmt = c.prepare(
                "SELECT cat.name FROM manga_categories mc JOIN categories cat ON cat.id = mc.category_id
                 WHERE mc.manga_id = ?1 ORDER BY cat.position, cat.id",
            )?;
            let rows: Vec<(i64, BackupManga)> = manga_stmt
                .query_map([], |r| {
                    Ok((
                        r.get(0)?,
                        BackupManga {
                            source_id: r.get(1)?,
                            key: r.get(2)?,
                            title: r.get(3)?,
                            cover_url: r.get(4)?,
                            url: r.get(5)?,
                            description: r.get(6)?,
                            authors: from_json(r.get(7)?),
                            artists: from_json(r.get(8)?),
                            genres: from_json(r.get(9)?),
                            status: r.get(10)?,
                            added_at: r.get(11)?,
                            chapters: Vec::new(),
                            tracks: Vec::new(),
                            categories: Vec::new(),
                        },
                    ))
                })?
                .collect::<rusqlite::Result<_>>()?;
            let mut out = Vec::with_capacity(rows.len());
            for (id, mut manga) in rows {
                manga.chapters = chapter_stmt
                    .query_map([id], |r| {
                        Ok(BackupChapter {
                            key: r.get(0)?,
                            title: r.get(1)?,
                            number: r.get(2)?,
                            uploaded_at: r.get(3)?,
                            url: r.get(4)?,
                            source_order: r.get(5)?,
                            read: r.get(6)?,
                            bookmarked: r.get(7)?,
                            last_page: r.get(8)?,
                            page_count: r.get(9)?,
                            last_read_at: r.get(10)?,
                            page_bookmarks: Vec::new(),
                        })
                    })?
                    .collect::<rusqlite::Result<_>>()?;
                for ch in &mut manga.chapters {
                    ch.page_bookmarks = page_bookmark_stmt
                        .query_map(params![id, ch.key], |r| {
                            Ok(BackupPageBookmark { page: r.get(0)?, note: r.get(1)?, created_at: r.get(2)? })
                        })?
                        .collect::<rusqlite::Result<_>>()?;
                }
                manga.tracks = track_stmt
                    .query_map([id], |r| {
                        Ok(BackupTrack {
                            service: r.get(0)?,
                            remote_id: r.get(1)?,
                            title: r.get(2)?,
                            status: r.get(3)?,
                            score: r.get(4)?,
                            chapters_read: r.get(5)?,
                            total_chapters: r.get(6)?,
                        })
                    })?
                    .collect::<rusqlite::Result<_>>()?;
                manga.categories = category_stmt.query_map([id], |r| r.get(0))?.collect::<rusqlite::Result<_>>()?;
                out.push(manga);
            }
            Ok(out)
        })
    }

    /// Adds a backed-up series to the library, merging with what is already
    /// here: nothing read is ever marked unread. Returns the chapters restored.
    pub fn restore_manga(&self, m: &BackupManga) -> Result<u32> {
        let fetched_at = now();
        self.with(|c| {
            let tx = c.transaction()?;
            tx.execute(
                "INSERT INTO manga (source_id, key, title, cover_url, url, description, authors, artists, genres,
                                    status, in_library, added_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, 1, ?11)
                 ON CONFLICT (source_id, key) DO UPDATE SET
                    in_library = 1,
                    added_at = COALESCE(manga.added_at, excluded.added_at),
                    cover_url = COALESCE(manga.cover_url, excluded.cover_url),
                    description = COALESCE(manga.description, excluded.description)",
                params![
                    m.source_id,
                    m.key,
                    m.title,
                    m.cover_url,
                    m.url,
                    m.description,
                    to_json(&m.authors),
                    to_json(&m.artists),
                    to_json(&m.genres),
                    if m.status.is_empty() { "unknown" } else { m.status.as_str() },
                    m.added_at.unwrap_or(fetched_at),
                ],
            )?;
            let manga_id: i64 = tx.query_row(
                "SELECT id FROM manga WHERE source_id = ?1 AND key = ?2",
                params![m.source_id, m.key],
                |r| r.get(0),
            )?;
            {
                let mut upsert = tx.prepare_cached(
                    "INSERT INTO chapters (manga_id, key, title, number, uploaded_at, url, source_order, read,
                                           bookmarked, last_page, page_count, last_read_at, fetched_at)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)
                     ON CONFLICT (manga_id, key) DO UPDATE SET
                        read = chapters.read OR excluded.read,
                        bookmarked = chapters.bookmarked OR excluded.bookmarked,
                        last_page = MAX(chapters.last_page, excluded.last_page),
                        page_count = MAX(chapters.page_count, excluded.page_count),
                        last_read_at = MAX(COALESCE(chapters.last_read_at, 0), COALESCE(excluded.last_read_at, 0))",
                )?;
                for ch in &m.chapters {
                    upsert.execute(params![
                        manga_id,
                        ch.key,
                        ch.title,
                        ch.number,
                        ch.uploaded_at,
                        ch.url,
                        ch.source_order,
                        ch.read,
                        ch.bookmarked,
                        ch.last_page,
                        ch.page_count,
                        ch.last_read_at,
                        fetched_at,
                    ])?;
                }
                // Page bookmarks already here win: a restore never overwrites a note.
                let mut page_bookmark = tx.prepare_cached(
                    "INSERT OR IGNORE INTO page_bookmarks (chapter_id, page, note, created_at)
                     SELECT id, ?3, ?4, ?5 FROM chapters WHERE manga_id = ?1 AND key = ?2",
                )?;
                for ch in &m.chapters {
                    for b in &ch.page_bookmarks {
                        let created_at = if b.created_at > 0 { b.created_at } else { fetched_at };
                        page_bookmark.execute(params![manga_id, ch.key, b.page, b.note, created_at])?;
                    }
                }
                // MAX(.., 0) above turns "never read" into 0; put NULL back.
                tx.execute("UPDATE chapters SET last_read_at = NULL WHERE manga_id = ?1 AND last_read_at = 0", [manga_id])?;
                let mut track = tx.prepare_cached(
                    "INSERT OR IGNORE INTO tracks (manga_id, service, remote_id, title, status, score, chapters_read, total_chapters)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
                )?;
                for t in &m.tracks {
                    track.execute(params![
                        manga_id,
                        t.service,
                        t.remote_id,
                        t.title,
                        t.status,
                        t.score,
                        t.chapters_read,
                        t.total_chapters
                    ])?;
                }
            }
            tx.commit()?;
            Ok(m.chapters.len() as u32)
        })
    }

    /// Settings worth carrying to another device (no account tokens).
    pub fn portable_settings(&self) -> Result<Vec<(String, String)>> {
        self.with(|c| {
            let mut stmt = c.prepare("SELECT key, value FROM kv ORDER BY key")?;
            let rows: Vec<(String, String)> =
                stmt.query_map([], |r| Ok((r.get(0)?, r.get(1)?)))?.collect::<rusqlite::Result<_>>()?;
            Ok(rows.into_iter().filter(|(k, _)| is_portable_setting(k)).collect())
        })
    }

    pub fn installed_plugin_ids(&self) -> Result<Vec<String>> {
        self.with(|c| {
            let mut stmt = c.prepare("SELECT id FROM plugins ORDER BY id")?;
            let ids = stmt.query_map([], |r| r.get(0))?.collect::<rusqlite::Result<_>>()?;
            Ok(ids)
        })
    }

    #[cfg(test)]
    pub fn chapter_last_read_at(&self, manga_id: i64, key: &str) -> Result<Option<i64>> {
        self.with(|c| {
            Ok(c.query_row(
                "SELECT last_read_at FROM chapters WHERE manga_id = ?1 AND key = ?2",
                params![manga_id, key],
                |r| r.get(0),
            )
            .optional()?
            .flatten())
        })
    }
}

/// Tracker tokens and one-time markers stay on the device they belong to.
/// Settings that belong in a backup. Account data, one-time markers and the automatic
/// backup settings (a folder only this device can open) stay where they are.
pub fn is_portable_setting(key: &str) -> bool {
    !(key.starts_with("mal.") || key.ends_with("_seeded") || key.starts_with("backup."))
}

#[cfg(test)]
mod tests {
    use super::*;
    use noctra_plugin_api::{ChapterEntry, MangaEntry};

    #[test]
    fn auto_backup_settings_stay_on_the_device() {
        assert!(!is_portable_setting("backup.folder"));
        assert!(!is_portable_setting("backup.auto_interval"));
        assert!(is_portable_setting("reader.mode"));
    }

    #[test]
    fn backup_round_trip_merges_without_losing_progress() {
        let db = Database::in_memory().unwrap();
        let id = db.ensure_manga("src", &MangaEntry { key: "/m".into(), title: "M".into(), cover_url: None }).unwrap();
        db.set_in_library(id, true).unwrap();
        let entries: Vec<ChapterEntry> = [3.0, 2.0, 1.0]
            .iter()
            .map(|n| ChapterEntry { key: format!("/{n}"), number: Some(*n), ..Default::default() })
            .collect();
        db.sync_chapters(id, &entries).unwrap();
        let chapters = db.chapters(id).unwrap();
        db.set_chapters_read(&[chapters[2].id], true).unwrap();
        db.set_progress(chapters[0].id, 7).unwrap();
        db.set_setting("ui.theme_id", "ember").unwrap();
        db.set_setting("mal.tokens", "secret").unwrap();
        let webtoons = db.create_category("Webtoons").unwrap();
        db.set_manga_categories(&[id], &[webtoons.id]).unwrap();
        db.save_page_bookmark(chapters[1].id, 5, "the reveal").unwrap();

        let backup = db.backup_library().unwrap();
        assert_eq!(backup.len(), 1);
        assert_eq!(backup[0].chapters.len(), 3);
        assert_eq!(backup[0].categories, ["Webtoons"]);
        let settings = db.portable_settings().unwrap();
        assert!(settings.iter().any(|(k, _)| k == "ui.theme_id"));
        assert!(!settings.iter().any(|(k, _)| k == "mal.tokens"), "tokens are not exported");

        // Restore into a fresh database.
        let fresh = Database::in_memory().unwrap();
        assert_eq!(fresh.restore_manga(&backup[0]).unwrap(), 3);
        let (restored_id, _, _) = fresh.library_ids(false).unwrap()[0].clone();
        let restored = fresh.chapters(restored_id).unwrap();
        assert!(restored[2].read);
        assert_eq!(restored[0].last_page, 7);
        assert!(fresh.chapter_last_read_at(restored_id, "/2").unwrap().is_none(), "never-read stays unset");
        let marks = fresh.page_bookmarks(restored_id).unwrap();
        assert_eq!(marks.len(), 1);
        assert_eq!((marks[0].chapter_id, marks[0].page, marks[0].note.as_str()), (restored[1].id, 5, "the reveal"));

        // Restoring onto a library with newer progress keeps the newer progress.
        db.set_progress(chapters[0].id, 12).unwrap();
        db.save_page_bookmark(chapters[1].id, 5, "edited").unwrap();
        db.restore_manga(&backup[0]).unwrap();
        assert_eq!(db.chapters(id).unwrap()[0].last_page, 12);
        assert_eq!(db.page_bookmarks(id).unwrap()[0].note, "edited", "restores don't overwrite notes");
    }

    #[test]
    fn reading_stats_round_trip_without_double_counting() {
        let db = Database::in_memory().unwrap();
        // One series in the library, one only read from Browse.
        let lib =
            db.ensure_manga("src", &MangaEntry { key: "/lib".into(), title: "Lib".into(), cover_url: None }).unwrap();
        db.set_in_library(lib, true).unwrap();
        let browsed =
            db.ensure_manga("src", &MangaEntry { key: "/b".into(), title: "Browsed".into(), cover_url: None }).unwrap();
        for id in [lib, browsed] {
            let entries = vec![ChapterEntry { key: "/1".into(), number: Some(1.0), ..Default::default() }];
            db.sync_chapters(id, &entries).unwrap();
            let ch = db.chapters(id).unwrap()[0].id;
            db.record_reading(ch, 600, 20, true).unwrap();
        }
        let before = db.reading_stats(0, i64::MAX, 0).unwrap();
        assert_eq!((before.chapters_read, before.seconds, before.pages), (2, 1200, 40));

        let stats = db.backup_reading_stats().unwrap();
        assert_eq!(stats.len(), 2, "series read outside the library are included");

        let fresh = Database::in_memory().unwrap();
        for s in &stats {
            fresh.restore_reading_stats(s).unwrap();
        }
        let after = fresh.reading_stats(0, i64::MAX, 0).unwrap();
        assert_eq!((after.chapters_read, after.seconds, after.pages), (2, 1200, 40));
        assert_eq!(after.series_count, 2);
        assert!(fresh.library_ids(false).unwrap().is_empty(), "stats alone don't add series to the library");

        // Restoring again, or onto the device the backup came from, changes nothing.
        for s in &stats {
            fresh.restore_reading_stats(s).unwrap();
            db.restore_reading_stats(s).unwrap();
        }
        let again = fresh.reading_stats(0, i64::MAX, 0).unwrap();
        assert_eq!((again.chapters_read, again.seconds, again.pages), (2, 1200, 40));
        let same = db.reading_stats(0, i64::MAX, 0).unwrap();
        assert_eq!((same.chapters_read, same.seconds, same.pages), (2, 1200, 40));
    }
}
