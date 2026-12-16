//! Theme repositories, install/update and import.

use super::App;
use crate::db::Database;
use crate::error::{CoreError, Result};
use crate::model::{InstalledTheme, RepoError, ThemeCatalog, ThemeListing, ThemeRepo};
use crate::net::Http;
use crate::plugins::repository::{normalize_repo_url, resolve};
use crate::themes::{ThemeFile, ThemeIndex, ThemeIndexEntry};
use std::collections::HashMap;

/// `repo_url` of themes imported from a file.
pub const LOCAL_REPO: &str = "local";
/// Holds the URL of the default repository that was added, so a later build
/// with a different default can swap it (0.3.0 stored "1" here).
const KEY_THEME_REPO_SEEDED: &str = "themes.default_repo_seeded";
/// The default 0.3.0 shipped with; that repository was published under another name.
const LEGACY_SEEDED_URL: &str = "https://raw.githubusercontent.com/TRMNL/NoctraThemes/repo/index.json";

impl App {
    pub(super) fn seed_default_theme_repo(&self) -> Result<()> {
        seed_theme_repo(&self.db, &self.config.default_theme_repo)
    }

    pub fn theme_repos(&self) -> Result<Vec<ThemeRepo>> {
        self.db.theme_repos()
    }

    pub async fn add_theme_repo(&self, input: &str) -> Result<ThemeRepo> {
        let url = normalize_repo_url(input)?;
        let index = fetch_index(&self.http, &url).await?;
        self.db.upsert_theme_repo(&url, &index.name)?;
        Ok(ThemeRepo { url, name: index.name })
    }

    pub fn remove_theme_repo(&self, url: &str) -> Result<()> {
        self.db.remove_theme_repo(url)
    }

    pub fn installed_themes(&self) -> Result<Vec<InstalledTheme>> {
        self.db.installed_themes()
    }

    /// Every theme offered by every repository, with local install state.
    pub async fn theme_catalog(&self) -> Result<ThemeCatalog> {
        let installed: HashMap<String, String> =
            self.db.installed_themes()?.into_iter().map(|t| (t.id, t.version)).collect();
        let mut tasks = tokio::task::JoinSet::new();
        for repo in self.db.theme_repos()? {
            let http = self.http.clone();
            tasks.spawn(async move {
                let result = fetch_index(&http, &repo.url).await;
                (repo, result)
            });
        }
        let mut catalog = ThemeCatalog { themes: Vec::new(), errors: Vec::new() };
        while let Some(joined) = tasks.join_next().await {
            let (repo, result) = joined?;
            match result {
                Ok(index) => catalog.themes.extend(index.themes.into_iter().map(|e| {
                    let installed_version = installed.get(&e.id).cloned();
                    let has_update = installed_version.as_deref().is_some_and(|v| newer(&e.version, v));
                    ThemeListing {
                        repo_url: repo.url.clone(),
                        id: e.id,
                        name: e.name,
                        author: e.author,
                        description: e.description,
                        version: e.version,
                        preview: e.preview.into_iter().filter(|c| crate::themes::is_hex_color(c)).collect(),
                        installed_version,
                        has_update,
                    }
                })),
                Err(e) => catalog.errors.push(RepoError { repo_url: repo.url, message: e.to_string() }),
            }
        }
        catalog.themes.sort_by_key(|t| t.name.to_lowercase());
        Ok(catalog)
    }

    /// Downloads, verifies and installs (or updates) a theme.
    pub async fn install_theme(&self, repo_url: &str, theme_id: &str) -> Result<InstalledTheme> {
        let index = fetch_index(&self.http, repo_url).await?;
        let entry = index
            .themes
            .iter()
            .find(|t| t.id == theme_id)
            .ok_or_else(|| CoreError::not_found(format!("theme {theme_id} in {repo_url}")))?;
        let json = download_theme(&self.http, repo_url, entry).await?;
        let theme = ThemeFile::parse(&json)?;
        if theme.id != entry.id {
            return Err(CoreError::Theme {
                reason: format!("{} declares id '{}' but the index lists '{}'", entry.file, theme.id, entry.id),
            });
        }
        self.save_theme(theme, json, repo_url)
    }

    /// Installs a theme file the user picked (e.g. one they are making).
    pub fn import_theme(&self, json: &str) -> Result<InstalledTheme> {
        let theme = ThemeFile::parse(json)?;
        self.save_theme(theme, json.to_owned(), LOCAL_REPO)
    }

    pub fn uninstall_theme(&self, id: &str) -> Result<()> {
        self.db.delete_theme(id)
    }

    fn save_theme(&self, theme: ThemeFile, json: String, repo_url: &str) -> Result<InstalledTheme> {
        let installed = InstalledTheme {
            id: theme.id,
            name: theme.name,
            author: theme.author,
            version: theme.version,
            repo_url: repo_url.to_owned(),
            json,
        };
        self.db.save_theme(&installed)?;
        Ok(installed)
    }
}

fn newer(candidate: &str, current: &str) -> bool {
    match (semver::Version::parse(candidate), semver::Version::parse(current)) {
        (Ok(a), Ok(b)) => a > b,
        _ => false,
    }
}

async fn fetch_index(http: &Http, url: &str) -> Result<ThemeIndex> {
    let res = http.client().get(url).header("Cache-Control", "no-cache").send().await?;
    if !res.status().is_success() {
        return Err(CoreError::Network { reason: format!("{url} returned {}", res.status()) });
    }
    res.json().await.map_err(|e| CoreError::Theme { reason: format!("invalid theme index at {url}: {e}") })
}

async fn download_theme(http: &Http, index_url: &str, entry: &ThemeIndexEntry) -> Result<String> {
    let url = resolve(index_url, &entry.file);
    let res = http.client().get(&url).header("Cache-Control", "no-cache").send().await?;
    if !res.status().is_success() {
        return Err(CoreError::Network { reason: format!("{url} returned {}", res.status()) });
    }
    let bytes = res.bytes().await?.to_vec();
    let actual = crate::net::hex_sha256(&bytes);
    if !actual.eq_ignore_ascii_case(&entry.sha256) {
        return Err(CoreError::Theme {
            reason: format!(
                "{} failed its integrity check (expected sha256 {}, got {actual})",
                entry.name, entry.sha256
            ),
        });
    }
    String::from_utf8(bytes).map_err(|_| CoreError::Theme { reason: format!("{url} is not UTF-8 text") })
}

/// Adds the build's default theme repository once. If the default changed since
/// it was added, the old one is replaced, unless the user already removed it.
fn seed_theme_repo(db: &Database, input: &str) -> Result<()> {
    let input = input.trim();
    if input.is_empty() {
        return Ok(());
    }
    let url = normalize_repo_url(input)?;
    match db.get_setting(KEY_THEME_REPO_SEEDED)?.as_deref() {
        Some(seeded) if seeded == url => return Ok(()),
        Some(seeded) => {
            let old = if seeded == "1" { LEGACY_SEEDED_URL } else { seeded };
            if db.theme_repos()?.iter().any(|r| r.url == old) {
                db.remove_theme_repo(old)?;
                db.upsert_theme_repo(&url, "Noctra themes")?;
            }
        }
        None => db.upsert_theme_repo(&url, "Noctra themes")?,
    }
    db.set_setting(KEY_THEME_REPO_SEEDED, &url)
}

#[cfg(test)]
mod tests {
    use super::{LEGACY_SEEDED_URL, newer, seed_theme_repo};
    use crate::db::Database;

    fn urls(db: &Database) -> Vec<String> {
        db.theme_repos().unwrap().into_iter().map(|r| r.url).collect()
    }

    #[test]
    fn default_repo_is_added_once_and_moved_when_renamed() {
        let new = "https://raw.githubusercontent.com/TRMNL/Noctra-Themes/repo/index.json";

        // A 0.3.0 install: old default added, marker "1".
        let db = Database::in_memory().unwrap();
        db.upsert_theme_repo(LEGACY_SEEDED_URL, "Noctra themes").unwrap();
        db.set_setting("themes.default_repo_seeded", "1").unwrap();
        seed_theme_repo(&db, "TRMNL/Noctra-Themes").unwrap();
        assert_eq!(urls(&db), [new]);
        // Removing it afterwards sticks.
        db.remove_theme_repo(new).unwrap();
        seed_theme_repo(&db, "TRMNL/Noctra-Themes").unwrap();
        assert!(urls(&db).is_empty());

        // A 0.3.0 install where the user removed the old default: nothing comes back.
        let db = Database::in_memory().unwrap();
        db.set_setting("themes.default_repo_seeded", "1").unwrap();
        seed_theme_repo(&db, "TRMNL/Noctra-Themes").unwrap();
        assert!(urls(&db).is_empty());

        // A fresh install.
        let db = Database::in_memory().unwrap();
        seed_theme_repo(&db, "TRMNL/Noctra-Themes").unwrap();
        assert_eq!(urls(&db), [new]);
    }

    #[test]
    fn versions_compare_semantically() {
        assert!(newer("1.10.0", "1.9.0"));
        assert!(!newer("1.0.0", "1.0.0"));
        assert!(!newer("junk", "1.0.0"));
    }
}
