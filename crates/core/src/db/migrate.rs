//! Moving a series' reading state to the same series on another source.

use super::{Database, now};
use crate::error::{CoreError, Result};
use rusqlite::{Transaction, params};
use std::collections::HashMap;

/// How a migration went, for the confirmation message.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct MigrationResult {
    /// The series it moved to.
    pub manga_id: i64,
    /// Chapters on the new source that took over a chapter's state (read
    /// mark, bookmark, page and reading time).
    pub chapters_matched: u32,
    /// Chapters on the new source marked read because they come before the
    /// last chapter read on the old one.
    pub chapters_marked_read: u32,
    /// Tracker links carried over.
    pub tracks_moved: u32,
}

/// One old chapter's state.
#[derive(Debug, Clone, Default)]
struct ChapterState {
    read: bool,
    bookmarked: bool,
    last_page: u32,
    last_read_at: Option<i64>,
}

impl ChapterState {
    /// Two releases of one chapter (e.g. by different groups): keep the most of both.
    fn merge(&mut self, other: &ChapterState) {
        self.read |= other.read;
        self.bookmarked |= other.bookmarked;
        if other.last_read_at > self.last_read_at {
            self.last_read_at = other.last_read_at;
            self.last_page = other.last_page;
        }
    }
}

/// Chapters are matched by number when both sides have one, else by title.
/// Also used to spot the same series in the library under another source.
pub(super) fn title_key(title: &str) -> String {
    title.chars().filter(|c| c.is_alphanumeric()).flat_map(char::to_lowercase).collect()
}

/// Numbers are compared to the thousandth, so 10.5 from one site meets 10.50 from another.
fn number_key(n: f64) -> i64 {
    (n * 1000.0).round() as i64
}

impl Database {
    /// Copies reading progress, history, tracker links and the library entry
    /// from `from` to `to`. The chapter list of `to` must already be loaded.
    ///
    /// With `keep_old`, `from` stays as it was (a copy). Otherwise it leaves
    /// the library and the history, and its tracker links move to `to`.
    pub fn migrate_manga(&self, from: i64, to: i64, keep_old: bool) -> Result<MigrationResult> {
        if from == to {
            return Err(CoreError::Source { reason: "That is the series being migrated".into() });
        }
        self.with(|c| {
            let tx = c.transaction()?;
            let result = migrate(&tx, from, to, keep_old)?;
            tx.commit()?;
            Ok(result)
        })
    }
}

fn migrate(tx: &Transaction<'_>, from: i64, to: i64, keep_old: bool) -> Result<MigrationResult> {
    let added_at: Option<i64> = tx.query_row("SELECT added_at FROM manga WHERE id = ?1", [from], |r| r.get(0))?;
    tx.query_row("SELECT id FROM manga WHERE id = ?1", [to], |r| r.get::<_, i64>(0))?;

    // The old chapters' state, by number and by title.
    let mut by_number: HashMap<i64, ChapterState> = HashMap::new();
    let mut by_title: HashMap<String, ChapterState> = HashMap::new();
    let mut max_read: Option<f64> = None;
    {
        let mut stmt = tx.prepare(
            "SELECT number, title, read, bookmarked, last_page, last_read_at FROM chapters
             WHERE manga_id = ?1 AND (read = 1 OR bookmarked = 1 OR last_page > 0 OR last_read_at IS NOT NULL)",
        )?;
        let rows = stmt.query_map([from], |r| {
            let state =
                ChapterState { read: r.get(2)?, bookmarked: r.get(3)?, last_page: r.get(4)?, last_read_at: r.get(5)? };
            Ok((r.get::<_, Option<f64>>(0)?, r.get::<_, String>(1)?, state))
        })?;
        for row in rows {
            let (number, title, state) = row?;
            if let (true, Some(n)) = (state.read, number) {
                max_read = Some(max_read.map_or(n, |m: f64| m.max(n)));
            }
            match number {
                Some(n) => by_number.entry(number_key(n)).or_default().merge(&state),
                None => by_title.entry(title_key(&title)).or_default().merge(&state),
            }
        }
    }

    let mut out = MigrationResult { manga_id: to, chapters_matched: 0, chapters_marked_read: 0, tracks_moved: 0 };
    {
        let targets: Vec<(i64, Option<f64>, String)> = tx
            .prepare("SELECT id, number, title FROM chapters WHERE manga_id = ?1")?
            .query_map([to], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))?
            .collect::<rusqlite::Result<_>>()?;
        let mut apply = tx.prepare(
            "UPDATE chapters SET read = read OR ?2, bookmarked = bookmarked OR ?3,
                last_page = CASE WHEN ?5 > 0 AND COALESCE(?4, 0) >= COALESCE(last_read_at, 0) THEN ?5 ELSE last_page END,
                last_read_at = MAX(COALESCE(last_read_at, 0), COALESCE(?4, 0)),
                is_new = CASE WHEN ?2 THEN 0 ELSE is_new END
             WHERE id = ?1",
        )?;
        let mut mark_read = tx.prepare("UPDATE chapters SET read = 1, is_new = 0 WHERE id = ?1 AND read = 0")?;
        for (id, number, title) in targets {
            let state = match number {
                Some(n) => by_number.get(&number_key(n)),
                None => by_title.get(&title_key(&title)),
            };
            if let Some(s) = state {
                apply.execute(params![id, s.read, s.bookmarked, s.last_read_at, s.last_page])?;
                out.chapters_matched += 1;
            } else if let (Some(n), Some(max)) = (number, max_read) {
                // A chapter the old source didn't have, before the last one read.
                if n <= max && mark_read.execute([id])? > 0 {
                    out.chapters_marked_read += 1;
                }
            }
        }
        // MAX(0, NULL-as-0) leaves 0 behind for chapters never read; keep them NULL.
        tx.execute("UPDATE chapters SET last_read_at = NULL WHERE manga_id = ?1 AND last_read_at = 0", [to])?;
    }

    // Page bookmarks follow their chapter, matched the same way (number, else title).
    tx.execute(
        "INSERT OR IGNORE INTO page_bookmarks (chapter_id, page, note, created_at)
         SELECT n.id, b.page, b.note, b.created_at
         FROM page_bookmarks b
         JOIN chapters o ON o.id = b.chapter_id
         JOIN chapters n ON n.manga_id = ?2 AND (
             (o.number IS NOT NULL AND n.number = o.number)
             OR (o.number IS NULL AND n.number IS NULL AND lower(trim(n.title)) = lower(trim(o.title))))
         WHERE o.manga_id = ?1",
        params![from, to],
    )?;

    // Tracker links. A link the new entry already has wins.
    out.tracks_moved = if keep_old {
        tx.execute(
            "INSERT OR IGNORE INTO tracks
                (manga_id, service, remote_id, title, status, score, chapters_read, total_chapters)
             SELECT ?2, service, remote_id, title, status, score, chapters_read, total_chapters
             FROM tracks WHERE manga_id = ?1",
            params![from, to],
        )?
    } else {
        let moved = tx.execute("UPDATE OR IGNORE tracks SET manga_id = ?2 WHERE manga_id = ?1", params![from, to])?;
        tx.execute("DELETE FROM tracks WHERE manga_id = ?1", [from])?;
        moved
    } as u32;

    tx.execute(
        "UPDATE manga SET in_library = 1, added_at = COALESCE(?2, added_at, ?3) WHERE id = ?1",
        params![to, added_at, now()],
    )?;
    // Library categories come along too.
    tx.execute(
        "INSERT OR IGNORE INTO manga_categories (manga_id, category_id)
         SELECT ?2, category_id FROM manga_categories WHERE manga_id = ?1",
        params![from, to],
    )?;
    if !keep_old {
        tx.execute("UPDATE manga SET in_library = 0, added_at = NULL WHERE id = ?1", [from])?;
        tx.execute("DELETE FROM manga_categories WHERE manga_id = ?1", [from])?;
        tx.execute("UPDATE chapters SET last_read_at = NULL WHERE manga_id = ?1", [from])?;
        Database::move_stats(tx, from, to)?;
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::{LibrarySort, Track, TrackStatus};
    use noctra_plugin_api::{ChapterEntry, MangaEntry};

    fn manga(db: &Database, source: &str, key: &str) -> i64 {
        db.ensure_manga(source, &MangaEntry { key: key.into(), title: "M".into(), cover_url: None }).unwrap()
    }

    fn ch(key: &str, n: Option<f64>, title: Option<&str>) -> ChapterEntry {
        ChapterEntry { key: key.into(), number: n, title: title.map(Into::into), ..Default::default() }
    }

    fn track(manga_id: i64, service: &str, remote_id: i64) -> Track {
        Track {
            manga_id,
            service: service.into(),
            remote_id,
            title: "M".into(),
            status: TrackStatus::Reading,
            score: 0,
            chapters_read: 2,
            total_chapters: None,
            remote_url: String::new(),
        }
    }

    /// Old source: chapters 1, 2, 3 and an unnumbered extra; 1 and 2 read, 3 half read.
    fn setup(db: &Database) -> (i64, i64) {
        let old = manga(db, "old", "/m");
        db.sync_chapters(
            old,
            &[
                ch("/x", None, Some("Extra: Beach")),
                ch("/3", Some(3.0), None),
                ch("/2", Some(2.0), None),
                ch("/1", Some(1.0), None),
            ],
        )
        .unwrap();
        let chapters = db.chapters(old).unwrap();
        db.set_chapters_read(&[chapters[2].id, chapters[3].id], true).unwrap();
        db.set_progress(chapters[1].id, 7).unwrap();
        db.set_progress(chapters[0].id, 2).unwrap();
        db.set_bookmarked(chapters[3].id, true).unwrap();
        db.save_page_bookmark(chapters[1].id, 4, "fight").unwrap();
        db.set_in_library(old, true).unwrap();
        db.save_track(&track(old, "anilist", 42)).unwrap();

        // New source: numbers written differently, a chapter 1.5 the old one lacked, chapter 4.
        let new = manga(db, "new", "/series/m");
        db.sync_chapters(
            new,
            &[
                ch("/n4", Some(4.0), None),
                ch("/n3", Some(3.0), None),
                ch("/n2", Some(2.0), None),
                ch("/n15", Some(1.5), None),
                ch("/n1", Some(1.0), None),
                ch("/nx", None, Some("extra - beach")),
            ],
        )
        .unwrap();
        (old, new)
    }

    #[test]
    fn moves_progress_history_tracks_and_library() {
        let db = Database::in_memory().unwrap();
        let (old, new) = setup(&db);
        let reading = db.categories().unwrap()[0].id;
        db.set_manga_categories(&[old], &[reading]).unwrap();
        let r = db.migrate_manga(old, new, false).unwrap();
        assert_eq!(r, MigrationResult { manga_id: new, chapters_matched: 4, chapters_marked_read: 1, tracks_moved: 1 });

        let by_key: HashMap<String, crate::model::Chapter> =
            db.chapters(new).unwrap().into_iter().map(|c| (c.key.clone(), c)).collect();
        assert!(by_key["/n1"].read && by_key["/n1"].bookmarked);
        assert!(by_key["/n15"].read, "chapters before the last one read count as read");
        assert!(by_key["/n2"].read);
        assert!(!by_key["/n3"].read && by_key["/n3"].last_page == 7, "page position carried over");
        let marks = db.page_bookmarks(new).unwrap();
        assert_eq!(
            (marks.len(), marks[0].chapter_id, marks[0].page),
            (1, by_key["/n3"].id, 4),
            "page bookmarks follow"
        );
        assert!(!by_key["/n4"].read && by_key["/n4"].last_page == 0);
        assert_eq!(by_key["/nx"].last_page, 2, "unnumbered chapters match by title");
        assert_eq!(db.next_chapter(new).unwrap().unwrap().key, "/nx", "continue where the old source left off");

        let library = db.library(LibrarySort::Title, None).unwrap();
        assert_eq!(library.iter().map(|l| l.manga_id).collect::<Vec<_>>(), [new]);
        assert_eq!(db.history(10).unwrap().iter().map(|h| h.manga_id).collect::<Vec<_>>(), [new]);
        assert_eq!(db.track(new, "anilist").unwrap().unwrap().remote_id, 42);
        assert!(db.track(old, "anilist").unwrap().is_none());
        assert_eq!(db.manga_categories(new).unwrap(), [reading], "categories come along");
        assert!(db.manga_categories(old).unwrap().is_empty());
        assert!(db.chapters(old).unwrap().iter().filter(|c| c.read).count() == 2, "old read marks are kept");
    }

    #[test]
    fn copy_keeps_the_old_entry_and_existing_links_win() {
        let db = Database::in_memory().unwrap();
        let (old, new) = setup(&db);
        db.save_track(&track(new, "anilist", 7)).unwrap();
        db.save_track(&track(old, "myanimelist", 9)).unwrap();
        let r = db.migrate_manga(old, new, true).unwrap();
        assert_eq!(r.tracks_moved, 1);
        assert_eq!(db.track(new, "anilist").unwrap().unwrap().remote_id, 7);
        assert_eq!(db.track(new, "myanimelist").unwrap().unwrap().remote_id, 9);
        assert_eq!(db.track(old, "anilist").unwrap().unwrap().remote_id, 42);
        assert_eq!(db.library(LibrarySort::Title, None).unwrap().len(), 2);
        assert!(matches!(db.migrate_manga(old, old, true), Err(CoreError::Source { .. })));
    }
}
