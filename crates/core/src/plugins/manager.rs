//! Installing, updating, removing and loading plugins.

use super::repository::{self, normalize_repo_url, resolve};
use super::runtime::{LoadedPlugin, PluginRuntime};
use crate::db::{Database, InstalledPlugin};
use crate::error::{CoreError, Result};
use crate::model::{PluginCatalog, PluginListing, PluginRepo, RepoError, SourceItem};
use crate::net::Http;
use noctra_plugin_api::{ABI_VERSION, RepoIndex, Request};
use serde::de::DeserializeOwned;
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, RwLock};

pub struct PluginManager {
    db: Arc<Database>,
    http: Arc<Http>,
    runtime: PluginRuntime,
    dir: PathBuf,
    loaded: RwLock<HashMap<String, Arc<LoadedPlugin>>>,
}

impl PluginManager {
    pub fn new(db: Arc<Database>, http: Arc<Http>, runtime: PluginRuntime, dir: PathBuf) -> Result<Self> {
        std::fs::create_dir_all(&dir)?;
        Ok(Self { db, http, runtime, dir, loaded: RwLock::new(HashMap::new()) })
    }

    // ---- repositories ----

    pub fn repos(&self) -> Result<Vec<PluginRepo>> {
        self.db.repos()
    }

    /// Validates and adds a repository. Returns its display name.
    pub async fn add_repo(&self, input: &str) -> Result<PluginRepo> {
        let url = normalize_repo_url(input)?;
        let index = repository::fetch_index(&self.http, &url).await?;
        self.db.upsert_repo(&url, &index.name)?;
        Ok(PluginRepo { url, name: index.name })
    }

    pub fn remove_repo(&self, url: &str) -> Result<()> {
        self.db.remove_repo(url)
    }

    /// Every plugin offered by every repository, merged with local install state.
    pub async fn catalog(&self) -> Result<PluginCatalog> {
        let repos = self.db.repos()?;
        let installed: HashMap<String, InstalledPlugin> =
            self.db.installed_plugins()?.into_iter().map(|p| (p.id.clone(), p)).collect();

        let mut tasks = tokio::task::JoinSet::new();
        for repo in repos {
            let http = self.http.clone();
            tasks.spawn(async move {
                let result = repository::fetch_index(&http, &repo.url).await;
                (repo, result)
            });
        }

        let mut catalog = PluginCatalog { plugins: Vec::new(), errors: Vec::new() };
        while let Some(joined) = tasks.join_next().await {
            let (repo, result) = joined?;
            match result {
                Ok(index) => catalog.plugins.extend(listings(&repo, &index, &installed)),
                Err(e) => catalog.errors.push(RepoError { repo_url: repo.url, message: e.to_string() }),
            }
        }
        catalog.plugins.sort_by_key(|p| p.name.to_lowercase());
        Ok(catalog)
    }

    // ---- install / uninstall ----

    /// Downloads, verifies, validates and installs (or updates) a plugin.
    pub async fn install(&self, repo_url: &str, plugin_id: &str) -> Result<SourceItem> {
        let index = repository::fetch_index(&self.http, repo_url).await?;
        let entry = index
            .plugins
            .iter()
            .find(|p| p.id == plugin_id)
            .ok_or_else(|| CoreError::not_found(format!("plugin {plugin_id} in {repo_url}")))?;
        if entry.abi != ABI_VERSION {
            return Err(CoreError::plugin(format!(
                "{} needs plugin ABI {}, this app supports {ABI_VERSION}",
                entry.name, entry.abi
            )));
        }
        let wasm = repository::download_plugin(&self.http, repo_url, entry).await?;

        let runtime = self.runtime.clone();
        let bytes = wasm.clone();
        let loaded = tokio::task::spawn_blocking(move || runtime.load(&bytes)).await??;
        if loaded.info.id != entry.id {
            return Err(CoreError::plugin(format!(
                "repository lists '{}' but the file contains '{}'",
                entry.id, loaded.info.id
            )));
        }

        let path = self.path_for(&entry.id);
        let tmp = path.with_extension("tmp");
        std::fs::write(&tmp, &wasm)?;
        std::fs::rename(&tmp, &path)?;

        let record = InstalledPlugin {
            id: entry.id.clone(),
            name: loaded.info.name.clone(),
            version: loaded.info.version.clone(),
            lang: loaded.info.lang.clone(),
            nsfw: loaded.info.nsfw,
            base_url: loaded.info.base_url.clone(),
            supports_latest: loaded.info.supports_latest,
            icon_url: entry.icon.as_ref().map(|i| resolve(repo_url, i)),
            repo_url: repo_url.to_owned(),
            sha256: entry.sha256.clone(),
        };
        self.db.save_plugin(&record)?;
        self.loaded.write().unwrap_or_else(|p| p.into_inner()).insert(entry.id.clone(), Arc::new(loaded));
        log::info!("installed plugin {} {}", record.id, record.version);
        Ok(source_item(&record))
    }

    pub fn uninstall(&self, plugin_id: &str) -> Result<()> {
        self.db.delete_plugin(plugin_id)?;
        self.loaded.write().unwrap_or_else(|p| p.into_inner()).remove(plugin_id);
        match std::fs::remove_file(self.path_for(plugin_id)) {
            Err(e) if e.kind() != std::io::ErrorKind::NotFound => Err(e.into()),
            _ => Ok(()),
        }
    }

    pub fn sources(&self) -> Result<Vec<SourceItem>> {
        Ok(self.db.installed_plugins()?.iter().map(source_item).collect())
    }

    // ---- calling ----

    /// Runs a request against an installed plugin on a blocking thread.
    pub async fn call<T>(&self, plugin_id: &str, request: Request) -> Result<T>
    where
        T: DeserializeOwned + Send + 'static,
    {
        let plugin = self.get(plugin_id).await?;
        let runtime = self.runtime.clone();
        let result = tokio::task::spawn_blocking(move || runtime.call::<T>(&plugin, &request)).await?;
        Ok(result?)
    }

    async fn get(&self, plugin_id: &str) -> Result<Arc<LoadedPlugin>> {
        if let Some(p) = self.loaded.read().unwrap_or_else(|p| p.into_inner()).get(plugin_id) {
            return Ok(p.clone());
        }
        if self.db.installed_plugin(plugin_id)?.is_none() {
            return Err(CoreError::not_found(format!("source {plugin_id} (is the plugin installed?)")));
        }
        let wasm = std::fs::read(self.path_for(plugin_id))?;
        let runtime = self.runtime.clone();
        let loaded = Arc::new(tokio::task::spawn_blocking(move || runtime.load(&wasm)).await??);
        self.loaded.write().unwrap_or_else(|p| p.into_inner()).insert(plugin_id.to_owned(), loaded.clone());
        Ok(loaded)
    }

    fn path_for(&self, plugin_id: &str) -> PathBuf {
        // Ids come from repositories: keep them from escaping the plugin directory.
        let safe: String = plugin_id.chars().filter(|c| c.is_ascii_alphanumeric() || matches!(c, '-' | '_')).collect();
        self.dir.join(format!("{safe}.wasm"))
    }
}

fn source_item(p: &InstalledPlugin) -> SourceItem {
    SourceItem {
        id: p.id.clone(),
        name: p.name.clone(),
        lang: p.lang.clone(),
        version: p.version.clone(),
        base_url: p.base_url.clone(),
        icon_url: p.icon_url.clone(),
        nsfw: p.nsfw,
        supports_latest: p.supports_latest,
    }
}

fn listings<'a>(
    repo: &'a PluginRepo,
    index: &'a RepoIndex,
    installed: &'a HashMap<String, InstalledPlugin>,
) -> impl Iterator<Item = PluginListing> + 'a {
    index.plugins.iter().map(move |p| {
        let local = installed.get(&p.id);
        PluginListing {
            id: p.id.clone(),
            name: p.name.clone(),
            version: p.version.clone(),
            lang: p.lang.clone(),
            nsfw: p.nsfw,
            description: p.description.clone(),
            icon_url: p.icon.as_ref().map(|i| resolve(&repo.url, i)),
            repo_url: repo.url.clone(),
            repo_name: index.name.clone(),
            installed_version: local.map(|l| l.version.clone()),
            has_update: local.is_some_and(|l| is_newer(&p.version, &l.version)),
            compatible: p.abi == ABI_VERSION,
        }
    })
}

/// `candidate > current`, by semver when both parse, else by plain inequality.
pub(crate) fn is_newer(candidate: &str, current: &str) -> bool {
    let parse = |v: &str| semver::Version::parse(v.trim().trim_start_matches('v')).ok();
    match (parse(candidate), parse(current)) {
        (Some(a), Some(b)) => a > b,
        _ => candidate.trim() != current.trim(),
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn version_comparison() {
        assert!(super::is_newer("1.10.0", "1.9.3"));
        assert!(super::is_newer("v2.0.0", "1.0.0"));
        assert!(!super::is_newer("1.0.0", "1.0.0"));
        assert!(!super::is_newer("1.0.0-beta", "1.0.0"));
    }
}
