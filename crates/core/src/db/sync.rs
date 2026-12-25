//! What device sync reads and writes: library series with their categories, chapters,
//! reading state and page bookmarks, each with the time it last changed.
//!
//! Merging follows a few rules, so that both devices end up the same whichever one
//! merges first:
//!
//! - in the library or not, categories, chapter bookmarks and notes: the newer change wins;
//! - reading progress: the furthest wins, unless a chapter was marked unread after it;
//! - no series is removed the first time two devices sync.

use super::{Database, from_json, now, to_json};
use crate::error::Result;
use crate::plugins::local::LOCAL_SOURCE_ID;
use rusqlite::{Connection, OptionalExtension, Transaction, params};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet, HashMap};

/// Categories can't have longer names (see `categories.rs`).
const MAX_CATEGORY_CHARS: usize = 40;

/// The digest of a series that was removed from the library.
pub const REMOVED: &str = "removed";

/// One series as it goes from device to device. A series removed from the library has
/// neither `details` nor chapters. `*_at` are Unix milliseconds unless noted.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct SyncSeries {
    pub source_id: String,
    pub key: String,
    pub in_library: bool,
    #[serde(default)]
    library_at: i64,
    #[serde(default)]
    categories_at: i64,
    #[serde(default)]
    categories: Vec<String>,
    #[serde(default)]
    details: Option<Details>,
    /// When the chapter list was last loaded from the source, in seconds.
    #[serde(default)]
    chapters_fetched_at: i64,
    #[serde(default)]
    chapters: Vec<SyncChapter>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
struct Details {
    title: String,
    cover_url: Option<String>,
    url: Option<String>,
    description: Option<String>,
    authors: Vec<String>,
    artists: Vec<String>,
    genres: Vec<String>,
    status: String,
    added_at: Option<i64>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
struct SyncChapter {
    key: String,
    title: String,
    number: Option<f64>,
    uploaded_at: Option<i64>,
    url: Option<String>,
    source_order: i64,
    is_new: bool,
    state: ChapterState,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    marks: Vec<PageMark>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
struct ChapterState {
    read: bool,
    last_page: u32,
    page_count: u32,
    /// When `read` or `last_page` last changed.
    progress_at: i64,
    /// When the chapter was last marked unread.
    reset_at: i64,
    bookmarked: bool,
    bookmark_at: i64,
    /// Seconds, as in the reading history.
    last_read_at: Option<i64>,
    history_cleared_at: i64,
}

/// A page bookmark, or the memory of a deleted one.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
struct PageMark {
    page: u32,
    /// `None` when it was deleted.
    note: Option<String>,
    created_at: i64,
    at: i64,
}

/// What merging changed here, for the person to see.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct Merged {
    pub added: u32,
    pub removed: u32,
    /// Series that were here and stay, with something new.
    pub updated: u32,
}

impl Merged {
    pub fn any(self) -> bool {
        self != Self::default()
    }
}

impl std::ops::AddAssign for Merged {
    fn add_assign(&mut self, o: Self) {
        self.added += o.added;
        self.removed += o.removed;
        self.updated += o.updated;
    }
}

impl ChapterState {
    fn merge(&self, other: &Self) -> Self {
        // Progress from before the chapter was last marked unread doesn't count.
        let reset_at = self.reset_at.max(other.reset_at);
        let counted = [self, other].into_iter().filter(|s| s.reset_at == reset_at || s.progress_at >= reset_at);
        let (mut read, mut last_page, mut progress_at) = (false, 0, reset_at);
        for s in counted {
            read |= s.read;
            last_page = last_page.max(s.last_page);
            progress_at = progress_at.max(s.progress_at);
        }
        let history_cleared_at = self.history_cleared_at.max(other.history_cleared_at);
        let last_read_at = [self, other]
            .into_iter()
            .filter(|s| s.history_cleared_at == history_cleared_at)
            .filter_map(|s| s.last_read_at)
            .chain([self, other].into_iter().filter_map(|s| s.last_read_at).filter(|t| t * 1000 > history_cleared_at))
            .max();
        Self {
            read,
            last_page,
            page_count: self.page_count.max(other.page_count),
            progress_at,
            reset_at,
            bookmarked: newer(self.bookmark_at, other.bookmark_at, self.bookmarked, other.bookmarked, |a, b| a || b),
            bookmark_at: self.bookmark_at.max(other.bookmark_at),
            last_read_at,
            history_cleared_at,
        }
    }

    /// The part people see.
    fn visible(&self) -> (bool, u32, bool, Option<i64>) {
        (self.read, self.last_page, self.bookmarked, self.last_read_at)
    }
}

/// The value with the later time; `tie` decides when neither is later.
fn newer<T>(a_at: i64, b_at: i64, a: T, b: T, tie: impl FnOnce(T, T) -> T) -> T {
    match a_at.cmp(&b_at) {
        std::cmp::Ordering::Greater => a,
        std::cmp::Ordering::Less => b,
        std::cmp::Ordering::Equal => tie(a, b),
    }
}

pub fn now_ms() -> i64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or_default()
}

fn hex16(bytes: impl AsRef<[u8]>) -> String {
    Sha256::digest(bytes.as_ref()).iter().take(16).map(|b| format!("{b:02x}")).collect()
}

/// Names a series the same way on every device, without spelling it out.
fn series_id(source_id: &str, key: &str) -> String {
    hex16(format!("{source_id}\0{key}"))
}

impl SyncSeries {
    /// Changes when anything worth syncing does. Equal on two devices that agree.
    fn digest(&self) -> String {
        if !self.in_library {
            return REMOVED.into();
        }
        let categories: BTreeSet<String> = self.categories.iter().map(|c| c.to_lowercase()).collect();
        let chapters: BTreeMap<&str, _> = self
            .chapters
            .iter()
            .map(|c| {
                let marks: BTreeMap<u32, &str> =
                    c.marks.iter().filter_map(|m| Some((m.page, m.note.as_deref()?))).collect();
                (c.key.as_str(), (c.state.visible(), marks))
            })
            .collect();
        hex16(serde_json::to_vec(&(categories, chapters)).unwrap_or_default())
    }

    /// Moves every time by `ms`, from the other device's clock to this one's.
    pub fn shift_clock(&mut self, ms: i64) {
        let shift_ms = |t: &mut i64| {
            if *t > 0 {
                *t += ms;
            }
        };
        let shift_s = |t: &mut i64| {
            if *t > 0 {
                *t += ms / 1000;
            }
        };
        shift_ms(&mut self.library_at);
        shift_ms(&mut self.categories_at);
        shift_s(&mut self.chapters_fetched_at);
        for c in &mut self.chapters {
            let s = &mut c.state;
            for t in [&mut s.progress_at, &mut s.reset_at, &mut s.bookmark_at, &mut s.history_cleared_at] {
                shift_ms(t);
            }
            s.last_read_at.as_mut().map(shift_s);
            c.marks.iter_mut().for_each(|m| shift_ms(&mut m.at));
        }
    }
}

impl Database {
    /// Every synced series by its id (see `series_id`): where it is, and its digest. Removed series
    /// are included, so the other device can remove them too. Local files are left out:
    /// the files are only on this device.
    pub fn sync_index(&self) -> Result<BTreeMap<String, (String, String, String)>> {
        let keys: Vec<(String, String)> = self.with(|c| {
            let mut stmt = c.prepare(
                "SELECT source_id, key FROM manga WHERE in_library = 1 AND source_id <> ?1
                 UNION
                 SELECT source_id, key FROM sync_library WHERE library_at > 0 AND source_id <> ?1",
            )?;
            Ok(stmt.query_map([LOCAL_SOURCE_ID], |r| Ok((r.get(0)?, r.get(1)?)))?.collect::<rusqlite::Result<_>>()?)
        })?;
        let mut index = BTreeMap::new();
        for (source_id, key) in keys {
            // One series at a time: the app can use the database in between.
            let digest = self.sync_series(&source_id, &key)?.digest();
            index.insert(series_id(&source_id, &key), (source_id, key, digest));
        }
        Ok(index)
    }

    /// How many rows this connection has changed so far: when it hasn't moved, neither
    /// has the index.
    pub fn change_counter(&self) -> Result<u64> {
        self.with(|c| Ok(c.total_changes()))
    }

    /// One series, ready to send.
    pub fn sync_series(&self, source_id: &str, key: &str) -> Result<SyncSeries> {
        self.with(|c| read_series(c, source_id, key))
    }

    /// Sources that library series need but that aren't installed.
    pub fn missing_source_ids(&self) -> Result<Vec<String>> {
        self.with(|c| {
            let mut stmt = c.prepare(
                "SELECT DISTINCT source_id FROM manga
                 WHERE in_library = 1 AND source_id <> ?1 AND source_id NOT IN (SELECT id FROM plugins)
                 ORDER BY source_id",
            )?;
            Ok(stmt.query_map([LOCAL_SOURCE_ID], |r| r.get(0))?.collect::<rusqlite::Result<_>>()?)
        })
    }

    /// Merges a series from another device. With `first`, for devices that never synced
    /// before, a series either of them has stays.
    pub fn merge_series(&self, theirs: &SyncSeries, first: bool) -> Result<Merged> {
        if theirs.source_id == LOCAL_SOURCE_ID {
            return Ok(Merged::default());
        }
        self.with(|c| {
            let tx = c.transaction()?;
            let merged = merge_series(&tx, theirs, first)?;
            tx.commit()?;
            Ok(merged)
        })
    }
}

fn read_series(c: &Connection, source_id: &str, key: &str) -> Result<SyncSeries> {
    let mut out = SyncSeries { source_id: source_id.into(), key: key.into(), ..Default::default() };
    let times = c
        .prepare_cached("SELECT library_at, categories_at FROM sync_library WHERE source_id = ?1 AND key = ?2")?
        .query_row([source_id, key], |r| Ok((r.get(0)?, r.get(1)?)))
        .optional()?;
    (out.library_at, out.categories_at) = times.unwrap_or_default();

    let found = c
        .prepare_cached(
            "SELECT id, title, cover_url, url, description, authors, artists, genres, status, added_at
             FROM manga WHERE source_id = ?1 AND key = ?2 AND in_library = 1",
        )?
        .query_row([source_id, key], |r| {
            Ok((
                r.get::<_, i64>(0)?,
                Details {
                    title: r.get(1)?,
                    cover_url: r.get(2)?,
                    url: r.get(3)?,
                    description: r.get(4)?,
                    authors: from_json(r.get(5)?),
                    artists: from_json(r.get(6)?),
                    genres: from_json(r.get(7)?),
                    status: r.get(8)?,
                    added_at: r.get(9)?,
                },
            ))
        })
        .optional()?;
    let Some((id, details)) = found else { return Ok(out) };
    out.in_library = true;
    out.details = Some(details);
    out.categories = category_names(c, id)?;

    let mut marks = page_marks(c, id)?;
    let mut stmt = c.prepare_cached(
        "SELECT id, key, title, number, uploaded_at, url, source_order, is_new, read, last_page, page_count,
                progress_at, reset_at, bookmarked, bookmark_at, last_read_at, history_cleared_at, fetched_at
         FROM chapters WHERE manga_id = ?1 ORDER BY source_order",
    )?;
    let mut rows = stmt.query([id])?;
    while let Some(r) = rows.next()? {
        out.chapters_fetched_at = out.chapters_fetched_at.max(r.get(17)?);
        out.chapters.push(SyncChapter {
            key: r.get(1)?,
            title: r.get(2)?,
            number: r.get(3)?,
            uploaded_at: r.get(4)?,
            url: r.get(5)?,
            source_order: r.get(6)?,
            is_new: r.get(7)?,
            state: ChapterState {
                read: r.get(8)?,
                last_page: r.get(9)?,
                page_count: r.get(10)?,
                progress_at: r.get(11)?,
                reset_at: r.get(12)?,
                bookmarked: r.get(13)?,
                bookmark_at: r.get(14)?,
                last_read_at: r.get(15)?,
                history_cleared_at: r.get(16)?,
            },
            marks: marks.remove(&r.get(0)?).unwrap_or_default(),
        });
    }
    Ok(out)
}

fn category_names(c: &Connection, manga_id: i64) -> Result<Vec<String>> {
    let mut stmt = c.prepare_cached(
        "SELECT cat.name FROM manga_categories mc JOIN categories cat ON cat.id = mc.category_id
         WHERE mc.manga_id = ?1 ORDER BY cat.position, cat.id",
    )?;
    Ok(stmt.query_map([manga_id], |r| r.get(0))?.collect::<rusqlite::Result<_>>()?)
}

/// Page bookmarks and deleted ones, by chapter id.
fn page_marks(c: &Connection, manga_id: i64) -> Result<HashMap<i64, Vec<PageMark>>> {
    let mut stmt = c.prepare_cached(
        "SELECT b.chapter_id, b.page, b.note, b.created_at, b.updated_at
         FROM page_bookmarks b JOIN chapters ch ON ch.id = b.chapter_id WHERE ch.manga_id = ?1
         UNION ALL
         SELECT d.chapter_id, d.page, NULL, 0, d.deleted_at
         FROM page_bookmark_deletions d JOIN chapters ch ON ch.id = d.chapter_id WHERE ch.manga_id = ?1
           AND NOT EXISTS (SELECT 1 FROM page_bookmarks b WHERE b.chapter_id = d.chapter_id AND b.page = d.page)
         ORDER BY 1, 2",
    )?;
    let mut out: HashMap<i64, Vec<PageMark>> = HashMap::new();
    let mut rows = stmt.query([manga_id])?;
    while let Some(r) = rows.next()? {
        out.entry(r.get(0)?).or_default().push(PageMark {
            page: r.get(1)?,
            note: r.get(2)?,
            created_at: r.get(3)?,
            at: r.get(4)?,
        });
    }
    Ok(out)
}

fn merge_series(tx: &Transaction<'_>, theirs: &SyncSeries, first: bool) -> Result<Merged> {
    let mut merged = Merged::default();
    let ours = read_series(tx, &theirs.source_id, &theirs.key)?;

    // In the library or not.
    let mut in_library = newer(ours.library_at, theirs.library_at, ours.in_library, theirs.in_library, |a, b| a || b);
    let mut library_at = ours.library_at.max(theirs.library_at);
    if first && !in_library && (ours.in_library || theirs.in_library) {
        in_library = true;
        library_at = now_ms();
    }
    if !in_library {
        if ours.in_library {
            let id = manga_id(tx, theirs)?;
            tx.execute("UPDATE manga SET in_library = 0, added_at = NULL WHERE id = ?1", [id])?;
            tx.execute("DELETE FROM manga_categories WHERE manga_id = ?1", [id])?;
            merged.removed = 1;
        }
        if library_at != ours.library_at {
            set_times(tx, theirs, library_at, ours.categories_at.max(theirs.categories_at))?;
        }
        return Ok(merged);
    }
    let Some(details) = theirs.details.as_ref().filter(|_| theirs.in_library) else {
        // It stays here, and the other device has nothing more to say about it.
        if library_at != ours.library_at {
            set_times(tx, theirs, library_at, ours.categories_at)?;
        }
        return Ok(merged);
    };

    if !ours.in_library {
        add_to_library(tx, theirs, details)?;
        merged.added = 1;
    }
    let id = manga_id(tx, theirs)?;
    // What was read here before it was added counts too, so look again.
    let ours = if ours.in_library {
        ours
    } else {
        SyncSeries { categories: ours.categories, ..read_series(tx, &theirs.source_id, &theirs.key)? }
    };

    let mut changed = false;
    let wanted: Vec<String> = if merged.added == 1 {
        theirs.categories.clone()
    } else if first || ours.categories_at == theirs.categories_at {
        ours.categories.iter().chain(&theirs.categories).cloned().collect()
    } else if theirs.categories_at > ours.categories_at {
        theirs.categories.clone()
    } else {
        ours.categories.clone()
    };
    let lower = |names: &[String]| names.iter().map(|n| n.to_lowercase()).collect::<BTreeSet<_>>();
    if lower(&wanted) != lower(&ours.categories) {
        set_categories(tx, id, &wanted)?;
        changed = true;
    }
    let categories_at = ours.categories_at.max(theirs.categories_at);
    if merged.added == 1 || changed || library_at != ours.library_at || categories_at != ours.categories_at {
        set_times(tx, theirs, library_at, categories_at)?;
    }

    changed |= merge_chapters(tx, id, &ours, theirs)?;
    if changed && merged.added == 0 {
        merged.updated = 1;
    }
    Ok(merged)
}

fn manga_id(tx: &Transaction<'_>, s: &SyncSeries) -> Result<i64> {
    Ok(tx.query_row("SELECT id FROM manga WHERE source_id = ?1 AND key = ?2", [&s.source_id, &s.key], |r| r.get(0))?)
}

fn set_times(tx: &Transaction<'_>, s: &SyncSeries, library_at: i64, categories_at: i64) -> Result<()> {
    tx.execute(
        "INSERT INTO sync_library (source_id, key, library_at, categories_at) VALUES (?1, ?2, ?3, ?4)
         ON CONFLICT (source_id, key) DO UPDATE SET
            library_at = excluded.library_at, categories_at = excluded.categories_at",
        params![s.source_id, s.key, library_at, categories_at],
    )?;
    Ok(())
}

fn add_to_library(tx: &Transaction<'_>, s: &SyncSeries, d: &Details) -> Result<()> {
    tx.execute(
        "INSERT INTO manga (source_id, key, title, cover_url, url, description, authors, artists, genres,
                            status, in_library, added_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, 1, ?11)
         ON CONFLICT (source_id, key) DO UPDATE SET
            in_library = 1,
            added_at = excluded.added_at,
            cover_url = COALESCE(manga.cover_url, excluded.cover_url),
            url = COALESCE(manga.url, excluded.url),
            description = COALESCE(manga.description, excluded.description)",
        params![
            s.source_id,
            s.key,
            d.title,
            d.cover_url,
            d.url,
            d.description,
            to_json(&d.authors),
            to_json(&d.artists),
            to_json(&d.genres),
            if d.status.is_empty() { "unknown" } else { d.status.as_str() },
            d.added_at.unwrap_or_else(now),
        ],
    )?;
    Ok(())
}

/// Puts a series in exactly these categories, making the ones that don't exist yet.
fn set_categories(tx: &Transaction<'_>, manga_id: i64, names: &[String]) -> Result<()> {
    tx.execute("DELETE FROM manga_categories WHERE manga_id = ?1", [manga_id])?;
    for name in names {
        let name = name.trim();
        if name.is_empty() || name.chars().count() > MAX_CATEGORY_CHARS {
            continue;
        }
        tx.execute(
            "INSERT INTO categories (name, position)
             SELECT ?1, (SELECT COALESCE(MAX(position) + 1, 0) FROM categories)
             WHERE NOT EXISTS (SELECT 1 FROM categories WHERE name = ?1 COLLATE NOCASE)",
            [name],
        )?;
        tx.execute(
            "INSERT INTO manga_categories (manga_id, category_id)
             SELECT ?1, id FROM categories WHERE name = ?2 COLLATE NOCASE
               AND NOT EXISTS (SELECT 1 FROM manga_categories mc WHERE mc.manga_id = ?1 AND mc.category_id = categories.id)",
            params![manga_id, name],
        )?;
    }
    Ok(())
}

/// True when something the person can see changed.
fn merge_chapters(tx: &Transaction<'_>, manga_id: i64, ours: &SyncSeries, theirs: &SyncSeries) -> Result<bool> {
    let mut changed = false;
    // The list loaded from the source last is the right one: a chapter only the older
    // list has was taken down since.
    let their_list = ours.chapters.is_empty() || theirs.chapters_fetched_at > ours.chapters_fetched_at;
    let here: HashMap<&str, &SyncChapter> = ours.chapters.iter().map(|c| (c.key.as_str(), c)).collect();
    let mut update = tx.prepare_cached(
        "UPDATE chapters SET read = ?3, last_page = ?4, page_count = ?5, progress_at = ?6, reset_at = ?7,
            bookmarked = ?8, bookmark_at = ?9, last_read_at = ?10, history_cleared_at = ?11,
            is_new = CASE WHEN ?3 THEN 0 ELSE is_new END
         WHERE manga_id = ?1 AND key = ?2",
    )?;
    let mut insert = tx.prepare_cached(
        "INSERT INTO chapters (manga_id, key, title, number, uploaded_at, url, source_order, fetched_at, is_new)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)
         ON CONFLICT (manga_id, key) DO NOTHING",
    )?;
    let mut reorder = tx.prepare_cached("UPDATE chapters SET source_order = ?3 WHERE manga_id = ?1 AND key = ?2")?;
    for ch in &theirs.chapters {
        let blank = ChapterState::default();
        let mine = here.get(ch.key.as_str());
        if mine.is_none() {
            if !their_list {
                continue;
            }
            insert.execute(params![
                manga_id,
                ch.key,
                ch.title,
                ch.number,
                ch.uploaded_at,
                ch.url,
                ch.source_order,
                theirs.chapters_fetched_at,
                ch.is_new && !ch.state.read
            ])?;
            changed = true;
        } else if their_list && mine.is_some_and(|m| m.source_order != ch.source_order) {
            reorder.execute(params![manga_id, ch.key, ch.source_order])?;
        }
        let before = mine.map_or(&blank, |m| &m.state);
        let after = before.merge(&ch.state);
        if &after != before {
            update.execute(params![
                manga_id,
                ch.key,
                after.read,
                after.last_page,
                after.page_count,
                after.progress_at,
                after.reset_at,
                after.bookmarked,
                after.bookmark_at,
                after.last_read_at,
                after.history_cleared_at,
            ])?;
            changed |= after.visible() != before.visible();
        }
        if !ch.marks.is_empty() {
            changed |= merge_marks(tx, manga_id, &ch.key, mine.map_or(&[], |m| &m.marks), &ch.marks)?;
        }
    }
    Ok(changed)
}

fn merge_marks(tx: &Transaction<'_>, manga_id: i64, key: &str, ours: &[PageMark], theirs: &[PageMark]) -> Result<bool> {
    let chapter: i64 =
        tx.query_row("SELECT id FROM chapters WHERE manga_id = ?1 AND key = ?2", params![manga_id, key], |r| r.get(0))?;
    let mut changed = false;
    for m in theirs {
        let mine = ours.iter().find(|o| o.page == m.page);
        // On a tie the bookmark that exists stays, and the later note in the alphabet, so
        // that both devices choose the same one.
        if mine.is_some_and(|o| (o.at, &o.note) >= (m.at, &m.note)) {
            continue;
        }
        match &m.note {
            Some(note) => {
                tx.execute(
                    "INSERT INTO page_bookmarks (chapter_id, page, note, created_at, updated_at) VALUES (?1, ?2, ?3, ?4, ?5)
                     ON CONFLICT (chapter_id, page) DO UPDATE SET note = excluded.note, updated_at = excluded.updated_at",
                    params![chapter, m.page, note, m.created_at, m.at.max(1)],
                )?;
                changed |= mine.is_none_or(|o| o.note != m.note);
            }
            None => {
                changed |= tx.execute(
                    "DELETE FROM page_bookmarks WHERE chapter_id = ?1 AND page = ?2",
                    params![chapter, m.page],
                )? > 0;
                tx.execute(
                    "INSERT INTO page_bookmark_deletions (chapter_id, page, deleted_at) VALUES (?1, ?2, ?3)
                     ON CONFLICT (chapter_id, page) DO UPDATE SET deleted_at = excluded.deleted_at",
                    params![chapter, m.page, m.at],
                )?;
            }
        }
    }
    Ok(changed)
}

#[cfg(test)]
mod tests {
    use super::*;
    use noctra_plugin_api::{ChapterEntry, MangaEntry};

    fn entries(keys: &[&str]) -> Vec<ChapterEntry> {
        keys.iter().map(|k| ChapterEntry { key: (*k).into(), ..Default::default() }).collect()
    }

    fn add(db: &Database, key: &str, chapters: &[&str]) -> i64 {
        let id = db.ensure_manga("src", &MangaEntry { key: key.into(), title: key.into(), cover_url: None }).unwrap();
        db.sync_chapters(id, &entries(chapters)).unwrap();
        db.set_in_library(id, true).unwrap();
        id
    }

    fn chapter(db: &Database, manga: &str, key: &str) -> crate::model::Chapter {
        let id = db.find_manga("src", manga).unwrap().unwrap().id;
        db.chapters(id).unwrap().into_iter().find(|c| c.key == key).unwrap()
    }

    fn in_library(db: &Database, manga: &str) -> bool {
        db.find_manga("src", manga).unwrap().is_some_and(|m| m.in_library)
    }

    fn send(from: &Database, to: &Database, first: bool) -> Merged {
        let mut merged = Merged::default();
        for (source, key, digest) in from.sync_index().unwrap().into_values() {
            if !(first && digest == REMOVED) {
                merged += to.merge_series(&from.sync_series(&source, &key).unwrap(), first).unwrap();
            }
        }
        merged
    }

    /// Both ways, then checks that both agree and that syncing again does nothing.
    fn sync(a: &Database, b: &Database, first: bool) {
        send(a, b, first);
        send(b, a, first);
        assert_eq!(a.sync_index().unwrap(), b.sync_index().unwrap());
        let changes = (a.change_counter().unwrap(), b.change_counter().unwrap());
        assert!(!send(a, b, false).any() && !send(b, a, false).any());
        assert_eq!(changes, (a.change_counter().unwrap(), b.change_counter().unwrap()), "no needless writes");
        tick();
    }

    /// Later changes get a later time.
    fn tick() {
        std::thread::sleep(std::time::Duration::from_millis(3));
    }

    fn pair() -> (Database, Database) {
        (Database::in_memory().unwrap(), Database::in_memory().unwrap())
    }

    #[test]
    fn library_progress_and_categories_reach_the_other_device() {
        let (a, b) = pair();
        let m = add(&a, "m", &["3", "2", "1"]);
        a.set_chapters_read(&[chapter(&a, "m", "1").id], true).unwrap();
        a.set_progress(chapter(&a, "m", "2").id, 7).unwrap();
        a.set_page_count(chapter(&a, "m", "2").id, 20).unwrap();
        a.set_bookmarked(chapter(&a, "m", "3").id, true).unwrap();
        a.save_page_bookmark(chapter(&a, "m", "2").id, 4, "fight").unwrap();
        let webtoons = a.create_category("Webtoons").unwrap();
        a.set_manga_categories(&[m], &[webtoons.id]).unwrap();
        add(&b, "other", &["1"]);
        sync(&a, &b, true);

        assert!(in_library(&a, "other"), "both ways");
        assert!(chapter(&b, "m", "1").read);
        let two = chapter(&b, "m", "2");
        assert_eq!((two.read, two.last_page, two.page_count), (false, 7, 20));
        assert!(chapter(&b, "m", "3").bookmarked);
        assert_eq!(b.page_bookmarks(two.manga_id).unwrap()[0].note, "fight");
        assert_eq!(b.sync_series("src", "m").unwrap().categories, ["Webtoons"]);
        let last_read =
            |db: &Database, m: i64| db.history(10).unwrap().iter().find(|h| h.manga_id == m).map(|h| h.read_at);
        assert_eq!(last_read(&a, m), last_read(&b, two.manga_id), "history too");
        assert_eq!(
            b.chapters(two.manga_id).unwrap().iter().map(|c| c.key.clone()).collect::<Vec<_>>(),
            ["3", "2", "1"]
        );
    }

    #[test]
    fn the_furthest_progress_wins() {
        let (a, b) = pair();
        add(&a, "m", &["2", "1"]);
        sync(&a, &b, true);
        a.set_progress(chapter(&a, "m", "1").id, 15).unwrap();
        tick();
        b.set_progress(chapter(&b, "m", "1").id, 3).unwrap();
        b.set_chapters_read(&[chapter(&b, "m", "2").id], true).unwrap();
        sync(&a, &b, false);
        for db in [&a, &b] {
            assert_eq!(chapter(db, "m", "1").last_page, 15);
            assert!(chapter(db, "m", "2").read);
        }
    }

    #[test]
    fn marking_unread_is_not_undone_but_reading_again_counts() {
        let (a, b) = pair();
        add(&a, "m", &["1"]);
        a.set_progress(chapter(&a, "m", "1").id, 9).unwrap();
        a.set_chapters_read(&[chapter(&a, "m", "1").id], true).unwrap();
        sync(&a, &b, true);
        b.set_chapters_read(&[chapter(&b, "m", "1").id], false).unwrap();
        sync(&a, &b, false);
        let one = chapter(&a, "m", "1");
        assert_eq!((one.read, one.last_page), (false, 0));
        a.set_progress(one.id, 2).unwrap();
        sync(&a, &b, false);
        let one = chapter(&b, "m", "1");
        assert_eq!((one.read, one.last_page), (false, 2));
    }

    #[test]
    fn removals_travel_and_adding_again_brings_it_back() {
        let (a, b) = pair();
        let m = add(&a, "m", &["1"]);
        a.set_chapters_read(&[chapter(&a, "m", "1").id], true).unwrap();
        sync(&a, &b, true);
        a.set_in_library(m, false).unwrap();
        // The row itself may be cleaned up before the next sync.
        a.with(|c| Ok(c.execute("DELETE FROM manga WHERE id = ?1", [m])?)).unwrap();
        sync(&a, &b, false);
        assert!(!in_library(&b, "m"));
        b.set_in_library(b.find_manga("src", "m").unwrap().unwrap().id, true).unwrap();
        sync(&a, &b, false);
        assert!(in_library(&a, "m") && chapter(&a, "m", "1").read);
    }

    #[test]
    fn the_first_sync_removes_nothing() {
        let (a, b) = pair();
        add(&a, "m", &["1"]);
        tick();
        let m = add(&b, "m", &["1"]);
        b.set_in_library(m, false).unwrap();
        sync(&a, &b, true);
        assert!(in_library(&a, "m") && in_library(&b, "m"));
    }

    #[test]
    fn deleted_bookmarks_cleared_history_and_categories_stay_gone() {
        let (a, b) = pair();
        let m = add(&a, "m", &["1"]);
        let one = chapter(&a, "m", "1").id;
        let mark = a.save_page_bookmark(one, 4, "x").unwrap();
        a.set_bookmarked(one, true).unwrap();
        a.set_progress(one, 2).unwrap();
        let reading = a.categories().unwrap()[0].id;
        a.set_manga_categories(&[m], &[reading]).unwrap();
        sync(&a, &b, true);
        a.delete_page_bookmark(mark.id).unwrap();
        a.set_bookmarked(one, false).unwrap();
        std::thread::sleep(std::time::Duration::from_millis(1000)); // history is kept in seconds
        a.clear_history(None).unwrap();
        a.set_manga_categories(&[m], &[]).unwrap();
        b.save_page_bookmark(chapter(&b, "m", "1").id, 5, "kept").unwrap();
        sync(&a, &b, false);
        for db in [&a, &b] {
            let one = chapter(db, "m", "1");
            assert_eq!(db.page_bookmarks(one.manga_id).unwrap().iter().map(|p| p.page).collect::<Vec<_>>(), [5]);
            assert!(!one.bookmarked && one.last_page == 2);
            assert!(db.history(10).unwrap().is_empty());
            assert!(db.sync_series("src", "m").unwrap().categories.is_empty());
        }
    }

    #[test]
    fn new_chapters_come_along_but_taken_down_ones_do_not() {
        let (a, b) = pair();
        let m = add(&a, "m", &["2", "1"]);
        sync(&a, &b, true);
        let fetched = |db: &Database, add: i64| {
            db.with(|c| Ok(c.execute("UPDATE chapters SET fetched_at = fetched_at + ?1", [add])?)).unwrap()
        };
        // The other device checked the source later: 3 came out and 1 was taken down.
        a.sync_chapters(m, &entries(&["3", "2"])).unwrap();
        fetched(&a, 60);
        send(&a, &b, false);
        assert!(!send(&b, &a, false).any(), "the old list doesn't bring chapter 1 back");
        let id = b.find_manga("src", "m").unwrap().unwrap().id;
        assert_eq!(b.new_unread_chapters(id, 0).unwrap().iter().map(|c| c.key.clone()).collect::<Vec<_>>(), ["3"]);
        assert_eq!(a.chapters(m).unwrap().len(), 2);
    }

    #[test]
    fn local_files_stay_on_their_device() {
        let (a, b) = pair();
        let entry = MangaEntry { key: "folder".into(), title: "Mine".into(), cover_url: None };
        let id = a.ensure_manga(LOCAL_SOURCE_ID, &entry).unwrap();
        a.set_in_library(id, true).unwrap();
        assert!(a.sync_index().unwrap().is_empty());
        assert!(!b.merge_series(&a.sync_series(LOCAL_SOURCE_ID, "folder").unwrap(), false).unwrap().any());
    }

    #[test]
    fn a_wrong_clock_is_corrected() {
        let mut s = SyncSeries { library_at: 5_000, chapters_fetched_at: 5, ..Default::default() };
        s.shift_clock(120_000);
        assert_eq!((s.library_at, s.chapters_fetched_at, s.categories_at), (125_000, 125, 0), "never stays never");
    }
}
