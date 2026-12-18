//! Backups: one JSON file with the library, reading progress, reading stats, tracks,
//! repositories, themes and settings. Account tokens are never included.

use super::App;
use crate::db::{BackupManga, BackupSeriesStats};
use crate::error::{CoreError, Result};
use crate::model::BackupSummary;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

pub(super) const FORMAT: &str = "noctra-backup";
const VERSION: u32 = 1;

#[derive(Serialize, Deserialize)]
struct Backup {
    format: String,
    version: u32,
    created_at: i64,
    app_version: String,
    #[serde(default)]
    manga: Vec<BackupManga>,
    /// Library category names in the user's order, empty ones included.
    #[serde(default)]
    categories: Vec<String>,
    /// Time spent reading and chapters finished, per series (library or not).
    #[serde(default)]
    reading_stats: Vec<BackupSeriesStats>,
    #[serde(default)]
    plugin_repos: Vec<String>,
    /// Installed source plugin ids, reinstalled from the repositories on restore.
    #[serde(default)]
    plugins: Vec<String>,
    #[serde(default)]
    theme_repos: Vec<String>,
    /// Installed theme files, with where they came from.
    #[serde(default)]
    themes: Vec<BackupTheme>,
    #[serde(default)]
    settings: BTreeMap<String, String>,
}

#[derive(Serialize, Deserialize)]
struct BackupTheme {
    repo_url: String,
    json: String,
}

impl App {
    pub fn export_backup(&self) -> Result<String> {
        let backup = Backup {
            format: FORMAT.into(),
            version: VERSION,
            created_at: crate::db::now(),
            app_version: self.config.app_version.clone(),
            manga: self.db.backup_library()?,
            categories: self.db.categories()?.into_iter().map(|c| c.name).collect(),
            reading_stats: self.db.backup_reading_stats()?,
            plugin_repos: self.db.repos()?.into_iter().map(|r| r.url).collect(),
            plugins: self.db.installed_plugin_ids()?,
            theme_repos: self.db.theme_repos()?.into_iter().map(|r| r.url).collect(),
            themes: self
                .db
                .installed_themes()?
                .into_iter()
                .map(|t| BackupTheme { repo_url: t.repo_url, json: t.json })
                .collect(),
            settings: self.db.portable_settings()?.into_iter().collect(),
        };
        Ok(serde_json::to_string_pretty(&backup)?)
    }

    /// Restores a backup on top of the current data (merging, never deleting),
    /// then installs the sources it used.
    pub async fn import_backup(&self, json: &str) -> Result<BackupSummary> {
        let backup: Backup = serde_json::from_str(json)
            .map_err(|e| CoreError::Backup { reason: format!("not a Noctra backup: {e}") })?;
        if backup.format != FORMAT {
            return Err(CoreError::Backup { reason: "not a Noctra backup".into() });
        }
        if backup.version > VERSION {
            return Err(CoreError::Backup {
                reason: "this backup was made by a newer version of Noctra; update first".into(),
            });
        }

        let mut summary = BackupSummary { manga: 0, chapters: 0, missing_sources: Vec::new() };
        for name in &backup.categories {
            // Fails harmlessly for names already here (in any case) or unusable ones.
            let _ = self.db.create_category(name);
        }
        for manga in &backup.manga {
            summary.chapters += self.db.restore_manga(manga)?;
            summary.manga += 1;
            if !manga.categories.is_empty()
                && let Some(m) = self.db.find_manga(&manga.source_id, &manga.key)?
            {
                self.db.add_to_categories_by_name(m.id, &manga.categories)?;
            }
        }
        for stats in &backup.reading_stats {
            self.db.restore_reading_stats(stats)?;
        }
        for (key, value) in &backup.settings {
            if crate::db::is_portable_setting(key) {
                self.db.set_setting(key, value)?;
            }
        }
        for url in &backup.theme_repos {
            if !self.db.theme_repos()?.iter().any(|r| &r.url == url) {
                self.db.upsert_theme_repo(url, url)?;
            }
        }
        for theme in &backup.themes {
            if let Err(e) = self.import_theme(&theme.json).and_then(|mut t| {
                t.repo_url = theme.repo_url.clone();
                self.db.save_theme(&t)
            }) {
                log::warn!("skipping a theme from the backup: {e}");
            }
        }
        for url in &backup.plugin_repos {
            if !self.db.repos()?.iter().any(|r| &r.url == url) {
                // Use the index's name when reachable; the URL otherwise.
                if self.plugins.add_repo(url).await.is_err() {
                    self.db.upsert_repo(url, url)?;
                }
            }
        }

        // Sources: the backup's plugins plus any its series need.
        let mut wanted: Vec<String> = backup.plugins.clone();
        wanted.extend(backup.manga.iter().map(|m| m.source_id.clone()));
        wanted.sort();
        wanted.dedup();
        let installed = self.db.installed_plugin_ids()?;
        let missing: Vec<String> = wanted.into_iter().filter(|id| !installed.contains(id)).collect();
        if !missing.is_empty() {
            let catalog = self.plugins.catalog().await.ok();
            for id in missing {
                let offer = catalog.as_ref().and_then(|c| c.plugins.iter().find(|p| p.id == id));
                let installed = match offer {
                    Some(p) => self.plugins.install(&p.repo_url, &id).await.is_ok(),
                    None => false,
                };
                if !installed {
                    summary.missing_sources.push(id);
                }
            }
        }
        Ok(summary)
    }
}
