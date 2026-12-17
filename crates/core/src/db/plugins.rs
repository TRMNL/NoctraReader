use super::{Database, now};
use crate::error::Result;
use crate::model::PluginRepo;
use rusqlite::{OptionalExtension, params};

/// A plugin installed on this device.
#[derive(Debug, Clone, PartialEq)]
pub struct InstalledPlugin {
    pub id: String,
    pub name: String,
    pub version: String,
    pub lang: String,
    pub nsfw: bool,
    pub base_url: String,
    pub supports_latest: bool,
    pub icon_url: Option<String>,
    pub repo_url: String,
    pub sha256: String,
    /// For a template plugin installed for one site: that site, as a JSON `SiteConfig`.
    pub site: Option<String>,
}

impl Database {
    pub fn repos(&self) -> Result<Vec<PluginRepo>> {
        self.with(|c| {
            let mut stmt = c.prepare("SELECT url, name FROM plugin_repos ORDER BY added_at")?;
            let rows = stmt
                .query_map([], |r| Ok(PluginRepo { url: r.get(0)?, name: r.get(1)? }))?
                .collect::<rusqlite::Result<_>>()?;
            Ok(rows)
        })
    }

    pub fn upsert_repo(&self, url: &str, name: &str) -> Result<()> {
        self.with(|c| {
            c.execute(
                "INSERT INTO plugin_repos (url, name, added_at) VALUES (?1, ?2, ?3)
                 ON CONFLICT (url) DO UPDATE SET name = excluded.name",
                params![url, name, now()],
            )?;
            Ok(())
        })
    }

    pub fn remove_repo(&self, url: &str) -> Result<()> {
        self.with(|c| {
            c.execute("DELETE FROM plugin_repos WHERE url = ?1", [url])?;
            Ok(())
        })
    }

    pub fn installed_plugins(&self) -> Result<Vec<InstalledPlugin>> {
        self.with(|c| {
            let mut stmt = c.prepare(
                "SELECT id, name, version, lang, nsfw, base_url, supports_latest, icon_url, repo_url, sha256, site
                 FROM plugins ORDER BY name COLLATE NOCASE",
            )?;
            let rows = stmt.query_map([], row_to_plugin)?.collect::<rusqlite::Result<_>>()?;
            Ok(rows)
        })
    }

    pub fn installed_plugin(&self, id: &str) -> Result<Option<InstalledPlugin>> {
        self.with(|c| {
            Ok(c.query_row(
                "SELECT id, name, version, lang, nsfw, base_url, supports_latest, icon_url, repo_url, sha256, site
                 FROM plugins WHERE id = ?1",
                [id],
                row_to_plugin,
            )
            .optional()?)
        })
    }

    pub fn save_plugin(&self, p: &InstalledPlugin) -> Result<()> {
        self.with(|c| {
            c.execute(
                "INSERT OR REPLACE INTO plugins
                    (id, name, version, lang, nsfw, base_url, supports_latest, icon_url, repo_url, sha256, installed_at, site)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)",
                params![
                    p.id,
                    p.name,
                    p.version,
                    p.lang,
                    p.nsfw,
                    p.base_url,
                    p.supports_latest,
                    p.icon_url,
                    p.repo_url,
                    p.sha256,
                    now(),
                    p.site
                ],
            )?;
            Ok(())
        })
    }

    pub fn delete_plugin(&self, id: &str) -> Result<()> {
        self.with(|c| {
            c.execute("DELETE FROM plugins WHERE id = ?1", [id])?;
            Ok(())
        })
    }
}

fn row_to_plugin(r: &rusqlite::Row<'_>) -> rusqlite::Result<InstalledPlugin> {
    Ok(InstalledPlugin {
        id: r.get(0)?,
        name: r.get(1)?,
        version: r.get(2)?,
        lang: r.get(3)?,
        nsfw: r.get(4)?,
        base_url: r.get(5)?,
        supports_latest: r.get(6)?,
        icon_url: r.get(7)?,
        repo_url: r.get(8)?,
        sha256: r.get(9)?,
        site: r.get(10)?,
    })
}
