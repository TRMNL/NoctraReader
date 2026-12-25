//! Schema migrations, tracked with `PRAGMA user_version`.
//!
//! To change the schema, append a new entry to [`MIGRATIONS`]. Never edit one
//! that has shipped.

use crate::error::Result;
use rusqlite::Connection;

const MIGRATIONS: &[&str] = &[
    // 1: initial schema
    r#"
    CREATE TABLE manga (
        id                 INTEGER PRIMARY KEY,
        source_id          TEXT NOT NULL,
        key                TEXT NOT NULL,
        title              TEXT NOT NULL,
        cover_url          TEXT,
        url                TEXT,
        description        TEXT,
        authors            TEXT NOT NULL DEFAULT '[]',
        artists            TEXT NOT NULL DEFAULT '[]',
        genres             TEXT NOT NULL DEFAULT '[]',
        status             TEXT NOT NULL DEFAULT 'unknown',
        in_library         INTEGER NOT NULL DEFAULT 0,
        added_at           INTEGER,
        details_fetched_at INTEGER,
        UNIQUE (source_id, key)
    );
    CREATE INDEX manga_library ON manga (in_library);

    CREATE TABLE chapters (
        id           INTEGER PRIMARY KEY,
        manga_id     INTEGER NOT NULL REFERENCES manga (id) ON DELETE CASCADE,
        key          TEXT NOT NULL,
        title        TEXT NOT NULL,
        number       REAL,
        uploaded_at  INTEGER,
        url          TEXT,
        source_order INTEGER NOT NULL DEFAULT 0,
        read         INTEGER NOT NULL DEFAULT 0,
        bookmarked   INTEGER NOT NULL DEFAULT 0,
        last_page    INTEGER NOT NULL DEFAULT 0,
        last_read_at INTEGER,
        fetched_at   INTEGER NOT NULL,
        UNIQUE (manga_id, key)
    );
    CREATE INDEX chapters_manga ON chapters (manga_id);

    CREATE TABLE tracks (
        manga_id       INTEGER NOT NULL REFERENCES manga (id) ON DELETE CASCADE,
        service        TEXT NOT NULL,
        remote_id      INTEGER NOT NULL,
        title          TEXT NOT NULL,
        status         TEXT NOT NULL,
        score          INTEGER NOT NULL DEFAULT 0,
        chapters_read  INTEGER NOT NULL DEFAULT 0,
        total_chapters INTEGER,
        PRIMARY KEY (manga_id, service)
    );

    CREATE TABLE plugin_repos (
        url      TEXT PRIMARY KEY,
        name     TEXT NOT NULL,
        added_at INTEGER NOT NULL
    );

    CREATE TABLE plugins (
        id              TEXT PRIMARY KEY,
        name            TEXT NOT NULL,
        version         TEXT NOT NULL,
        lang            TEXT NOT NULL,
        nsfw            INTEGER NOT NULL,
        base_url        TEXT NOT NULL,
        supports_latest INTEGER NOT NULL,
        icon_url        TEXT,
        repo_url        TEXT NOT NULL,
        sha256          TEXT NOT NULL,
        installed_at    INTEGER NOT NULL
    );

    CREATE TABLE kv (
        key   TEXT PRIMARY KEY,
        value TEXT NOT NULL
    );

    CREATE TABLE cookies (
        url    TEXT PRIMARY KEY,
        header TEXT NOT NULL
    );
    "#,
    // 2: page counts, offline downloads, themes
    r#"
    ALTER TABLE chapters ADD COLUMN page_count INTEGER NOT NULL DEFAULT 0;
    ALTER TABLE chapters ADD COLUMN downloaded INTEGER NOT NULL DEFAULT 0;

    CREATE TABLE theme_repos (
        url      TEXT PRIMARY KEY,
        name     TEXT NOT NULL,
        added_at INTEGER NOT NULL
    );

    CREATE TABLE themes (
        id           TEXT PRIMARY KEY,
        name         TEXT NOT NULL,
        author       TEXT NOT NULL,
        version      TEXT NOT NULL,
        repo_url     TEXT NOT NULL,
        json         TEXT NOT NULL,
        installed_at INTEGER NOT NULL
    );
    "#,
    // 3: template plugins installed for one site (JSON SiteConfig)
    r#"
    ALTER TABLE plugins ADD COLUMN site TEXT;
    "#,
    // 4: chapters found by an update, shown as "new" until read
    r#"
    ALTER TABLE chapters ADD COLUMN is_new INTEGER NOT NULL DEFAULT 0;
    "#,
    // 5: library categories
    r#"
    CREATE TABLE categories (
        id       INTEGER PRIMARY KEY,
        name     TEXT NOT NULL UNIQUE COLLATE NOCASE,
        position INTEGER NOT NULL
    );

    CREATE TABLE manga_categories (
        manga_id    INTEGER NOT NULL REFERENCES manga (id) ON DELETE CASCADE,
        category_id INTEGER NOT NULL REFERENCES categories (id) ON DELETE CASCADE,
        PRIMARY KEY (manga_id, category_id)
    );
    CREATE INDEX manga_categories_category ON manga_categories (category_id);

    INSERT INTO categories (name, position) VALUES ('Reading', 0), ('Plan to read', 1), ('Completed', 2);
    "#,
    // 6: reading stats. Kept apart from `chapters`, which a source update can
    // prune and "clear history" resets.
    r#"
    CREATE TABLE reading_sessions (
        id         INTEGER PRIMARY KEY,
        manga_id   INTEGER NOT NULL REFERENCES manga (id) ON DELETE CASCADE,
        started_at INTEGER NOT NULL,
        seconds    INTEGER NOT NULL,
        pages      INTEGER NOT NULL DEFAULT 0
    );
    CREATE INDEX reading_sessions_time ON reading_sessions (started_at);

    CREATE TABLE chapter_reads (
        manga_id    INTEGER NOT NULL REFERENCES manga (id) ON DELETE CASCADE,
        chapter_key TEXT NOT NULL,
        read_at     INTEGER NOT NULL,
        PRIMARY KEY (manga_id, chapter_key)
    );
    CREATE INDEX chapter_reads_time ON chapter_reads (read_at);

    -- Chapters already finished in the reader (it saves their page count);
    -- ones only marked read from a list are left out.
    INSERT OR IGNORE INTO chapter_reads (manga_id, chapter_key, read_at)
    SELECT manga_id, key, last_read_at FROM chapters
    WHERE read = 1 AND page_count > 0 AND last_read_at IS NOT NULL;
    "#,
    // 7: bookmarks on single pages, with an optional note
    r#"
    CREATE TABLE page_bookmarks (
        id         INTEGER PRIMARY KEY,
        chapter_id INTEGER NOT NULL REFERENCES chapters (id) ON DELETE CASCADE,
        page       INTEGER NOT NULL,
        note       TEXT NOT NULL DEFAULT '',
        created_at INTEGER NOT NULL,
        UNIQUE (chapter_id, page)
    );
    "#,
    // 8: device sync. When each thing last changed, in milliseconds, so two devices can
    // tell which one is newer. Triggers keep these up to date, whichever query makes the
    // change; the sync itself sets them to the other device's times.
    r#"
    ALTER TABLE chapters ADD COLUMN progress_at INTEGER NOT NULL DEFAULT 0;
    ALTER TABLE chapters ADD COLUMN reset_at INTEGER NOT NULL DEFAULT 0;
    ALTER TABLE chapters ADD COLUMN bookmark_at INTEGER NOT NULL DEFAULT 0;
    ALTER TABLE chapters ADD COLUMN history_cleared_at INTEGER NOT NULL DEFAULT 0;
    ALTER TABLE page_bookmarks ADD COLUMN updated_at INTEGER NOT NULL DEFAULT 0;
    UPDATE chapters SET progress_at = last_read_at * 1000 WHERE last_read_at > 0;
    UPDATE page_bookmarks SET updated_at = created_at * 1000;

    -- Kept apart from `manga`, so a removal is remembered after the series is cleaned up.
    CREATE TABLE sync_library (
        source_id     TEXT NOT NULL,
        key           TEXT NOT NULL,
        library_at    INTEGER NOT NULL DEFAULT 0,
        categories_at INTEGER NOT NULL DEFAULT 0,
        PRIMARY KEY (source_id, key)
    ) WITHOUT ROWID;
    INSERT INTO sync_library (source_id, key, library_at)
    SELECT source_id, key, COALESCE(added_at, 0) * 1000 FROM manga WHERE in_library = 1;

    CREATE TABLE page_bookmark_deletions (
        chapter_id INTEGER NOT NULL REFERENCES chapters (id) ON DELETE CASCADE,
        page       INTEGER NOT NULL,
        deleted_at INTEGER NOT NULL,
        PRIMARY KEY (chapter_id, page)
    ) WITHOUT ROWID;

    CREATE TRIGGER sync_chapter_insert AFTER INSERT ON chapters
    WHEN NEW.progress_at = 0 AND (NEW.read OR NEW.last_page > 0)
    BEGIN
        UPDATE chapters SET progress_at = COALESCE(NEW.last_read_at * 1000, 1) WHERE id = NEW.id;
    END;
    CREATE TRIGGER sync_chapter_progress AFTER UPDATE OF read, last_page ON chapters
    WHEN (NEW.read <> OLD.read OR NEW.last_page <> OLD.last_page) AND NEW.progress_at = OLD.progress_at
    BEGIN
        UPDATE chapters SET progress_at = CAST(unixepoch('subsec') * 1000 AS INTEGER) WHERE id = NEW.id;
    END;
    CREATE TRIGGER sync_chapter_bookmark AFTER UPDATE OF bookmarked ON chapters
    WHEN NEW.bookmarked <> OLD.bookmarked AND NEW.bookmark_at = OLD.bookmark_at
    BEGIN
        UPDATE chapters SET bookmark_at = CAST(unixepoch('subsec') * 1000 AS INTEGER) WHERE id = NEW.id;
    END;
    CREATE TRIGGER sync_chapter_history AFTER UPDATE OF last_read_at ON chapters
    WHEN OLD.last_read_at > 0 AND NEW.last_read_at IS NULL AND NEW.history_cleared_at = OLD.history_cleared_at
    BEGIN
        UPDATE chapters SET history_cleared_at = CAST(unixepoch('subsec') * 1000 AS INTEGER) WHERE id = NEW.id;
    END;

    CREATE TRIGGER sync_page_bookmark_insert AFTER INSERT ON page_bookmarks WHEN NEW.updated_at = 0
    BEGIN
        UPDATE page_bookmarks SET updated_at = CAST(unixepoch('subsec') * 1000 AS INTEGER) WHERE id = NEW.id;
    END;
    CREATE TRIGGER sync_page_bookmark_note AFTER UPDATE OF note ON page_bookmarks
    WHEN NEW.note <> OLD.note AND NEW.updated_at = OLD.updated_at
    BEGIN
        UPDATE page_bookmarks SET updated_at = CAST(unixepoch('subsec') * 1000 AS INTEGER) WHERE id = NEW.id;
    END;
    -- Not when the whole chapter goes: its row is already gone by then.
    CREATE TRIGGER sync_page_bookmark_delete AFTER DELETE ON page_bookmarks
    WHEN EXISTS (SELECT 1 FROM chapters WHERE id = OLD.chapter_id)
    BEGIN
        DELETE FROM page_bookmark_deletions WHERE chapter_id = OLD.chapter_id AND page = OLD.page;
        INSERT INTO page_bookmark_deletions (chapter_id, page, deleted_at)
        VALUES (OLD.chapter_id, OLD.page, CAST(unixepoch('subsec') * 1000 AS INTEGER));
    END;

    CREATE TRIGGER sync_manga_insert AFTER INSERT ON manga WHEN NEW.in_library
    BEGIN
        INSERT INTO sync_library (source_id, key) SELECT NEW.source_id, NEW.key
        WHERE NOT EXISTS (SELECT 1 FROM sync_library WHERE source_id = NEW.source_id AND key = NEW.key);
        UPDATE sync_library SET library_at = CAST(unixepoch('subsec') * 1000 AS INTEGER)
        WHERE source_id = NEW.source_id AND key = NEW.key;
    END;
    CREATE TRIGGER sync_manga_library AFTER UPDATE OF in_library ON manga WHEN NEW.in_library <> OLD.in_library
    BEGIN
        INSERT INTO sync_library (source_id, key) SELECT NEW.source_id, NEW.key
        WHERE NOT EXISTS (SELECT 1 FROM sync_library WHERE source_id = NEW.source_id AND key = NEW.key);
        UPDATE sync_library SET library_at = CAST(unixepoch('subsec') * 1000 AS INTEGER)
        WHERE source_id = NEW.source_id AND key = NEW.key;
    END;
    CREATE TRIGGER sync_category_insert AFTER INSERT ON manga_categories
    BEGIN
        INSERT INTO sync_library (source_id, key) SELECT source_id, key FROM manga m WHERE m.id = NEW.manga_id
        AND NOT EXISTS (SELECT 1 FROM sync_library s WHERE s.source_id = m.source_id AND s.key = m.key);
        UPDATE sync_library SET categories_at = CAST(unixepoch('subsec') * 1000 AS INTEGER)
        WHERE (source_id, key) = (SELECT source_id, key FROM manga WHERE id = NEW.manga_id);
    END;
    CREATE TRIGGER sync_category_delete AFTER DELETE ON manga_categories
    BEGIN
        UPDATE sync_library SET categories_at = CAST(unixepoch('subsec') * 1000 AS INTEGER)
        WHERE (source_id, key) = (SELECT source_id, key FROM manga WHERE id = OLD.manga_id);
    END;
    "#,
];

pub fn run(conn: &mut Connection) -> Result<()> {
    let current: usize = conn.pragma_query_value(None, "user_version", |r| r.get::<_, i64>(0))? as usize;
    for (i, sql) in MIGRATIONS.iter().enumerate().skip(current) {
        let tx = conn.transaction()?;
        tx.execute_batch(sql)?;
        tx.pragma_update(None, "user_version", (i + 1) as i64)?;
        tx.commit()?;
        log::info!("database migrated to version {}", i + 1);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    #[test]
    fn migrations_are_idempotent() {
        let mut conn = rusqlite::Connection::open_in_memory().unwrap();
        super::run(&mut conn).unwrap();
        super::run(&mut conn).unwrap();
        let v: i64 = conn.pragma_query_value(None, "user_version", |r| r.get(0)).unwrap();
        assert_eq!(v as usize, super::MIGRATIONS.len());
    }
}
