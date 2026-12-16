use super::{Database, now};
use crate::error::Result;
use crate::model::{InstalledTheme, ThemeRepo};
use rusqlite::params;

impl Database {
    pub fn theme_repos(&self) -> Result<Vec<ThemeRepo>> {
        self.with(|c| {
            let mut stmt = c.prepare("SELECT url, name FROM theme_repos ORDER BY added_at")?;
            let rows = stmt
                .query_map([], |r| Ok(ThemeRepo { url: r.get(0)?, name: r.get(1)? }))?
                .collect::<rusqlite::Result<_>>()?;
            Ok(rows)
        })
    }

    pub fn upsert_theme_repo(&self, url: &str, name: &str) -> Result<()> {
        self.with(|c| {
            c.execute(
                "INSERT INTO theme_repos (url, name, added_at) VALUES (?1, ?2, ?3)
                 ON CONFLICT (url) DO UPDATE SET name = excluded.name",
                params![url, name, now()],
            )?;
            Ok(())
        })
    }

    pub fn remove_theme_repo(&self, url: &str) -> Result<()> {
        self.with(|c| {
            c.execute("DELETE FROM theme_repos WHERE url = ?1", [url])?;
            Ok(())
        })
    }

    pub fn installed_themes(&self) -> Result<Vec<InstalledTheme>> {
        self.with(|c| {
            let mut stmt =
                c.prepare("SELECT id, name, author, version, repo_url, json FROM themes ORDER BY name COLLATE NOCASE")?;
            let rows = stmt
                .query_map([], |r| {
                    Ok(InstalledTheme {
                        id: r.get(0)?,
                        name: r.get(1)?,
                        author: r.get(2)?,
                        version: r.get(3)?,
                        repo_url: r.get(4)?,
                        json: r.get(5)?,
                    })
                })?
                .collect::<rusqlite::Result<_>>()?;
            Ok(rows)
        })
    }

    pub fn save_theme(&self, t: &InstalledTheme) -> Result<()> {
        self.with(|c| {
            c.execute(
                "INSERT INTO themes (id, name, author, version, repo_url, json, installed_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
                 ON CONFLICT (id) DO UPDATE SET name = excluded.name, author = excluded.author,
                     version = excluded.version, repo_url = excluded.repo_url, json = excluded.json",
                params![t.id, t.name, t.author, t.version, t.repo_url, t.json, now()],
            )?;
            Ok(())
        })
    }

    pub fn delete_theme(&self, id: &str) -> Result<()> {
        self.with(|c| {
            c.execute("DELETE FROM themes WHERE id = ?1", [id])?;
            Ok(())
        })
    }
}
