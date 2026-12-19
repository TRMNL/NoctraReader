//! The data folder: a folder the user picks outside the app's private storage, so it
//! survives uninstalling the app. It holds
//!
//! - `noctra-data.json`: the same file as a backup (library, progress, stats, plugins,
//!   themes, settings), rewritten by the app whenever it goes to the background;
//! - `downloads/<origin>/`: downloaded chapters, stored here instead of in private
//!   storage while a data folder is set.
//!
//! A download's folder is named after where the chapter comes from (source, series key,
//! chapter key), not after its database id, so after a reinstall and a restore the same
//! files belong to the same chapters again ([`App::relink_downloads`]).

use super::App;
use crate::db::ChapterOrigin;
use crate::error::{CoreError, Result};
use crate::model::{BackupSummary, DataFolderBackup};
use sha2::{Digest, Sha256};
use std::collections::HashSet;
use std::sync::Arc;

/// The backup file kept in the data folder.
pub const DATA_FILE: &str = "noctra-data.json";
/// Downloads inside the data folder.
pub(super) const DOWNLOADS: &str = "downloads";

/// The data folder, implemented by the app over Android's document tree. Paths are
/// relative to the folder, with `/` between parts; `""` is the folder itself. The core
/// calls these from background threads only.
#[uniffi::export(with_foreign)]
pub trait DataFolder: Send + Sync {
    /// The folder's name, or `None` when access to it was lost.
    fn folder_name(&self) -> Option<String>;
    /// Whether a file or folder exists.
    fn exists(&self, path: String) -> bool;
    /// A file's bytes, or `None` when it can't be read.
    fn read(&self, path: String) -> Option<Vec<u8>>;
    /// Writes a file, replacing one that is there and creating folders on the way.
    /// Must never leave a half-written file at `path`. False when it fails.
    fn write(&self, path: String, bytes: Vec<u8>) -> bool;
    /// Names of the entries of a folder, or `None` when it doesn't exist.
    fn list(&self, path: String) -> Option<Vec<String>>;
    /// Deletes a file, or a folder with everything in it. True when it is gone.
    fn delete(&self, path: String) -> bool;
    /// Bytes used by a file, or by everything in a folder.
    fn size(&self, path: String) -> u64;
}

/// The data folder's subfolder for one chapter's download.
pub(super) fn origin_dir(origin: &ChapterOrigin) -> String {
    let mut hash = Sha256::new();
    for part in [&origin.source_id, &origin.manga_key, &origin.chapter_key] {
        hash.update(part.as_bytes());
        hash.update([0u8]);
    }
    let hex: String = hash.finalize().iter().take(16).map(|b| format!("{b:02x}")).collect();
    format!("{DOWNLOADS}/{hex}")
}

impl App {
    /// Switches downloads to `folder`, or back to private storage with `None`.
    pub fn set_data_folder(&self, folder: Option<Arc<dyn DataFolder>>) {
        *self.data_folder.write().unwrap_or_else(|p| p.into_inner()) = folder;
    }

    pub(super) fn data_folder(&self) -> Option<Arc<dyn DataFolder>> {
        self.data_folder.read().unwrap_or_else(|p| p.into_inner()).clone()
    }

    fn require_data_folder(&self) -> Result<Arc<dyn DataFolder>> {
        self.data_folder().ok_or_else(|| CoreError::Io { reason: "no data folder is set".into() })
    }

    /// Writes the library, settings and the rest to the data folder's backup file.
    pub fn save_to_data_folder(&self) -> Result<()> {
        let folder = self.require_data_folder()?;
        let json = self.export_backup()?;
        if !folder.write(DATA_FILE.into(), json.into_bytes()) {
            return Err(CoreError::Io { reason: "can't write to the data folder; pick it again in Settings".into() });
        }
        Ok(())
    }

    /// What the data folder's backup file holds, or `None` when it has none.
    pub fn data_folder_backup(&self) -> Result<Option<DataFolderBackup>> {
        let folder = self.require_data_folder()?;
        let Some(bytes) = folder.read(DATA_FILE.into()) else { return Ok(None) };
        let json = String::from_utf8(bytes).map_err(|_| CoreError::Backup { reason: "not a Noctra backup".into() })?;
        Ok(Some(Self::describe_backup(&json)?))
    }

    /// Restores the data folder's backup file on top of what is here (merging, like
    /// any restore), then picks up the downloads already in the folder.
    pub async fn restore_from_data_folder(&self) -> Result<BackupSummary> {
        let folder = self.require_data_folder()?;
        let bytes = folder
            .read(DATA_FILE.into())
            .ok_or_else(|| CoreError::Backup { reason: "the data folder has no Noctra data".into() })?;
        let json = String::from_utf8(bytes).map_err(|_| CoreError::Backup { reason: "not a Noctra backup".into() })?;
        let summary = self.import_backup(&json).await?;
        self.relink_downloads()?;
        Ok(summary)
    }

    /// Marks chapters whose download is in the data folder as downloaded. Needed after a
    /// restore, since the restored chapters don't know about their files yet. Returns how
    /// many chapters it found.
    pub fn relink_downloads(&self) -> Result<u32> {
        let Some(folder) = self.data_folder() else { return Ok(0) };
        let Some(names) = folder.list(DOWNLOADS.into()) else { return Ok(0) };
        let names: HashSet<String> = names.into_iter().collect();
        let mut found = Vec::new();
        for origin in self.db.chapter_origins()? {
            if origin.downloaded {
                continue;
            }
            let dir = origin_dir(&origin);
            let name = dir.rsplit('/').next().unwrap_or_default();
            if names.contains(name) && folder.exists(format!("{dir}/{}", super::downloads::MANIFEST)) {
                found.push(origin.chapter_id);
            }
        }
        self.db.set_downloaded(&found, true)?;
        Ok(found.len() as u32)
    }

    /// Moves chapters downloaded to private storage into the data folder. Each chapter
    /// stays readable throughout: it is read from private storage until its copy in the
    /// folder is complete. Returns how many chapters were moved.
    pub fn move_downloads_to_data_folder(&self) -> Result<u32> {
        let folder = self.require_data_folder()?;
        let root = self.downloads_root();
        let Ok(entries) = std::fs::read_dir(&root) else { return Ok(0) };
        let mut moved = 0;
        for entry in entries.flatten() {
            let Some(chapter_id) = entry.file_name().to_str().and_then(|n| n.parse::<i64>().ok()) else { continue };
            let dir = entry.path();
            // Only finished downloads: an unfinished one is fetched again into the folder.
            let Ok(manifest) = std::fs::read_to_string(dir.join(super::downloads::MANIFEST)) else { continue };
            let Ok(origin) = self.db.chapter_origin(chapter_id) else {
                // The chapter is gone from the database: nothing can open these files.
                let _ = std::fs::remove_dir_all(&dir);
                continue;
            };
            let target = origin_dir(&origin);
            let target_manifest = format!("{target}/{}", super::downloads::MANIFEST);
            if !folder.exists(target_manifest.clone()) {
                let copied = manifest.lines().filter(|l| !l.trim().is_empty()).all(|index| {
                    let index = index.trim();
                    match std::fs::read(dir.join(index)) {
                        Ok(bytes) => folder.write(format!("{target}/{index}"), bytes),
                        Err(_) => false,
                    }
                });
                if !copied || !folder.write(target_manifest, manifest.into_bytes()) {
                    return Err(CoreError::Io {
                        reason: format!("couldn't copy downloads to the data folder ({moved} moved so far)"),
                    });
                }
            }
            std::fs::remove_dir_all(&dir)?;
            moved += 1;
        }
        Ok(moved)
    }

    /// The summary shown before restoring a backup.
    fn describe_backup(json: &str) -> Result<DataFolderBackup> {
        #[derive(serde::Deserialize)]
        struct Head {
            format: String,
            created_at: i64,
            app_version: String,
            #[serde(default)]
            manga: Vec<serde::de::IgnoredAny>,
        }
        let head: Head = serde_json::from_str(json)
            .map_err(|e| CoreError::Backup { reason: format!("not a Noctra backup: {e}") })?;
        if head.format != super::backup::FORMAT {
            return Err(CoreError::Backup { reason: "not a Noctra backup".into() });
        }
        Ok(DataFolderBackup {
            saved_at: head.created_at,
            app_version: head.app_version,
            manga: head.manga.len() as u32,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::CoreConfig;
    use std::path::{Path, PathBuf};

    /// A data folder on the local disk, standing in for the app's document tree.
    struct DiskFolder(PathBuf);

    impl DataFolder for DiskFolder {
        fn folder_name(&self) -> Option<String> {
            Some("Noctra".into())
        }
        fn exists(&self, path: String) -> bool {
            self.0.join(path).exists()
        }
        fn read(&self, path: String) -> Option<Vec<u8>> {
            std::fs::read(self.0.join(path)).ok()
        }
        fn write(&self, path: String, bytes: Vec<u8>) -> bool {
            let path = self.0.join(path);
            std::fs::create_dir_all(path.parent().unwrap()).is_ok() && std::fs::write(path, bytes).is_ok()
        }
        fn list(&self, path: String) -> Option<Vec<String>> {
            let entries = std::fs::read_dir(self.0.join(path)).ok()?;
            Some(entries.flatten().map(|e| e.file_name().to_string_lossy().into_owned()).collect())
        }
        fn delete(&self, path: String) -> bool {
            let path = self.0.join(path);
            if path.is_dir() { std::fs::remove_dir_all(path).is_ok() } else { std::fs::remove_file(path).is_ok() }
        }
        fn size(&self, path: String) -> u64 {
            fn size(p: &Path) -> u64 {
                match std::fs::metadata(p) {
                    Ok(m) if m.is_dir() => std::fs::read_dir(p).unwrap().flatten().map(|e| size(&e.path())).sum(),
                    Ok(m) => m.len(),
                    Err(_) => 0,
                }
            }
            size(&self.0.join(path))
        }
    }

    const PNG: &[u8] = b"\x89PNG\r\n\x1a\n\0\0\0\rIHDR";

    fn app(rt: &tokio::runtime::Runtime, dir: &Path) -> Arc<App> {
        let config = CoreConfig {
            data_dir: dir.join("data").display().to_string(),
            cache_dir: dir.join("cache").display().to_string(),
            app_version: "1.0.0".into(),
            update_repo: String::new(),
            default_plugin_repo: String::new(),
            default_theme_repo: String::new(),
            mal_client_id: String::new(),
            mal_redirect_uri: String::new(),
            anilist_client_id: String::new(),
            user_agent: "test".into(),
        };
        App::new(config, rt.handle().clone()).unwrap()
    }

    /// Adds a series with one chapter and returns the chapter's id. `skip` chapters of
    /// another series come first, so ids differ between installs.
    fn add_chapter(app: &App, skip: usize) -> i64 {
        app.db
            .with(|c| {
                c.execute(
                    "INSERT INTO manga (source_id, key, title, in_library) VALUES ('other', 'o', 'Other', 1)",
                    [],
                )?;
                let other = c.last_insert_rowid();
                for i in 0..skip {
                    c.execute(
                        "INSERT INTO chapters (manga_id, key, title, fetched_at) VALUES (?1, ?2, 'x', 0)",
                        rusqlite::params![other, format!("skip{i}")],
                    )?;
                }
                c.execute(
                    "INSERT INTO manga (source_id, key, title, in_library) VALUES ('src', '/series', 'Series', 1)",
                    [],
                )?;
                let manga = c.last_insert_rowid();
                c.execute(
                    "INSERT INTO chapters (manga_id, key, title, fetched_at) VALUES (?1, '/ch1', 'Chapter 1', 0)",
                    [manga],
                )?;
                Ok(c.last_insert_rowid())
            })
            .unwrap()
    }

    #[test]
    fn downloads_survive_a_reinstall_through_the_data_folder() {
        let rt = tokio::runtime::Runtime::new().unwrap();
        let tmp = tempfile::tempdir().unwrap();
        let shared = tmp.path().join("folder");
        std::fs::create_dir_all(&shared).unwrap();

        // First install: a chapter downloaded before the data folder was set.
        let first = app(&rt, &tmp.path().join("first"));
        let chapter = add_chapter(&first, 0);
        let internal = first.downloads_root().join(chapter.to_string());
        std::fs::create_dir_all(&internal).unwrap();
        std::fs::write(internal.join("0"), PNG).unwrap();
        std::fs::write(internal.join("1"), PNG).unwrap();
        std::fs::write(internal.join(super::super::downloads::MANIFEST), "0\n1").unwrap();
        first.db.set_downloaded(&[chapter], true).unwrap();

        first.set_data_folder(Some(Arc::new(DiskFolder(shared.clone()))));
        assert_eq!(first.move_downloads_to_data_folder().unwrap(), 1);
        assert!(!internal.exists(), "moved, not copied");
        let pages = first.local_pages(chapter).unwrap();
        assert_eq!(pages.len(), 2);
        assert!(pages[0].url.starts_with("noctra-data:downloads/"));
        assert_eq!(rt.block_on(first.local_page_bytes(&pages[1].url)).unwrap().unwrap(), PNG);
        assert!(first.downloads_size() > 0);
        first.save_to_data_folder().unwrap();

        // Reinstall: an empty database, the same folder picked again.
        let second = app(&rt, &tmp.path().join("second"));
        second.set_data_folder(Some(Arc::new(DiskFolder(shared.clone()))));
        let backup = second.data_folder_backup().unwrap().unwrap();
        assert_eq!(backup.manga, 2);
        let chapter = add_chapter(&second, 3); // what the restore does, under a new id
        assert_eq!(second.relink_downloads().unwrap(), 1);
        assert!(second.db.chapter(chapter).unwrap().downloaded);
        assert_eq!(second.local_pages(chapter).unwrap().len(), 2);
        assert_eq!(second.relink_downloads().unwrap(), 0, "already linked");

        second.delete_downloads(&[chapter]).unwrap();
        assert!(second.local_pages(chapter).is_none());
        assert_eq!(second.downloads_size(), 0);
    }

    #[test]
    fn folder_pages_cannot_reach_outside_downloads() {
        let rt = tokio::runtime::Runtime::new().unwrap();
        let tmp = tempfile::tempdir().unwrap();
        let app = app(&rt, tmp.path());
        let folder = Arc::new(DiskFolder(tmp.path().join("folder")));
        folder.write(DATA_FILE.into(), PNG.to_vec());
        app.set_data_folder(Some(folder));
        for url in ["noctra-data:noctra-data.json", "noctra-data:downloads/../noctra-data.json"] {
            assert!(rt.block_on(app.local_page_bytes(url)).unwrap().is_err(), "{url}");
        }
    }
}
