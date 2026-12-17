//! The user's library and background updates.

use super::App;
use crate::db::MigrationResult;
use crate::error::Result;
use crate::model::{LibraryUpdateResult, Manga, MangaCard};
use crate::plugins::local::LOCAL_SOURCE_ID;
use noctra_plugin_api::{ChapterEntry, Request};
use std::sync::Arc;
use tokio::sync::Semaphore;

/// Concurrent source requests during a library update. Low on purpose: it is
/// polite to the sites and avoids rate limits.
const UPDATE_CONCURRENCY: usize = 3;

impl App {
    pub fn set_in_library(&self, manga_id: i64, in_library: bool) -> Result<Manga> {
        self.db.set_in_library(manga_id, in_library)?;
        self.db.manga(manga_id)
    }

    /// Moves a series to the same series on another source (`target`, from a
    /// search): loads the new chapter list, then carries over read marks, page
    /// positions, history, tracker links and the library entry. With
    /// `keep_old`, the old entry stays in the library untouched.
    pub async fn migrate_manga(&self, from_id: i64, target: &MangaCard, keep_old: bool) -> Result<MigrationResult> {
        self.db.manga(from_id)?;
        let to_id = self.open_manga(target)?.id;
        self.refresh_manga(to_id).await?;
        self.db.migrate_manga(from_id, to_id, keep_old)
    }

    /// Refreshes the chapter list of every library entry, leaving out completed series
    /// when `skip_completed` is set.
    pub async fn update_library(self: &Arc<Self>, skip_completed: bool) -> Result<LibraryUpdateResult> {
        let entries = self.db.library_ids(skip_completed)?;
        let skipped = if skip_completed { (self.db.library_ids(false)?.len() - entries.len()) as u32 } else { 0 };
        let limit = Arc::new(Semaphore::new(UPDATE_CONCURRENCY));
        let mut tasks = tokio::task::JoinSet::new();
        for (manga_id, source_id, key) in entries {
            let (app, limit) = (self.clone(), limit.clone());
            tasks.spawn(async move {
                let _permit = limit.acquire_owned().await;
                let result = async {
                    let chapters: Vec<ChapterEntry> = app.plugins.call(&source_id, Request::Chapters { key }).await?;
                    let before = app.db.max_chapter_id(manga_id)?;
                    let added = app.db.sync_chapters(manga_id, &chapters)?;
                    // Local files are already on the phone: nothing to download.
                    let to_download = if added > 0 && source_id != LOCAL_SOURCE_ID {
                        app.db.new_chapters_to_download(manga_id, before)?
                    } else {
                        Vec::new()
                    };
                    Ok::<_, crate::error::CoreError>((added, to_download))
                }
                .await;
                (manga_id, result)
            });
        }

        let mut out =
            LibraryUpdateResult { checked: 0, skipped, new_chapters: 0, failed: Vec::new(), to_download: Vec::new() };
        while let Some(joined) = tasks.join_next().await {
            let (manga_id, result) = joined?;
            out.checked += 1;
            match result {
                Ok((n, to_download)) => {
                    out.new_chapters += n;
                    out.to_download.extend(to_download);
                }
                Err(e) => {
                    let title = self.db.manga(manga_id).map(|m| m.title).unwrap_or_else(|_| manga_id.to_string());
                    log::warn!("update failed for {title}: {e}");
                    out.failed.push(title);
                }
            }
        }
        Ok(out)
    }
}
