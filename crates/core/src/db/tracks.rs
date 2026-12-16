use super::Database;
use crate::error::Result;
use crate::model::{Track, TrackStatus};
use rusqlite::{OptionalExtension, params};

impl TrackStatus {
    pub(crate) fn as_str(self) -> &'static str {
        match self {
            Self::Reading => "reading",
            Self::Completed => "completed",
            Self::OnHold => "on_hold",
            Self::Dropped => "dropped",
            Self::PlanToRead => "plan_to_read",
        }
    }

    pub(crate) fn parse(s: &str) -> Self {
        match s {
            "completed" => Self::Completed,
            "on_hold" => Self::OnHold,
            "dropped" => Self::Dropped,
            "plan_to_read" => Self::PlanToRead,
            _ => Self::Reading,
        }
    }
}

/// Stored track without the service-specific URL (added by the tracker).
pub(crate) struct TrackRow {
    pub manga_id: i64,
    pub service: String,
    pub remote_id: i64,
    pub title: String,
    pub status: TrackStatus,
    pub score: u32,
    pub chapters_read: u32,
    pub total_chapters: Option<u32>,
}

impl TrackRow {
    pub fn into_track(self, remote_url: String) -> Track {
        Track {
            manga_id: self.manga_id,
            service: self.service,
            remote_id: self.remote_id,
            title: self.title,
            status: self.status,
            score: self.score,
            chapters_read: self.chapters_read,
            total_chapters: self.total_chapters,
            remote_url,
        }
    }
}

impl Database {
    pub(crate) fn track(&self, manga_id: i64, service: &str) -> Result<Option<TrackRow>> {
        self.with(|c| {
            Ok(c.query_row(
                "SELECT manga_id, service, remote_id, title, status, score, chapters_read, total_chapters
                 FROM tracks WHERE manga_id = ?1 AND service = ?2",
                params![manga_id, service],
                |r| {
                    Ok(TrackRow {
                        manga_id: r.get(0)?,
                        service: r.get(1)?,
                        remote_id: r.get(2)?,
                        title: r.get(3)?,
                        status: TrackStatus::parse(&r.get::<_, String>(4)?),
                        score: r.get(5)?,
                        chapters_read: r.get(6)?,
                        total_chapters: r.get(7)?,
                    })
                },
            )
            .optional()?)
        })
    }

    pub(crate) fn save_track(&self, t: &Track) -> Result<()> {
        self.with(|c| {
            c.execute(
                "INSERT OR REPLACE INTO tracks
                    (manga_id, service, remote_id, title, status, score, chapters_read, total_chapters)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
                params![
                    t.manga_id,
                    t.service,
                    t.remote_id,
                    t.title,
                    t.status.as_str(),
                    t.score,
                    t.chapters_read,
                    t.total_chapters
                ],
            )?;
            Ok(())
        })
    }

    pub(crate) fn delete_track(&self, manga_id: i64, service: &str) -> Result<()> {
        self.with(|c| {
            c.execute("DELETE FROM tracks WHERE manga_id = ?1 AND service = ?2", params![manga_id, service])?;
            Ok(())
        })
    }
}
