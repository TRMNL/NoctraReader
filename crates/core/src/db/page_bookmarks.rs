//! Bookmarks on single pages, each with an optional note.

use super::{Database, now};
use crate::error::{CoreError, Result};
use crate::model::PageBookmark;
use rusqlite::{OptionalExtension, Row, params};

const COLUMNS: &str = "b.id, c.manga_id, b.chapter_id, c.title, c.number, b.page, b.note, b.created_at
     FROM page_bookmarks b JOIN chapters c ON c.id = b.chapter_id";

fn from_row(r: &Row<'_>) -> rusqlite::Result<PageBookmark> {
    Ok(PageBookmark {
        id: r.get(0)?,
        manga_id: r.get(1)?,
        chapter_id: r.get(2)?,
        chapter_title: r.get(3)?,
        chapter_number: r.get(4)?,
        page: r.get(5)?,
        note: r.get(6)?,
        created_at: r.get(7)?,
    })
}

impl Database {
    /// Bookmarks a page, or updates the note of an existing bookmark on it.
    pub fn save_page_bookmark(&self, chapter_id: i64, page: u32, note: &str) -> Result<PageBookmark> {
        self.with(|c| {
            c.execute(
                "INSERT INTO page_bookmarks (chapter_id, page, note, created_at) VALUES (?1, ?2, ?3, ?4)
                 ON CONFLICT (chapter_id, page) DO UPDATE SET note = excluded.note",
                params![chapter_id, page, note.trim(), now()],
            )?;
            c.query_row(
                &format!("SELECT {COLUMNS} WHERE b.chapter_id = ?1 AND b.page = ?2"),
                params![chapter_id, page],
                from_row,
            )
            .optional()?
            .ok_or_else(|| CoreError::not_found(format!("chapter {chapter_id}")))
        })
    }

    pub fn delete_page_bookmark(&self, id: i64) -> Result<()> {
        self.with(|c| {
            c.execute("DELETE FROM page_bookmarks WHERE id = ?1", [id])?;
            Ok(())
        })
    }

    /// A series' page bookmarks in reading order: oldest chapter first, then by page.
    pub fn page_bookmarks(&self, manga_id: i64) -> Result<Vec<PageBookmark>> {
        self.with(|c| {
            let mut stmt =
                c.prepare(&format!("SELECT {COLUMNS} WHERE c.manga_id = ?1 ORDER BY c.source_order DESC, b.page"))?;
            Ok(stmt.query_map([manga_id], from_row)?.collect::<rusqlite::Result<_>>()?)
        })
    }

    pub fn chapter_page_bookmarks(&self, chapter_id: i64) -> Result<Vec<PageBookmark>> {
        self.with(|c| {
            let mut stmt = c.prepare(&format!("SELECT {COLUMNS} WHERE b.chapter_id = ?1 ORDER BY b.page"))?;
            Ok(stmt.query_map([chapter_id], from_row)?.collect::<rusqlite::Result<_>>()?)
        })
    }
}

#[cfg(test)]
mod tests {
    use crate::db::Database;
    use noctra_plugin_api::{ChapterEntry, MangaEntry};

    fn setup() -> (Database, i64, Vec<i64>) {
        let db = Database::in_memory().unwrap();
        let manga =
            db.ensure_manga("src", &MangaEntry { key: "m".into(), title: "M".into(), cover_url: None }).unwrap();
        let entries: Vec<ChapterEntry> = (1..=3)
            .rev()
            .map(|n| ChapterEntry { key: format!("c{n}"), number: Some(n as f64), ..Default::default() })
            .collect();
        db.sync_chapters(manga, &entries).unwrap();
        let ids = db.chapters(manga).unwrap().iter().map(|c| c.id).collect();
        (db, manga, ids)
    }

    #[test]
    fn save_update_list_and_delete() {
        let (db, manga, ids) = setup();
        // ids are newest first: c3, c2, c1
        let b = db.save_page_bookmark(ids[0], 4, "  great panel ").unwrap();
        assert_eq!((b.page, b.note.as_str(), b.chapter_title.as_str()), (4, "great panel", "Chapter 3"));
        db.save_page_bookmark(ids[2], 7, "").unwrap();
        let again = db.save_page_bookmark(ids[0], 4, "best panel").unwrap();
        assert_eq!(again.id, b.id);

        let all = db.page_bookmarks(manga).unwrap();
        assert_eq!(all.iter().map(|b| (b.chapter_id, b.page)).collect::<Vec<_>>(), [(ids[2], 7), (ids[0], 4)]);
        assert_eq!(all[1].note, "best panel");
        assert_eq!(db.chapter_page_bookmarks(ids[0]).unwrap().len(), 1);

        db.delete_page_bookmark(b.id).unwrap();
        assert_eq!(db.page_bookmarks(manga).unwrap().len(), 1);
    }
}
