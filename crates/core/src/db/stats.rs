//! Reading stats: time spent in the reader and chapters finished there.
//!
//! Recorded in their own tables, so they outlive "clear history" and chapters
//! that a source stops listing.

use super::{Database, from_json, now};
use crate::error::Result;
use crate::model::{DayStat, ReadingStats, SeriesStat};
use rusqlite::params;
use std::collections::{BTreeMap, HashMap};

/// Longest single stretch counted, so a reader left open doesn't inflate the time.
pub const MAX_SESSION_SECONDS: u32 = 4 * 60 * 60;
const TOP_SERIES: usize = 10;
const TOP_GENRES: usize = 5;
const DAY: i64 = 86_400;

impl Database {
    /// Records time spent reading `chapter_id`, and whether it was finished.
    /// A finished chapter counts once, the first time.
    pub fn record_reading(&self, chapter_id: i64, seconds: u32, pages: u32, finished: bool) -> Result<()> {
        let seconds = seconds.min(MAX_SESSION_SECONDS);
        self.with(|c| {
            let tx = c.transaction()?;
            let (manga_id, key): (i64, String) =
                tx.query_row("SELECT manga_id, key FROM chapters WHERE id = ?1", [chapter_id], |r| {
                    Ok((r.get(0)?, r.get(1)?))
                })?;
            let now = now();
            if seconds > 0 || pages > 0 {
                tx.execute(
                    "INSERT INTO reading_sessions (manga_id, started_at, seconds, pages) VALUES (?1, ?2, ?3, ?4)",
                    params![manga_id, now - i64::from(seconds), seconds, pages],
                )?;
            }
            if finished {
                tx.execute(
                    "INSERT OR IGNORE INTO chapter_reads (manga_id, chapter_key, read_at) VALUES (?1, ?2, ?3)",
                    params![manga_id, key, now],
                )?;
            }
            tx.commit()?;
            Ok(())
        })
    }

    /// Stats for readings in `[from, to)` (Unix seconds). Days are counted in
    /// the time zone `utc_offset` seconds from UTC.
    pub fn reading_stats(&self, from: i64, to: i64, utc_offset: i32) -> Result<ReadingStats> {
        let off = i64::from(utc_offset);
        self.with(|c| {
            // Per series.
            let mut series: HashMap<i64, (u32, u64)> = HashMap::new();
            let mut pages: u64 = 0;
            {
                let mut stmt = c.prepare(
                    "SELECT manga_id, COUNT(*) FROM chapter_reads WHERE read_at >= ?1 AND read_at < ?2 GROUP BY manga_id",
                )?;
                for row in stmt.query_map(params![from, to], |r| Ok((r.get::<_, i64>(0)?, r.get::<_, u32>(1)?)))? {
                    let (id, n) = row?;
                    series.entry(id).or_default().0 += n;
                }
                let mut stmt = c.prepare(
                    "SELECT manga_id, SUM(seconds), SUM(pages) FROM reading_sessions
                     WHERE started_at >= ?1 AND started_at < ?2 GROUP BY manga_id",
                )?;
                for row in stmt.query_map(params![from, to], |r| {
                    Ok((r.get::<_, i64>(0)?, r.get::<_, i64>(1)?, r.get::<_, i64>(2)?))
                })? {
                    let (id, secs, p) = row?;
                    series.entry(id).or_default().1 += secs.max(0) as u64;
                    pages += p.max(0) as u64;
                }
            }

            // Per day.
            let mut by_day: BTreeMap<i64, (u32, u64)> = BTreeMap::new();
            {
                let mut stmt = c.prepare(
                    "SELECT (read_at + ?3) / 86400, COUNT(*) FROM chapter_reads
                     WHERE read_at >= ?1 AND read_at < ?2 GROUP BY 1",
                )?;
                for row in stmt.query_map(params![from, to, off], |r| Ok((r.get::<_, i64>(0)?, r.get::<_, u32>(1)?)))? {
                    let (d, n) = row?;
                    by_day.entry(d).or_default().0 += n;
                }
                let mut stmt = c.prepare(
                    "SELECT (started_at + ?3) / 86400, SUM(seconds) FROM reading_sessions
                     WHERE started_at >= ?1 AND started_at < ?2 GROUP BY 1",
                )?;
                for row in stmt.query_map(params![from, to, off], |r| Ok((r.get::<_, i64>(0)?, r.get::<_, i64>(1)?)))? {
                    let (d, secs) = row?;
                    by_day.entry(d).or_default().1 += secs.max(0) as u64;
                }
            }
            let days: Vec<DayStat> = by_day
                .into_iter()
                .map(|(day, (chapters_read, seconds))| DayStat { day, chapters_read, seconds })
                .collect();

            // Series details, top series and genres.
            let mut top: Vec<SeriesStat> = Vec::with_capacity(series.len());
            let mut genres: HashMap<String, (u32, String)> = HashMap::new();
            {
                let mut stmt =
                    c.prepare_cached("SELECT source_id, title, cover_url, genres FROM manga WHERE id = ?1")?;
                for (&manga_id, &(chapters_read, seconds)) in &series {
                    let (source_id, title, cover_url, g): (String, String, Option<String>, String) =
                        stmt.query_row([manga_id], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)))?;
                    for name in from_json(g) {
                        let name = name.trim().to_string();
                        if name.is_empty() {
                            continue;
                        }
                        let entry = genres.entry(name.to_lowercase()).or_insert((0, name));
                        entry.0 += chapters_read.max(1);
                    }
                    top.push(SeriesStat { manga_id, source_id, title, cover_url, chapters_read, seconds });
                }
            }
            top.sort_by(|a, b| {
                (b.chapters_read, b.seconds, &a.title).cmp(&(a.chapters_read, a.seconds, &b.title))
            });
            let chapters_read = top.iter().map(|s| s.chapters_read).sum();
            let seconds = top.iter().map(|s| s.seconds).sum();
            let series_count = top.len() as u32;
            top.truncate(TOP_SERIES);
            let mut genres: Vec<(u32, String)> = genres.into_values().collect();
            genres.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| a.1.cmp(&b.1)));
            let top_genres = genres.into_iter().take(TOP_GENRES).map(|(_, name)| name).collect();

            // Streaks.
            let day_numbers: Vec<i64> = days.iter().map(|d| d.day).collect();
            let longest_streak = longest_run(&day_numbers);
            let all_days: Vec<i64> = c
                .prepare(
                    "SELECT (read_at + ?1) / 86400 AS d FROM chapter_reads
                     UNION SELECT (started_at + ?1) / 86400 FROM reading_sessions ORDER BY d",
                )?
                .query_map([off], |r| r.get(0))?
                .collect::<rusqlite::Result<_>>()?;
            let current_streak = current_run(&all_days, (now() + off).div_euclid(DAY));
            let first_read_at: Option<i64> = c.query_row(
                "SELECT MIN(t) FROM (SELECT MIN(read_at) AS t FROM chapter_reads
                                     UNION ALL SELECT MIN(started_at) FROM reading_sessions)",
                [],
                |r| r.get(0),
            )?;

            Ok(ReadingStats {
                chapters_read,
                seconds,
                pages,
                series_count,
                days_read: days.len() as u32,
                longest_streak,
                current_streak,
                top_series: top,
                top_genres,
                days,
                first_read_at,
            })
        })
    }

    /// Moves a series' stats to the one it was migrated to.
    pub(super) fn move_stats(tx: &rusqlite::Transaction<'_>, from: i64, to: i64) -> Result<()> {
        tx.execute("UPDATE reading_sessions SET manga_id = ?2 WHERE manga_id = ?1", params![from, to])?;
        tx.execute("UPDATE OR IGNORE chapter_reads SET manga_id = ?2 WHERE manga_id = ?1", params![from, to])?;
        tx.execute("DELETE FROM chapter_reads WHERE manga_id = ?1", [from])?;
        Ok(())
    }
}

/// The longest run of consecutive numbers in a sorted, de-duplicated list.
fn longest_run(days: &[i64]) -> u32 {
    let (mut best, mut run) = (0u32, 0u32);
    for (i, d) in days.iter().enumerate() {
        run = if i > 0 && days[i - 1] + 1 == *d { run + 1 } else { 1 };
        best = best.max(run);
    }
    best
}

/// Consecutive days ending today, or yesterday when nothing was read today yet.
fn current_run(days: &[i64], today: i64) -> u32 {
    let Some(&last) = days.last() else { return 0 };
    if last != today && last != today - 1 {
        return 0;
    }
    let mut run = 1;
    for w in days.windows(2).rev() {
        if w[0] + 1 != w[1] {
            break;
        }
        run += 1;
    }
    run
}

#[cfg(test)]
mod tests {
    use super::*;
    use noctra_plugin_api::{ChapterEntry, MangaEntry};

    fn series(db: &Database, key: &str, chapters: usize) -> Vec<i64> {
        let m = db.ensure_manga("src", &MangaEntry { key: key.into(), title: key.into(), cover_url: None }).unwrap();
        let entries: Vec<ChapterEntry> = (0..chapters)
            .map(|i| ChapterEntry { key: format!("{key}/{i}"), number: Some(i as f64), ..Default::default() })
            .collect();
        db.sync_chapters(m, &entries).unwrap();
        db.chapters(m).unwrap().iter().map(|c| c.id).collect()
    }

    #[test]
    fn counts_time_chapters_and_top_series() {
        let db = Database::in_memory().unwrap();
        let a = series(&db, "a", 3);
        let b = series(&db, "b", 3);
        db.record_reading(a[0], 600, 20, true).unwrap();
        db.record_reading(a[0], 60, 2, true).unwrap(); // re-read: time counts, chapter doesn't
        db.record_reading(a[1], 300, 10, true).unwrap();
        db.record_reading(b[0], 900, 30, false).unwrap();
        db.record_reading(b[0], 0, 0, false).unwrap(); // nothing to record

        // Sessions start up to 15 minutes before now: count days in a time zone where it is
        // midday now, so they all fall on one day whatever time the test runs.
        let midday = (43_200 - now().rem_euclid(86_400)) as i32;
        let s = db.reading_stats(0, i64::MAX, midday).unwrap();
        assert_eq!(s.chapters_read, 2);
        assert_eq!(s.seconds, 1860);
        assert_eq!(s.pages, 62);
        assert_eq!(s.series_count, 2);
        assert_eq!(s.days_read, 1);
        assert_eq!(s.longest_streak, 1);
        assert_eq!(s.current_streak, 1);
        assert_eq!(s.top_series[0].title, "a");
        assert_eq!(s.top_series[0].chapters_read, 2);
        assert_eq!(s.top_series[1].seconds, 900);
        assert!(s.first_read_at.is_some());

        let empty = db.reading_stats(0, 1, 0).unwrap();
        assert_eq!((empty.chapters_read, empty.seconds, empty.series_count), (0, 0, 0));
        assert!(empty.days.is_empty());
    }

    #[test]
    fn caps_a_session_and_survives_clearing_history() {
        let db = Database::in_memory().unwrap();
        let a = series(&db, "a", 1);
        db.record_reading(a[0], u32::MAX, 0, true).unwrap();
        db.clear_history(None).unwrap();
        let s = db.reading_stats(0, i64::MAX, 0).unwrap();
        assert_eq!(s.seconds, u64::from(MAX_SESSION_SECONDS));
        assert_eq!(s.chapters_read, 1);
    }

    #[test]
    fn streaks() {
        assert_eq!(longest_run(&[]), 0);
        assert_eq!(longest_run(&[1, 2, 3, 7, 8]), 3);
        assert_eq!(current_run(&[1, 2, 3, 7, 8], 8), 2);
        assert_eq!(current_run(&[1, 2, 3, 7, 8], 9), 2);
        assert_eq!(current_run(&[1, 2, 3, 7, 8], 10), 0);
        assert_eq!(current_run(&[], 10), 0);
    }
}
