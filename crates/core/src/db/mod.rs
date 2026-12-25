//! SQLite persistence. One connection behind a mutex: every query is short,
//! and SQLite serialises writers anyway.

mod backup;
mod categories;
mod chapters;
mod kv;
mod maintenance;
mod manga;
mod migrate;
mod migrations;
mod page_bookmarks;
mod plugins;
mod stats;
mod sync;
mod themes;
mod tracks;

pub use backup::{
    BackupChapter, BackupChapterRead, BackupManga, BackupPageBookmark, BackupReadingSession, BackupSeriesStats,
    BackupTrack, is_portable_setting,
};
pub use chapters::ChapterOrigin;
pub use migrate::MigrationResult;
pub use plugins::InstalledPlugin;
pub use sync::{Merged, REMOVED, SyncSeries, now_ms};

use crate::error::Result;
use rusqlite::Connection;
use std::path::Path;
use std::sync::Mutex;

pub struct Database {
    conn: Mutex<Connection>,
}

impl Database {
    pub fn open(path: &Path) -> Result<Self> {
        Self::init(Connection::open(path)?)
    }

    pub fn in_memory() -> Result<Self> {
        Self::init(Connection::open_in_memory()?)
    }

    fn init(mut conn: Connection) -> Result<Self> {
        conn.pragma_update(None, "journal_mode", "WAL")?;
        conn.pragma_update(None, "foreign_keys", "ON")?;
        conn.pragma_update(None, "synchronous", "NORMAL")?;
        migrations::run(&mut conn)?;
        Ok(Self { conn: Mutex::new(conn) })
    }

    /// Runs `f` with exclusive access to the connection.
    pub(crate) fn with<T>(&self, f: impl FnOnce(&mut Connection) -> Result<T>) -> Result<T> {
        let mut conn = self.conn.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        f(&mut conn)
    }
}

pub(crate) fn now() -> i64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs() as i64).unwrap_or_default()
}

fn to_json(list: &[String]) -> String {
    serde_json::to_string(list).unwrap_or_else(|_| "[]".into())
}

fn from_json(s: String) -> Vec<String> {
    serde_json::from_str(&s).unwrap_or_default()
}
