//! "Next chapter expected around …": a guess at the next release of a series,
//! from the rhythm of its past releases.

use super::App;
use crate::db::now;
use crate::error::Result;
use crate::model::{Chapter, ForecastConfidence, MangaStatus, ReleaseForecast};

/// Uploads closer together than this count as one release (a batch drop).
const SAME_RELEASE_SECS: i64 = 12 * 3600;
/// Releases needed before guessing: three gaps.
const MIN_RELEASES: usize = 4;
/// Only the most recent gaps matter: schedules change over a series' life.
const RECENT_GAPS: usize = 10;
const DAY: f64 = 86_400.0;

impl App {
    pub fn release_forecast(&self, manga_id: i64) -> Result<Option<ReleaseForecast>> {
        let manga = self.db.manga(manga_id)?;
        let chapters = self.db.chapters(manga_id)?;
        Ok(forecast(&chapters, manga.status, now()))
    }
}

/// Predicts the next release from upload dates. `None` when the series has
/// ended, has too few dated chapters, or releases with no rhythm at all.
pub fn forecast(chapters: &[Chapter], status: MangaStatus, now: i64) -> Option<ReleaseForecast> {
    if matches!(status, MangaStatus::Completed | MangaStatus::Cancelled) {
        return None;
    }
    let mut times: Vec<i64> =
        chapters.iter().filter_map(|c| c.uploaded_at).filter(|&t| t > 0 && t <= now + DAY as i64).collect();
    times.sort_unstable();
    let mut releases: Vec<i64> = Vec::new();
    for t in times {
        match releases.last() {
            Some(&last) if t - last < SAME_RELEASE_SECS => {}
            _ => releases.push(t),
        }
    }
    if releases.len() < MIN_RELEASES {
        return None;
    }
    let mut gaps: Vec<f64> = releases.windows(2).map(|w| (w[1] - w[0]) as f64).collect();
    let gaps = gaps.split_off(gaps.len().saturating_sub(RECENT_GAPS));
    let interval = median(&gaps);
    if interval < DAY / 2.0 {
        return None;
    }
    // How far the gaps stray from the typical one, relative to it.
    let spread = median(&gaps.iter().map(|g| (g - interval).abs()).collect::<Vec<_>>()) / interval;
    let confidence = match spread {
        s if s <= 0.15 => ForecastConfidence::High,
        s if s <= 0.35 => ForecastConfidence::Medium,
        s if s <= 0.75 => ForecastConfidence::Low,
        _ => return None,
    };
    let last = *releases.last()?;
    let expected_at = last + interval.round() as i64;
    // Long past the usual gap: the series is probably on a break.
    let late_by = now - expected_at;
    let overdue = late_by > (interval * 0.5).max(2.0 * DAY) as i64;
    let on_break = late_by > (interval * 3.0).max(14.0 * DAY) as i64;
    Some(ReleaseForecast {
        expected_at,
        last_release_at: last,
        interval_days: (interval / DAY * 10.0).round() / 10.0,
        confidence: if on_break { ForecastConfidence::Low } else { confidence },
        overdue,
        on_break,
    })
}

fn median(values: &[f64]) -> f64 {
    let mut v = values.to_vec();
    v.sort_by(|a, b| a.total_cmp(b));
    let n = v.len();
    if n == 0 {
        0.0
    } else if n % 2 == 1 {
        v[n / 2]
    } else {
        (v[n / 2 - 1] + v[n / 2]) / 2.0
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const D: i64 = 86_400;

    fn chapters(times: &[i64]) -> Vec<Chapter> {
        times
            .iter()
            .enumerate()
            .map(|(i, &t)| Chapter {
                id: i as i64,
                manga_id: 1,
                key: i.to_string(),
                title: format!("Chapter {i}"),
                number: Some(i as f64),
                uploaded_at: Some(t),
                url: None,
                read: false,
                bookmarked: false,
                last_page: 0,
                page_count: 0,
                downloaded: false,
                fetched_at: 0,
            })
            .collect()
    }

    #[test]
    fn weekly_series() {
        let start = 1_700_000_000;
        let times: Vec<i64> = (0..8).map(|i| start + i * 7 * D).collect();
        let now = start + 7 * 7 * D + 2 * D;
        let f = forecast(&chapters(&times), MangaStatus::Ongoing, now).unwrap();
        assert_eq!(f.expected_at, start + 8 * 7 * D);
        assert_eq!(f.interval_days, 7.0);
        assert_eq!(f.confidence, ForecastConfidence::High);
        assert!(!f.overdue && !f.on_break);
    }

    #[test]
    fn batch_uploads_count_once() {
        let start = 1_700_000_000;
        let mut times: Vec<i64> = (0..5).map(|i| start + i * 14 * D).collect();
        times.extend((0..5).map(|i| start + i * 14 * D + 600)); // two chapters per drop
        let f = forecast(&chapters(&times), MangaStatus::Unknown, start + 4 * 14 * D).unwrap();
        assert_eq!(f.interval_days, 14.0);
    }

    #[test]
    fn late_and_on_break() {
        let start = 1_700_000_000;
        let times: Vec<i64> = (0..6).map(|i| start + i * 7 * D).collect();
        let last = start + 5 * 7 * D;
        let late = forecast(&chapters(&times), MangaStatus::Ongoing, last + 12 * D).unwrap();
        assert!(late.overdue && !late.on_break);
        let gone = forecast(&chapters(&times), MangaStatus::Ongoing, last + 60 * D).unwrap();
        assert!(gone.on_break);
        assert_eq!(gone.confidence, ForecastConfidence::Low);
    }

    #[test]
    fn no_guess_without_rhythm_or_for_finished_series() {
        let start = 1_700_000_000;
        let weekly: Vec<i64> = (0..6).map(|i| start + i * 7 * D).collect();
        assert!(forecast(&chapters(&weekly), MangaStatus::Completed, start).is_none());
        assert!(forecast(&chapters(&weekly[..3]), MangaStatus::Ongoing, start).is_none());
        // Gaps of 2, 30, 10, 60 and 4 days.
        let erratic = [start, start + 2 * D, start + 32 * D, start + 42 * D, start + 102 * D, start + 106 * D];
        assert!(forecast(&chapters(&erratic), MangaStatus::Ongoing, start + 107 * D).is_none());
    }
}
