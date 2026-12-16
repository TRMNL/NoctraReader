//! Small key/value settings store, plus persisted cookies.

use super::Database;
use crate::error::Result;
use rusqlite::{OptionalExtension, params};

impl Database {
    pub fn get_setting(&self, key: &str) -> Result<Option<String>> {
        self.with(|c| Ok(c.query_row("SELECT value FROM kv WHERE key = ?1", [key], |r| r.get(0)).optional()?))
    }

    pub fn set_setting(&self, key: &str, value: &str) -> Result<()> {
        self.with(|c| {
            c.execute(
                "INSERT INTO kv (key, value) VALUES (?1, ?2) ON CONFLICT (key) DO UPDATE SET value = excluded.value",
                params![key, value],
            )?;
            Ok(())
        })
    }

    pub fn delete_setting(&self, key: &str) -> Result<()> {
        self.with(|c| {
            c.execute("DELETE FROM kv WHERE key = ?1", [key])?;
            Ok(())
        })
    }

    pub fn get_json<T: serde::de::DeserializeOwned>(&self, key: &str) -> Result<Option<T>> {
        Ok(self.get_setting(key)?.and_then(|s| serde_json::from_str(&s).ok()))
    }

    pub fn set_json<T: serde::Serialize>(&self, key: &str, value: &T) -> Result<()> {
        self.set_setting(key, &serde_json::to_string(value)?)
    }

    pub fn save_cookies(&self, url: &str, header: &str) -> Result<()> {
        self.with(|c| {
            c.execute(
                "INSERT INTO cookies (url, header) VALUES (?1, ?2)
                 ON CONFLICT (url) DO UPDATE SET header = excluded.header",
                params![url, header],
            )?;
            Ok(())
        })
    }

    pub fn all_cookies(&self) -> Result<Vec<(String, String)>> {
        self.with(|c| {
            let mut stmt = c.prepare("SELECT url, header FROM cookies")?;
            let rows = stmt.query_map([], |r| Ok((r.get(0)?, r.get(1)?)))?.collect::<rusqlite::Result<_>>()?;
            Ok(rows)
        })
    }

    pub fn clear_cookies(&self) -> Result<()> {
        self.with(|c| {
            c.execute("DELETE FROM cookies", [])?;
            Ok(())
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn settings_round_trip() {
        let db = Database::in_memory().unwrap();
        assert_eq!(db.get_setting("a").unwrap(), None);
        db.set_setting("a", "1").unwrap();
        db.set_setting("a", "2").unwrap();
        assert_eq!(db.get_setting("a").unwrap().as_deref(), Some("2"));
        db.set_json("j", &vec![1, 2]).unwrap();
        assert_eq!(db.get_json::<Vec<i32>>("j").unwrap(), Some(vec![1, 2]));
        db.delete_setting("a").unwrap();
        assert_eq!(db.get_setting("a").unwrap(), None);
    }
}
