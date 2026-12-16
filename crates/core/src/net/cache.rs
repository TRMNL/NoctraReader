//! Content-addressed disk cache for downloaded images.

use sha2::{Digest, Sha256};
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};

pub struct DiskCache {
    dir: PathBuf,
}

impl DiskCache {
    pub fn new(dir: impl Into<PathBuf>) -> std::io::Result<Self> {
        let dir = dir.into();
        fs::create_dir_all(&dir)?;
        Ok(Self { dir })
    }

    fn path_for(&self, key: &str) -> PathBuf {
        self.dir.join(hex_sha256(key.as_bytes()))
    }

    pub fn get(&self, key: &str) -> Option<Vec<u8>> {
        fs::read(self.path_for(key)).ok()
    }

    /// Best effort: a failed cache write is never an error for the caller.
    pub fn put(&self, key: &str, bytes: &[u8]) {
        let path = self.path_for(key);
        let tmp = path.with_extension("tmp");
        let written = fs::File::create(&tmp).and_then(|mut f| f.write_all(bytes)).and_then(|_| fs::rename(&tmp, &path));
        if let Err(e) = written {
            log::warn!("image cache write failed: {e}");
            let _ = fs::remove_file(&tmp);
        }
    }

    /// Total size in bytes.
    pub fn size(&self) -> u64 {
        entries(&self.dir).iter().map(|(_, len, _)| len).sum()
    }

    /// Deletes the oldest files until the cache is at most `max_bytes`.
    pub fn trim(&self, max_bytes: u64) {
        let mut files = entries(&self.dir);
        let mut total: u64 = files.iter().map(|(_, len, _)| len).sum();
        files.sort_by_key(|(_, _, modified)| *modified);
        for (path, len, _) in files {
            if total <= max_bytes {
                break;
            }
            if fs::remove_file(&path).is_ok() {
                total -= len;
            }
        }
    }

    pub fn clear(&self) {
        self.trim(0);
    }
}

fn entries(dir: &Path) -> Vec<(PathBuf, u64, std::time::SystemTime)> {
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

    #[test]
    fn put_get_trim() {
        let dir = tempfile::tempdir().unwrap();
        let cache = DiskCache::new(dir.path()).unwrap();
        assert!(cache.get("a").is_none());
        cache.put("a", &[1; 100]);
        cache.put("b", &[2; 100]);
        assert_eq!(cache.get("a").unwrap().len(), 100);
        assert_eq!(cache.size(), 200);
        cache.trim(150);
        assert_eq!(cache.size(), 100);
        cache.clear();
        assert_eq!(cache.size(), 0);
    }

    #[test]
    fn sha_is_hex() {
        assert_eq!(hex_sha256(b"abc"), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
}
