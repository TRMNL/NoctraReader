//! RAR archives (`.cbr`), read with the pure-Rust `rars` decoder.
//!
//! Members of an ordinary archive are decoded one at a time, as the reader asks
//! for them. A *solid* archive compresses its files as one stream, so reading
//! page 30 means decoding pages 1 to 29 first. For those, one background pass
//! unpacks every page into a scratch folder in the cache, and each page is
//! served from there as soon as the pass reaches it.

use crate::error::{CoreError, Result};
use rars::{Archive, ArchiveReadOptions, ArchiveReader};
use std::collections::{HashMap, HashSet};
use std::fs::File;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex};

/// Tells scratch folders of different archives apart within one run.
static NEXT_SCRATCH: AtomicU64 = AtomicU64::new(0);

pub(super) struct RarBook {
    name: String,
    archive: Archive,
    /// Member name → archive-order index, for members that hold data.
    members: HashMap<String, usize>,
    solid: bool,
    /// Where a solid archive is unpacked; `None` reads members one by one.
    scratch: Option<PathBuf>,
    unpack: Mutex<Option<Arc<Unpack>>>,
}

impl RarBook {
    /// Reads the archive's index. `name` is the file name, for messages.
    pub(super) fn open(file: File, name: &str, scratch: Option<PathBuf>) -> Result<Self> {
        let unreadable = |e: rars::Error| CoreError::Source { reason: format!("{name} isn't a readable archive: {e}") };
        let archive = ArchiveReader::read_reader(file).map_err(unreadable)?;
        if archive.has_encrypted_headers() {
            return Err(CoreError::Source { reason: format!("{name} is password protected") });
        }
        if archive.is_volume() && archive.has_next_volume() == Some(true) {
            return Err(CoreError::Source {
                reason: format!("{name} is split into parts; join the parts into one file first"),
            });
        }
        let members = archive
            .members()
            .enumerate()
            .filter(|(_, m)| !m.meta.is_directory && m.meta.has_payload())
            .map(|(i, m)| (m.meta.name_lossy().replace('\\', "/"), i))
            .collect();
        let solid = archive.has_solid_flag() || archive.members().any(|m| m.is_solid());
        Ok(Self { name: name.to_owned(), archive, members, solid, scratch, unpack: Mutex::new(None) })
    }

    /// The names of every file in the archive.
    pub(super) fn names(&self) -> impl Iterator<Item = &str> {
        self.members.keys().map(String::as_str)
    }

    /// The bytes of one member. `pages` are the members a reader will ask for,
    /// so a solid archive can unpack them all in one pass.
    pub(super) fn read(&self, entry: &str, pages: &[String]) -> Result<Vec<u8>> {
        let index =
            *self.members.get(entry).ok_or_else(|| CoreError::not_found(format!("{entry} in {}", self.name)))?;
        if let (true, Some(scratch)) = (self.solid, &self.scratch) {
            let unpack = {
                let mut slot = self.unpack.lock().unwrap_or_else(|p| p.into_inner());
                slot.get_or_insert_with(|| {
                    let mut wanted: Vec<usize> = pages.iter().filter_map(|p| self.members.get(p).copied()).collect();
                    wanted.push(index);
                    Unpack::start(self.archive.clone(), wanted, scratch)
                })
                .clone()
            };
            if let Some(bytes) = unpack.wait_for(index)? {
                return Ok(bytes);
            }
            // Not part of the pass (the page list changed): decode it on its own below.
        }
        self.archive
            .read_member_at(index, None)
            .map_err(|e| self.error(entry, e))?
            .ok_or_else(|| CoreError::not_found(format!("{entry} in {}", self.name)))
    }

    fn error(&self, entry: &str, e: rars::Error) -> CoreError {
        let reason = match e.kind() {
            rars::ErrorKind::PasswordRequired | rars::ErrorKind::BadPassword => {
                format!("{} is password protected", self.name)
            }
            _ => format!("couldn't unpack {entry} from {}: {e}", self.name),
        };
        CoreError::Source { reason }
    }
}

impl Drop for RarBook {
    fn drop(&mut self) {
        if let Some(unpack) = self.unpack.get_mut().unwrap_or_else(|p| p.into_inner()).take() {
            unpack.cancel.store(true, Ordering::Relaxed);
        }
    }
}

/// One background pass over a solid archive.
struct Unpack {
    dir: PathBuf,
    cancel: AtomicBool,
    state: Mutex<Progress>,
    changed: Condvar,
}

#[derive(Default)]
struct Progress {
    done: HashSet<usize>,
    wanted: HashSet<usize>,
    finished: bool,
    error: Option<String>,
}

impl Unpack {
    fn start(archive: Archive, mut wanted: Vec<usize>, scratch: &std::path::Path) -> Arc<Self> {
        wanted.sort_unstable();
        wanted.dedup();
        let dir = scratch.join(format!("rar-{}-{}", std::process::id(), NEXT_SCRATCH.fetch_add(1, Ordering::Relaxed)));
        let unpack = Arc::new(Self {
            dir,
            cancel: AtomicBool::new(false),
            state: Mutex::new(Progress { wanted: wanted.iter().copied().collect(), ..Default::default() }),
            changed: Condvar::new(),
        });
        let worker = unpack.clone();
        let spawned = std::thread::Builder::new().name("noctra-unrar".into()).spawn(move || {
            let error = worker.run(&archive, &wanted).err().map(|e| e.to_string());
            let mut state = worker.state.lock().unwrap_or_else(|p| p.into_inner());
            state.finished = true;
            state.error = error;
            drop(state);
            worker.changed.notify_all();
        });
        if let Err(e) = spawned {
            let mut state = unpack.state.lock().unwrap_or_else(|p| p.into_inner());
            state.finished = true;
            state.error = Some(e.to_string());
        }
        unpack
    }

    fn run(&self, archive: &Archive, wanted: &[usize]) -> Result<()> {
        std::fs::create_dir_all(&self.dir)?;
        let members = archive
            .read_members_iter(wanted, ArchiveReadOptions::new())
            .map_err(|e| CoreError::Source { reason: e.to_string() })?;
        for item in members {
            if self.cancel.load(Ordering::Relaxed) {
                break;
            }
            match item {
                Ok((index, bytes)) => {
                    let path = self.dir.join(index.to_string());
                    let partial = self.dir.join(format!("{index}.part"));
                    std::fs::write(&partial, &bytes)?;
                    std::fs::rename(&partial, &path)?;
                    self.state.lock().unwrap_or_else(|p| p.into_inner()).done.insert(index);
                    self.changed.notify_all();
                }
                // A damaged page: the rest can still be read.
                Err(e) => log::warn!("skipping a damaged member of a RAR archive: {e}"),
            }
        }
        Ok(())
    }

    /// Waits until the pass has unpacked `index`. `None` when the pass doesn't include it.
    fn wait_for(&self, index: usize) -> Result<Option<Vec<u8>>> {
        let mut state = self.state.lock().unwrap_or_else(|p| p.into_inner());
        if !state.wanted.contains(&index) {
            return Ok(None);
        }
        while !state.done.contains(&index) && !state.finished {
            state = self.changed.wait(state).unwrap_or_else(|p| p.into_inner());
        }
        if !state.done.contains(&index) {
            let reason = state.error.clone().unwrap_or_else(|| "this page is damaged".into());
            return Err(CoreError::Source { reason: format!("couldn't unpack the page: {reason}") });
        }
        drop(state);
        Ok(Some(std::fs::read(self.dir.join(index.to_string()))?))
    }
}

impl Drop for Unpack {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.dir);
    }
}
