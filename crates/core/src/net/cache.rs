//! Content-addressed disk cache for downloaded images.
//!
//! Files are kept in least-recently-used order: reading a file bumps its
//! modification time, and trimming removes the oldest first. The cache keeps
//! itself under its size limit as it grows, and can also drop files that
//! haven't been used for a while.

use sha2::{Digest, Sha256};
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, SystemTime};

/// No size limit.
pub const UNLIMITED: u64 = 0;

pub struct DiskCache {
    dir: PathBuf,
    /// Size limit in bytes, or [`UNLIMITED`].
    max_bytes: AtomicU64,
    /// Bytes written since the last trim; a trim runs when this passes a tenth of the limit.
    written: AtomicU64,
    /// One trim at a time.
    trimming: Mutex<()>,
}

/// How much the cache holds.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct CacheStats {
    pub files: u64,
    pub bytes: u64,
}

impl DiskCache {
    pub fn new(dir: impl Into<PathBuf>) -> std::io::Result<Self> {
        let dir = dir.into();
        fs::create_dir_all(&dir)?;
        Ok(Self { dir, max_bytes: AtomicU64::new(UNLIMITED), written: AtomicU64::new(0), trimming: Mutex::new(()) })
    }

    fn path_for(&self, key: &str) -> PathBuf {
        self.dir.join(hex_sha256(key.as_bytes()))
    }

    pub fn get(&self, key: &str) -> Option<Vec<u8>> {
        let path = self.path_for(key);
        let bytes = fs::read(&path).ok()?;
        // Mark it as just used, so trimming keeps it over files nobody looks at.
        if let Ok(file) = fs::File::options().write(true).open(&path) {
            let _ = file.set_modified(SystemTime::now());
        }
        Some(bytes)
    }

    /// Best effort: a failed cache write is never an error for the caller.
    pub fn put(&self, key: &str, bytes: &[u8]) {
        let path = self.path_for(key);
        let tmp = path.with_extension("tmp");
        let written = fs::File::create(&tmp).and_then(|mut f| f.write_all(bytes)).and_then(|_| fs::rename(&tmp, &path));
        if let Err(e) = written {
            log::warn!("image cache write failed: {e}");
            let _ = fs::remove_file(&tmp);
            return;
        }
        let max = self.max_bytes();
        if max != UNLIMITED {
            let since = self.written.fetch_add(bytes.len() as u64, Ordering::Relaxed) + bytes.len() as u64;
            if since >= (max / 10).max(1) {
                self.written.store(0, Ordering::Relaxed);
                self.trim(max);
            }
        }
    }

    /// The size limit in bytes, or [`UNLIMITED`].
    pub fn max_bytes(&self) -> u64 {
        self.max_bytes.load(Ordering::Relaxed)
    }

    /// Sets the size limit ([`UNLIMITED`] for none) and trims to it at once.
    pub fn set_max_bytes(&self, max_bytes: u64) {
        self.max_bytes.store(max_bytes, Ordering::Relaxed);
        if max_bytes != UNLIMITED {
            self.trim(max_bytes);
        }
    }

    /// Total size in bytes.
    pub fn size(&self) -> u64 {
        self.stats().bytes
    }

    pub fn stats(&self) -> CacheStats {
        let files = entries(&self.dir);
        CacheStats { files: files.len() as u64, bytes: files.iter().map(|(_, len, _)| len).sum() }
    }

    /// Deletes the least recently used files until the cache is at most `max_bytes`.
    pub fn trim(&self, max_bytes: u64) {
        let _turn = self.trimming.lock().unwrap_or_else(|e| e.into_inner());
        let mut files = entries(&self.dir);
        let mut total: u64 = files.iter().map(|(_, len, _)| len).sum();
        files.sort_by_key(|(_, _, used)| *used);
        for (path, len, _) in files {
            if total <= max_bytes {
                break;
            }
            if fs::remove_file(&path).is_ok() {
                total -= len;
            }
        }
    }

    /// Deletes files not used for longer than `age`. Returns how many bytes were freed.
    pub fn remove_unused_for(&self, age: Duration) -> u64 {
        let Some(cutoff) = SystemTime::now().checked_sub(age) else { return 0 };
        let _turn = self.trimming.lock().unwrap_or_else(|e| e.into_inner());
        entries(&self.dir)
            .into_iter()
            .filter(|(_, _, used)| *used < cutoff)
            .filter(|(path, _, _)| fs::remove_file(path).is_ok())
            .map(|(_, len, _)| len)
            .sum()
    }

    pub fn clear(&self) {
        self.trim(0);
    }
}

fn entries(dir: &Path) -> Vec<(PathBuf, u64, SystemTime)> {
    let Ok(read) = fs::read_dir(dir) else { return Vec::new() };
    read.filter_map(|e| {
        let e = e.ok()?;
        let meta = e.metadata().ok()?;
        meta.is_file().then(|| (e.path(), meta.len(), meta.modified().unwrap_or(std::time::UNIX_EPOCH)))
    })
    .collect()
}

pub(crate) fn hex_sha256(bytes: &[u8]) -> String {
    Sha256::digest(bytes).iter().map(|b| format!("{b:02x}")).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn age(cache: &DiskCache, key: &str, secs_ago: u64) {
        let file = fs::File::options().write(true).open(cache.path_for(key)).unwrap();
        file.set_modified(SystemTime::now() - Duration::from_secs(secs_ago)).unwrap();
    }

    #[test]
    fn put_get_trim() {
        let dir = tempfile::tempdir().unwrap();
        let cache = DiskCache::new(dir.path()).unwrap();
        assert!(cache.get("a").is_none());
        cache.put("a", &[1; 100]);
        cache.put("b", &[2; 100]);
        assert_eq!(cache.get("a").unwrap().len(), 100);
        assert_eq!(cache.stats(), CacheStats { files: 2, bytes: 200 });
        cache.trim(150);
        assert_eq!(cache.size(), 100);
        cache.clear();
        assert_eq!(cache.size(), 0);
    }

    #[test]
    fn trim_keeps_recently_read_files() {
        let dir = tempfile::tempdir().unwrap();
        let cache = DiskCache::new(dir.path()).unwrap();
        cache.put("old", &[1; 100]);
        cache.put("new", &[2; 100]);
        age(&cache, "old", 3600);
        age(&cache, "new", 60);
        // Reading the older file makes it the most recently used one.
        cache.get("old").unwrap();
        cache.trim(100);
        assert!(cache.get("old").is_some());
        assert!(cache.get("new").is_none());
    }

    #[test]
    fn stays_under_its_limit_while_growing() {
        let dir = tempfile::tempdir().unwrap();
        let cache = DiskCache::new(dir.path()).unwrap();
        cache.set_max_bytes(1000);
        for i in 0..30 {
            cache.put(&i.to_string(), &[0; 100]);
        }
        assert!(cache.size() <= 1000, "{}", cache.size());
        cache.set_max_bytes(300);
        assert!(cache.size() <= 300);
        cache.set_max_bytes(UNLIMITED);
        for i in 0..30 {
            cache.put(&format!("u{i}"), &[0; 100]);
        }
        assert!(cache.size() >= 3000);
    }

    #[test]
    fn removes_files_unused_for_a_while() {
        let dir = tempfile::tempdir().unwrap();
        let cache = DiskCache::new(dir.path()).unwrap();
        cache.put("stale", &[1; 50]);
        cache.put("fresh", &[2; 70]);
        age(&cache, "stale", 3 * 86_400);
        assert_eq!(cache.remove_unused_for(Duration::from_secs(86_400)), 50);
        assert_eq!(cache.stats(), CacheStats { files: 1, bytes: 70 });
    }

    #[test]
    fn sha_is_hex() {
        assert_eq!(hex_sha256(b"abc"), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
}
