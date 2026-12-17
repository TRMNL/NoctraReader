//! Library categories: user-named shelves such as "Reading" or "Plan to read".
//! A series can be in any number of them, or in none.

use super::Database;
use crate::error::{CoreError, Result};
use crate::model::Category;
use rusqlite::{Connection, OptionalExtension, params};

/// Longest category name, in characters. Keeps the library tabs readable.
const MAX_NAME_CHARS: usize = 40;

fn clean_name(name: &str) -> Result<String> {
    let name = name.split_whitespace().collect::<Vec<_>>().join(" ");
    if name.is_empty() {
        return Err(CoreError::invalid("Give the category a name."));
    }
    if name.chars().count() > MAX_NAME_CHARS {
        return Err(CoreError::invalid(format!("Category names can be up to {MAX_NAME_CHARS} characters.")));
    }
    Ok(name)
}

/// Fails when another category (not `except`) already has `name`, ignoring case.
fn ensure_unique(c: &Connection, name: &str, except: Option<i64>) -> Result<()> {
    let clash: Option<i64> = c
        .query_row(
            "SELECT id FROM categories WHERE name = ?1 COLLATE NOCASE AND id IS NOT ?2",
            params![name, except],
            |r| r.get(0),
        )
        .optional()?;
    match clash {
        Some(_) => Err(CoreError::invalid(format!("There is already a category called \"{name}\"."))),
        None => Ok(()),
    }
}

fn insert(c: &Connection, name: &str) -> Result<i64> {
    c.execute(
        "INSERT INTO categories (name, position)
         VALUES (?1, (SELECT COALESCE(MAX(position) + 1, 0) FROM categories))",
        [name],
    )?;
    Ok(c.last_insert_rowid())
}

impl Database {
    /// Every category in the user's order, with how many library series each holds.
    pub fn categories(&self) -> Result<Vec<Category>> {
        self.with(|c| {
            let mut stmt = c.prepare(
                "SELECT cat.id, cat.name,
                        (SELECT COUNT(*) FROM manga_categories mc JOIN manga m ON m.id = mc.manga_id
                          WHERE mc.category_id = cat.id AND m.in_library = 1)
                 FROM categories cat ORDER BY cat.position, cat.id",
            )?;
            let rows = stmt
                .query_map([], |r| Ok(Category { id: r.get(0)?, name: r.get(1)?, manga_count: r.get(2)? }))?
                .collect::<rusqlite::Result<_>>()?;
            Ok(rows)
        })
    }

    /// Adds a category at the end of the list.
    pub fn create_category(&self, name: &str) -> Result<Category> {
        let name = clean_name(name)?;
        self.with(|c| {
            ensure_unique(c, &name, None)?;
            let id = insert(c, &name)?;
            Ok(Category { id, name, manga_count: 0 })
        })
    }

    pub fn rename_category(&self, id: i64, name: &str) -> Result<()> {
        let name = clean_name(name)?;
        self.with(|c| {
            ensure_unique(c, &name, Some(id))?;
            if c.execute("UPDATE categories SET name = ?2 WHERE id = ?1", params![id, name])? == 0 {
                return Err(CoreError::not_found(format!("category {id}")));
            }
            Ok(())
        })
    }

    /// Deletes a category. Its series stay in the library.
    pub fn delete_category(&self, id: i64) -> Result<()> {
        self.with(|c| {
            c.execute("DELETE FROM categories WHERE id = ?1", [id])?;
            Ok(())
        })
    }

    /// Puts the categories in the order of `ids`. Ones not listed keep their
    /// place after them.
    pub fn reorder_categories(&self, ids: &[i64]) -> Result<()> {
        self.with(|c| {
            let tx = c.transaction()?;
            let offset = ids.len() as i64;
            tx.execute("UPDATE categories SET position = position + ?1", [offset])?;
            {
                let mut stmt = tx.prepare("UPDATE categories SET position = ?2 WHERE id = ?1")?;
                for (i, id) in ids.iter().enumerate() {
                    stmt.execute(params![id, i as i64])?;
                }
            }
            tx.commit()?;
            Ok(())
        })
    }

    /// The categories a series is in.
    pub fn manga_categories(&self, manga_id: i64) -> Result<Vec<i64>> {
        self.with(|c| {
            let mut stmt = c.prepare(
                "SELECT mc.category_id FROM manga_categories mc JOIN categories cat ON cat.id = mc.category_id
                 WHERE mc.manga_id = ?1 ORDER BY cat.position, cat.id",
            )?;
            let ids = stmt.query_map([manga_id], |r| r.get(0))?.collect::<rusqlite::Result<_>>()?;
            Ok(ids)
        })
    }

    /// Puts each of `manga_ids` in exactly `category_ids` (none when empty).
    pub fn set_manga_categories(&self, manga_ids: &[i64], category_ids: &[i64]) -> Result<()> {
        self.with(|c| {
            let tx = c.transaction()?;
            {
                let mut clear = tx.prepare("DELETE FROM manga_categories WHERE manga_id = ?1")?;
                let mut add = tx.prepare(
                    "INSERT OR IGNORE INTO manga_categories (manga_id, category_id)
                     SELECT ?1, id FROM categories WHERE id = ?2",
                )?;
                for &manga_id in manga_ids {
                    clear.execute([manga_id])?;
                    for &category_id in category_ids {
                        add.execute(params![manga_id, category_id])?;
                    }
                }
            }
            tx.commit()?;
            Ok(())
        })
    }

    #[cfg(test)]
    fn manga_category_names(&self, manga_id: i64) -> Result<Vec<String>> {
        self.with(|c| {
            let mut stmt = c.prepare(
                "SELECT cat.name FROM manga_categories mc JOIN categories cat ON cat.id = mc.category_id
                 WHERE mc.manga_id = ?1 ORDER BY cat.position, cat.id",
            )?;
            let names = stmt.query_map([manga_id], |r| r.get(0))?.collect::<rusqlite::Result<_>>()?;
            Ok(names)
        })
    }

    /// Adds a series to the named categories, creating any that are missing.
    /// Used by restore, so it only ever adds.
    pub(crate) fn add_to_categories_by_name(&self, manga_id: i64, names: &[String]) -> Result<()> {
        let names: Vec<String> = names.iter().filter_map(|n| clean_name(n).ok()).collect();
        self.with(|c| {
            let tx = c.transaction()?;
            for name in &names {
                let existing: Option<i64> = tx
                    .query_row("SELECT id FROM categories WHERE name = ?1 COLLATE NOCASE", [name], |r| r.get(0))
                    .optional()?;
                let id = match existing {
                    Some(id) => id,
                    None => insert(&tx, name)?,
                };
                tx.execute(
                    "INSERT OR IGNORE INTO manga_categories (manga_id, category_id) VALUES (?1, ?2)",
                    params![manga_id, id],
                )?;
            }
            tx.commit()?;
            Ok(())
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::LibrarySort;
    use noctra_plugin_api::MangaEntry;

    fn library_manga(db: &Database, key: &str) -> i64 {
        let id = db.ensure_manga("src", &MangaEntry { key: key.into(), title: key.into(), cover_url: None }).unwrap();
        db.set_in_library(id, true).unwrap();
        id
    }

    fn names(db: &Database) -> Vec<String> {
        db.categories().unwrap().into_iter().map(|c| c.name).collect()
    }

    #[test]
    fn starts_with_the_default_categories() {
        let db = Database::in_memory().unwrap();
        assert_eq!(names(&db), ["Reading", "Plan to read", "Completed"]);
    }

    #[test]
    fn create_rename_delete_reorder() {
        let db = Database::in_memory().unwrap();
        let fav = db.create_category("  My   favourites ").unwrap();
        assert_eq!(fav.name, "My favourites");
        assert_eq!(names(&db).last().unwrap(), "My favourites");

        assert!(matches!(db.create_category("reading"), Err(CoreError::Invalid { .. })), "duplicate, any case");
        assert!(matches!(db.create_category("   "), Err(CoreError::Invalid { .. })));
        assert!(matches!(db.create_category(&"x".repeat(41)), Err(CoreError::Invalid { .. })));

        db.rename_category(fav.id, "Favourites").unwrap();
        db.rename_category(fav.id, "FAVOURITES").unwrap(); // its own name in another case is fine
        assert!(matches!(db.rename_category(fav.id, "Completed"), Err(CoreError::Invalid { .. })));
        assert!(matches!(db.rename_category(999, "Nope"), Err(CoreError::NotFound { .. })));

        let ids: Vec<i64> = db.categories().unwrap().iter().map(|c| c.id).collect();
        db.reorder_categories(&[ids[3], ids[0]]).unwrap();
        assert_eq!(names(&db), ["FAVOURITES", "Reading", "Plan to read", "Completed"]);

        db.delete_category(ids[0]).unwrap();
        assert_eq!(names(&db), ["FAVOURITES", "Plan to read", "Completed"]);
    }

    #[test]
    fn series_in_categories() {
        let db = Database::in_memory().unwrap();
        let cats = db.categories().unwrap();
        let (reading, planned) = (cats[0].id, cats[1].id);
        let a = library_manga(&db, "/a");
        let b = library_manga(&db, "/b");

        db.set_manga_categories(&[a, b], &[reading]).unwrap();
        db.set_manga_categories(&[b], &[planned, reading, 999]).unwrap();
        assert_eq!(db.manga_categories(a).unwrap(), [reading]);
        assert_eq!(db.manga_categories(b).unwrap(), [reading, planned], "in category order, unknown ids dropped");
        let counts: Vec<u32> = db.categories().unwrap().iter().map(|c| c.manga_count).collect();
        assert_eq!(counts, [2, 1, 0]);

        let lib = db.library(LibrarySort::Title, None).unwrap();
        let mut b_ids = lib.iter().find(|i| i.manga_id == b).unwrap().category_ids.clone();
        b_ids.sort();
        assert_eq!(b_ids, [reading, planned]);

        // Deleting a category keeps the series; leaving the library clears its categories.
        db.delete_category(planned).unwrap();
        assert_eq!(db.manga_categories(b).unwrap(), [reading]);
        db.set_in_library(b, false).unwrap();
        assert!(db.manga_categories(b).unwrap().is_empty());
        db.set_manga_categories(&[a], &[]).unwrap();
        assert!(db.library(LibrarySort::Title, None).unwrap()[0].category_ids.is_empty());
    }

    #[test]
    fn restore_adds_by_name() {
        let db = Database::in_memory().unwrap();
        let a = library_manga(&db, "/a");
        db.add_to_categories_by_name(a, &["reading".into(), "Webtoons".into(), " ".into()]).unwrap();
        assert_eq!(db.manga_category_names(a).unwrap(), ["Reading", "Webtoons"]);
        assert_eq!(names(&db).len(), 4);
    }
}
