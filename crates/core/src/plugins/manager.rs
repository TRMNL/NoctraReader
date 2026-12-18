//! Installing, updating, removing and loading plugins.

use super::extensions::{self, ExtensionHost, ExtensionRecord};
use super::local::{LOCAL_SOURCE_ID, LocalSource};
use super::mihon::{self, EXT_SOURCE_PREFIX, EXTENSION_PREFIX, MihonExtension, MihonIndex, MihonSource};
use super::repository::{self, AnyIndex, resolve};
use super::runtime::{LoadedPlugin, PluginRuntime};
use crate::db::{Database, InstalledPlugin};
use crate::error::{CoreError, Result};
use crate::model::{PluginCatalog, PluginListing, PluginRepo, RepoError, SourceItem};
use crate::net::Http;
use noctra_plugin_api::{ABI_VERSION, CallResult, RepoIndex, RepoPluginEntry, Request, SiteConfig, TemplateSite};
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
    /// The built-in source for manga files on the device.
    pub local: Arc<LocalSource>,
    /// The app's runner for Mihon extensions; `None` until the app hands it over.
    extension_host: RwLock<Option<Arc<dyn ExtensionHost>>>,
}

impl PluginManager {
    pub fn new(db: Arc<Database>, http: Arc<Http>, runtime: PluginRuntime, dir: PathBuf) -> Result<Self> {
        std::fs::create_dir_all(&dir)?;
        Ok(Self {
            db,
            http,
            runtime,
            dir,
            loaded: RwLock::new(HashMap::new()),
            local: Arc::default(),
            extension_host: RwLock::new(None),
        })
    }

    pub fn set_extension_host(&self, host: Arc<dyn ExtensionHost>) {
        *self.extension_host.write().unwrap_or_else(|p| p.into_inner()) = Some(host);
    }

    fn extension_host(&self) -> Result<Arc<dyn ExtensionHost>> {
        self.extension_host
            .read()
            .unwrap_or_else(|p| p.into_inner())
            .clone()
            .ok_or_else(|| CoreError::plugin("Extensions can only run in the app"))
    }

    // ---- repositories ----

    pub fn repos(&self) -> Result<Vec<PluginRepo>> {
        self.db.repos()
    }

    /// Validates and adds a repository. Returns its display name.
    pub async fn add_repo(&self, input: &str) -> Result<PluginRepo> {
        let (url, index) = repository::locate(&self.http, input).await?;
        let name = index.name().to_owned();
        self.db.upsert_repo(&url, &name)?;
        Ok(PluginRepo { url, name })
    }

    pub fn remove_repo(&self, url: &str) -> Result<()> {
        self.db.remove_repo(url)
    }

    /// Every plugin offered by every repository, merged with local install state.
    /// Extension lists contribute one listing per site, readable or not.
    pub async fn catalog(&self) -> Result<PluginCatalog> {
        let repos = self.db.repos()?;
        let installed: HashMap<String, InstalledPlugin> =
            self.db.installed_plugins()?.into_iter().map(|p| (p.id.clone(), p)).collect();

        let mut tasks = tokio::task::JoinSet::new();
        for repo in repos {
            let http = self.http.clone();
            tasks.spawn(async move {
                let result = repository::fetch_any(&http, &repo.url).await;
                (repo, result)
            });
        }
        let mut fetched: Vec<(PluginRepo, AnyIndex)> = Vec::new();
        let mut catalog = PluginCatalog { plugins: Vec::new(), errors: Vec::new() };
        while let Some(joined) = tasks.join_next().await {
            let (repo, result) = joined?;
            match result {
                Ok(index) => fetched.push((repo, index)),
                Err(e) => catalog.errors.push(RepoError { repo_url: repo.url, message: e.to_string() }),
            }
        }
        // Keep the order repositories were added in, so the first one offering a template wins.
        let order: Vec<String> = self.db.repos()?.into_iter().map(|r| r.url).collect();
        fetched.sort_by_key(|(r, _)| order.iter().position(|u| *u == r.url).unwrap_or(usize::MAX));

        // Sites installed through a template plugin by earlier versions still need their
        // template, for updates.
        let has_template_sites = fetched.iter().any(|(_, i)| matches!(i, AnyIndex::Mihon(_)))
            && installed.keys().any(|id| id.starts_with(mihon::ID_PREFIX));
        let templates = if has_template_sites {
            let noctra: Vec<(String, RepoIndex)> = fetched
                .iter()
                .filter_map(|(r, i)| match i {
                    AnyIndex::Noctra(index) => Some((r.url.clone(), index.clone())),
                    AnyIndex::Mihon(_) => None,
                })
                .collect();
            Templates::gather(&self.http, noctra, &mut catalog.errors).await
        } else {
            Templates::default()
        };

        for (repo, index) in &fetched {
            match index {
                AnyIndex::Noctra(index) => catalog.plugins.extend(listings(repo, index, &installed)),
                AnyIndex::Mihon(index) => {
                    catalog.plugins.extend(extension_listings(repo, index, &installed));
                    catalog.plugins.extend(
                        site_listings(repo, index, &templates, &installed).filter(|p| p.installed_version.is_some()),
                    );
                }
            }
        }
        catalog.plugins.sort_by_key(|p| p.name.to_lowercase());
        Ok(catalog)
    }

    // ---- install / uninstall ----

    /// Downloads, verifies, validates and installs (or updates) a plugin, or a site
    /// from an extension list through the template plugin that reads it.
    pub async fn install(&self, repo_url: &str, plugin_id: &str) -> Result<SourceItem> {
        match repository::fetch_any(&self.http, repo_url).await? {
            AnyIndex::Noctra(index) => {
                let entry = index
                    .plugins
                    .iter()
                    .find(|p| p.id == plugin_id)
                    .ok_or_else(|| CoreError::not_found(format!("plugin {plugin_id} in {repo_url}")))?;
                let icon = entry.icon.as_ref().map(|i| resolve(repo_url, i));
                self.install_entry(repo_url, entry, repo_url, icon, None).await
            }
            AnyIndex::Mihon(index) => {
                if let Some(package) = plugin_id.strip_prefix(EXTENSION_PREFIX) {
                    return self.install_extension(repo_url, &index, package).await;
                }
                if let Some(source) = plugin_id.strip_prefix(EXT_SOURCE_PREFIX) {
                    // A source id, as backups keep them: install the extension that has it.
                    let package = index
                        .sources
                        .iter()
                        .find(|s| s.id == source)
                        .map(|s| s.package.clone())
                        .ok_or_else(|| CoreError::not_found(format!("source {plugin_id} in {repo_url}")))?;
                    let item = self.install_extension(repo_url, &index, &package).await?;
                    return Ok(self.sources()?.into_iter().find(|s| s.id == plugin_id).unwrap_or(item));
                }
                self.install_site(repo_url, &index, plugin_id).await
            }
        }
    }

    /// Installs a source by its id from whichever repository offers it, for restoring
    /// backups: a plugin by its own id, an extension's source by `ext-` and its Mihon id.
    /// `catalog` saves fetching every repository again when installing several.
    pub async fn install_by_id(&self, plugin_id: &str, catalog: Option<&PluginCatalog>) -> Result<SourceItem> {
        if let Some(offer) = catalog.and_then(|c| c.plugins.iter().find(|p| p.id == plugin_id)) {
            return self.install(&offer.repo_url, plugin_id).await;
        }
        let mut last = CoreError::not_found(format!("source {plugin_id} in any repository"));
        for repo in self.db.repos()? {
            match repository::fetch_any(&self.http, &repo.url).await {
                Ok(AnyIndex::Mihon(index)) => {
                    let offered = match plugin_id.strip_prefix(EXT_SOURCE_PREFIX) {
                        Some(id) => index.sources.iter().any(|s| s.id == id),
                        None => index.sources.iter().any(|s| mihon::source_id(&s.id) == plugin_id),
                    };
                    if offered {
                        match self.install(&repo.url, plugin_id).await {
                            Ok(item) => return Ok(item),
                            Err(e) => last = e,
                        }
                    }
                }
                Ok(AnyIndex::Noctra(_)) => {}
                Err(e) => last = e,
            }
        }
        Err(last)
    }

    /// Installs (or updates) a Mihon extension through the app, then records each of
    /// its sources as an installed source.
    async fn install_extension(&self, list_url: &str, index: &MihonIndex, package: &str) -> Result<SourceItem> {
        let ext = index
            .extensions
            .iter()
            .find(|e| e.package == package)
            .ok_or_else(|| CoreError::not_found(format!("extension {package} in {list_url}")))?;
        if !extensions::SUPPORTED_LIBS.contains(&ext.lib.as_str()) {
            return Err(CoreError::plugin(format!(
                "{} is built for extension version {}, and Noctra runs version {}",
                ext.name,
                ext.lib,
                extensions::SUPPORTED_LIBS.join(", ")
            )));
        }
        let signing_key = match &index.signing_key {
            Some(key) => key.clone(),
            None => repository::fetch_signing_key(&self.http, list_url).await?.ok_or_else(|| {
                CoreError::plugin(format!(
                    "{} doesn't say which key its extensions are signed with, so Noctra can't check them",
                    index.name
                ))
            })?,
        };
        let host = self.extension_host()?;
        let (pkg, apk, key) = (ext.package.clone(), ext.apk_url.clone(), signing_key);
        let result = tokio::task::spawn_blocking(move || host.install(pkg, apk, key)).await?;
        if let Some(error) = result.error {
            return Err(CoreError::plugin(error));
        }
        if result.sources.is_empty() {
            return Err(CoreError::plugin(format!("{} has no sources", ext.name)));
        }
        let ids: Vec<String> = result.sources.iter().map(|s| mihon::ext_source_id(&s.id)).collect();
        // Sources a new version no longer has.
        for old in self.db.installed_plugins()? {
            let ours = ExtensionRecord::parse(old.site.as_deref()).is_some_and(|r| r.extension == ext.package);
            if ours && !ids.contains(&old.id) {
                self.db.delete_plugin(&old.id)?;
            }
        }
        let site = serde_json::to_string(&ExtensionRecord { extension: ext.package.clone() })?;
        let mut first = None;
        for (source, id) in result.sources.iter().zip(ids) {
            let record = InstalledPlugin {
                id,
                name: source.name.clone(),
                version: result.version.clone(),
                lang: source.lang.clone(),
                nsfw: ext.nsfw,
                base_url: source.base_url.clone(),
                supports_latest: source.supports_latest,
                icon_url: ext.icon_url.clone(),
                repo_url: list_url.to_owned(),
                sha256: String::new(),
                site: Some(site.clone()),
            };
            self.db.save_plugin(&record)?;
            first.get_or_insert_with(|| source_item(&record));
        }
        log::info!("installed extension {} {}", ext.package, result.version);
        first.ok_or_else(|| CoreError::plugin("no sources"))
    }

    async fn install_site(&self, list_url: &str, index: &MihonIndex, plugin_id: &str) -> Result<SourceItem> {
        let source = index
            .sources
            .iter()
            .find(|s| mihon::source_id(&s.id) == plugin_id)
            .ok_or_else(|| CoreError::not_found(format!("source {plugin_id} in {list_url}")))?;
        let mut noctra = Vec::new();
        for repo in self.db.repos()? {
            if let Ok(AnyIndex::Noctra(index)) = repository::fetch_any(&self.http, &repo.url).await {
                noctra.push((repo.url, index));
            }
        }
        let templates = Templates::gather(&self.http, noctra, &mut Vec::new()).await;
        let Some((site, template_repo, entry)) = templates.find(&source.package) else {
            return Err(CoreError::plugin(format!(
                "Noctra can't read {} yet. You can still open {} in your browser.",
                source.name, source.home_url
            )));
        };
        let config = SiteConfig {
            id: plugin_id.to_owned(),
            name: source.name.clone(),
            base_url: source.home_url.trim_end_matches('/').to_owned(),
            lang: source.lang.clone(),
            nsfw: source.nsfw,
            options: site.options.clone(),
        };
        let (template_repo, entry) = (template_repo.to_owned(), entry.clone());
        self.install_entry(&template_repo, &entry, list_url, source.icon_url.clone(), Some(config)).await
    }

    /// Installs `entry` from the repository at `from`. `record_repo` is the repository the
    /// user installed it from: the same, or the extension list a templated site came from.
    async fn install_entry(
        &self,
        from: &str,
        entry: &RepoPluginEntry,
        record_repo: &str,
        icon_url: Option<String>,
        site: Option<SiteConfig>,
    ) -> Result<SourceItem> {
        if entry.abi != ABI_VERSION {
            return Err(CoreError::plugin(format!(
                "{} needs plugin ABI {}, this app supports {ABI_VERSION}",
                entry.name, entry.abi
            )));
        }
        let wasm = repository::download_plugin(&self.http, from, entry).await?;

        let runtime = self.runtime.clone();
        let (bytes, config) = (wasm.clone(), site.clone());
        let loaded = tokio::task::spawn_blocking(move || runtime.load_site(&bytes, config.as_ref())).await??;
        let id = match &site {
            Some(site) => site.id.clone(),
            None if loaded.info.id != entry.id => {
                return Err(CoreError::plugin(format!(
                    "repository lists '{}' but the file contains '{}'",
                    entry.id, loaded.info.id
                )));
            }
            None => entry.id.clone(),
        };

        let path = self.path_for(&id);
        let tmp = path.with_extension("tmp");
        std::fs::write(&tmp, &wasm)?;
        std::fs::rename(&tmp, &path)?;

        let record = InstalledPlugin {
            id: id.clone(),
            name: loaded.info.name.clone(),
            version: loaded.info.version.clone(),
            lang: loaded.info.lang.clone(),
            nsfw: loaded.info.nsfw,
            base_url: loaded.info.base_url.clone(),
            supports_latest: loaded.info.supports_latest,
            icon_url,
            repo_url: record_repo.to_owned(),
            sha256: entry.sha256.clone(),
            site: site.as_ref().map(serde_json::to_string).transpose()?,
        };
        self.db.save_plugin(&record)?;
        self.loaded.write().unwrap_or_else(|p| p.into_inner()).insert(id, Arc::new(loaded));
        log::info!("installed plugin {} {}", record.id, record.version);
        Ok(source_item(&record))
    }

    /// Removes a plugin or one source of an extension. `ext:` and a package name removes
    /// a whole extension; an extension goes once its last source is removed.
    pub fn uninstall(&self, plugin_id: &str) -> Result<()> {
        let package = match plugin_id.strip_prefix(EXTENSION_PREFIX) {
            Some(package) => Some(package.to_owned()),
            None => self
                .db
                .installed_plugin(plugin_id)?
                .and_then(|p| ExtensionRecord::parse(p.site.as_deref()))
                .map(|r| r.extension),
        };
        if let Some(package) = package {
            let rows = self.db.installed_plugins()?;
            let ours: Vec<&InstalledPlugin> = rows
                .iter()
                .filter(|p| ExtensionRecord::parse(p.site.as_deref()).is_some_and(|r| r.extension == package))
                .collect();
            let whole = plugin_id.starts_with(EXTENSION_PREFIX);
            for p in &ours {
                if whole || p.id == plugin_id {
                    self.db.delete_plugin(&p.id)?;
                }
            }
            if (whole || ours.iter().all(|p| p.id == plugin_id))
                && let Ok(host) = self.extension_host()
            {
                host.uninstall(package);
            }
            return Ok(());
        }
        self.db.delete_plugin(plugin_id)?;
        self.loaded.write().unwrap_or_else(|p| p.into_inner()).remove(plugin_id);
        match std::fs::remove_file(self.path_for(plugin_id)) {
            Err(e) if e.kind() != std::io::ErrorKind::NotFound => Err(e.into()),
            _ => Ok(()),
        }
    }

    /// Installed sources, with Local files first once a folder is chosen.
    /// Blocking: asks the app whether it has a local folder.
    pub fn sources(&self) -> Result<Vec<SourceItem>> {
        let local = self.local.source_item();
        Ok(local.into_iter().chain(self.db.installed_plugins()?.iter().map(source_item)).collect())
    }

    // ---- calling ----

    /// Runs a request against an installed plugin on a blocking thread.
    pub async fn call<T>(&self, plugin_id: &str, request: Request) -> Result<T>
    where
        T: DeserializeOwned + Send + 'static,
    {
        if plugin_id == LOCAL_SOURCE_ID {
            let local = self.local.clone();
            let value = tokio::task::spawn_blocking(move || local.handle(request)).await??;
            return Ok(serde_json::from_value(value)?);
        }
        if plugin_id.starts_with(EXT_SOURCE_PREFIX) {
            return self.call_extension(plugin_id, request).await;
        }
        let plugin = self.get(plugin_id).await?;
        let runtime = self.runtime.clone();
        let result = tokio::task::spawn_blocking(move || runtime.call::<T>(&plugin, &request)).await?;
        Ok(result?)
    }

    /// The extension package of an installed extension source.
    fn extension_of(&self, plugin_id: &str) -> Result<String> {
        self.db
            .installed_plugin(plugin_id)?
            .and_then(|p| ExtensionRecord::parse(p.site.as_deref()))
            .map(|r| r.extension)
            .ok_or_else(|| CoreError::not_found(format!("source {plugin_id} (is the extension installed?)")))
    }

    async fn call_extension<T>(&self, plugin_id: &str, request: Request) -> Result<T>
    where
        T: DeserializeOwned + Send + 'static,
    {
        let package = self.extension_of(plugin_id)?;
        let host = self.extension_host()?;
        let source = plugin_id.trim_start_matches(EXT_SOURCE_PREFIX).to_owned();
        let json = serde_json::to_string(&request)?;
        let output = tokio::task::spawn_blocking(move || host.call(package, source, json)).await?;
        let result: CallResult<T> = serde_json::from_str(&output)
            .map_err(|e| CoreError::plugin(format!("the extension returned malformed data: {e}")))?;
        Ok(Result::from(result)?)
    }

    /// An image of an extension source, through the extension: `None` when `url` isn't
    /// a page of one and `source_id` isn't one.
    pub async fn extension_image(&self, url: &str, source_id: Option<&str>) -> Option<Result<Vec<u8>>> {
        let plugin_id = match extensions::page_source(url) {
            Some(id) => mihon::ext_source_id(id),
            None => source_id.filter(|id| id.starts_with(EXT_SOURCE_PREFIX))?.to_owned(),
        };
        Some(self.load_extension_image(&plugin_id, url).await)
    }

    async fn load_extension_image(&self, plugin_id: &str, url: &str) -> Result<Vec<u8>> {
        let key = format!("ext:{url}");
        if let Some(bytes) = self.http.image_cache().get(&key) {
            return Ok(bytes);
        }
        let package = self.extension_of(plugin_id)?;
        let host = self.extension_host()?;
        let source = plugin_id.trim_start_matches(EXT_SOURCE_PREFIX).to_owned();
        let target = url.to_owned();
        let image = tokio::task::spawn_blocking(move || host.image(package, source, target)).await?;
        if let Some(error) = image.error {
            return Err(CoreError::Network { reason: error });
        }
        self.http.image_cache().put(&key, &image.bytes);
        Ok(image.bytes)
    }

    async fn get(&self, plugin_id: &str) -> Result<Arc<LoadedPlugin>> {
        if let Some(p) = self.loaded.read().unwrap_or_else(|p| p.into_inner()).get(plugin_id) {
            return Ok(p.clone());
        }
        let Some(record) = self.db.installed_plugin(plugin_id)? else {
            return Err(CoreError::not_found(format!("source {plugin_id} (is the plugin installed?)")));
        };
        let site: Option<SiteConfig> = record.site.as_deref().map(serde_json::from_str).transpose()?;
        let wasm = std::fs::read(self.path_for(plugin_id))?;
        let runtime = self.runtime.clone();
        let loaded = Arc::new(tokio::task::spawn_blocking(move || runtime.load_site(&wasm, site.as_ref())).await??);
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
            home_url: None,
            reader: None,
            extension: false,
        }
    })
}

/// The template plugins of every Noctra repository, and which sites they read.
#[derive(Default)]
struct Templates {
    /// Package → site settings and the template's id, first repository first.
    sites: HashMap<String, TemplateSite>,
    /// Template id → (repository URL, entry).
    entries: HashMap<String, (String, RepoPluginEntry)>,
}

impl Templates {
    async fn gather(http: &Http, repos: Vec<(String, RepoIndex)>, errors: &mut Vec<RepoError>) -> Self {
        let mut out = Self::default();
        for (url, index) in repos {
            if index.sites.is_some() {
                match repository::fetch_sites(http, &url, &index).await {
                    Ok(list) => {
                        for (package, site) in list.sites {
                            out.sites.entry(package).or_insert(site);
                        }
                    }
                    Err(e) => errors.push(RepoError { repo_url: url.clone(), message: e.to_string() }),
                }
            }
            for entry in index.templates {
                out.entries.entry(entry.id.clone()).or_insert((url.clone(), entry));
            }
        }
        out
    }

    fn find(&self, package: &str) -> Option<(&TemplateSite, &str, &RepoPluginEntry)> {
        let site = self.sites.get(package)?;
        let (repo, entry) = self.entries.get(&site.template)?;
        Some((site, repo, entry))
    }
}

fn site_listings<'a>(
    repo: &'a PluginRepo,
    index: &'a MihonIndex,
    templates: &'a Templates,
    installed: &'a HashMap<String, InstalledPlugin>,
) -> impl Iterator<Item = PluginListing> + 'a {
    index.sources.iter().map(move |s: &MihonSource| {
        let id = mihon::source_id(&s.id);
        let local = installed.get(&id);
        let template = templates.find(&s.package).map(|(_, _, entry)| entry);
        PluginListing {
            id,
            name: s.name.clone(),
            version: template.map_or_else(String::new, |t| t.version.clone()),
            lang: s.lang.clone(),
            nsfw: s.nsfw,
            description: Some(host_of(&s.home_url).to_owned()),
            icon_url: s.icon_url.clone(),
            repo_url: repo.url.clone(),
            repo_name: index.name.clone(),
            installed_version: local.map(|l| l.version.clone()),
            has_update: matches!((local, template), (Some(l), Some(t)) if is_newer(&t.version, &l.version)),
            compatible: template.is_none_or(|t| t.abi == ABI_VERSION),
            home_url: Some(s.home_url.clone()),
            reader: template.map(|t| t.name.clone()),
            extension: false,
        }
    })
}

/// One listing per extension of a list, as Mihon shows them.
fn extension_listings<'a>(
    repo: &'a PluginRepo,
    index: &'a MihonIndex,
    installed: &'a HashMap<String, InstalledPlugin>,
) -> impl Iterator<Item = PluginListing> + 'a {
    index.extensions.iter().map(move |ext: &MihonExtension| {
        // Any installed source of the extension tells its installed version.
        let local = installed.values().find(|p| {
            p.id.starts_with(EXT_SOURCE_PREFIX)
                && ExtensionRecord::parse(p.site.as_deref()).is_some_and(|r| r.extension == ext.package)
        });
        let mut hosts: Vec<&str> = ext.sources.iter().map(|s| host_of(&s.home_url)).collect();
        hosts.dedup();
        PluginListing {
            id: mihon::extension_id(&ext.package),
            name: ext.name.clone(),
            version: ext.version.clone(),
            lang: ext.lang(),
            nsfw: ext.nsfw,
            description: (!hosts.is_empty()).then(|| hosts.join(", ")),
            icon_url: ext.icon_url.clone(),
            repo_url: repo.url.clone(),
            repo_name: index.name.clone(),
            installed_version: local.map(|l| l.version.clone()),
            has_update: local.is_some_and(|l| is_newer(&ext.version, &l.version)),
            compatible: extensions::SUPPORTED_LIBS.contains(&ext.lib.as_str()),
            home_url: ext.sources.first().map(|s| s.home_url.clone()),
            reader: None,
            extension: true,
        }
    })
}

fn host_of(url: &str) -> &str {
    let rest = url.split_once("://").map_or(url, |(_, r)| r);
    rest.split('/').next().unwrap_or(rest).trim_start_matches("www.")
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
    use super::*;

    fn entry(id: &str, version: &str) -> RepoPluginEntry {
        RepoPluginEntry {
            id: id.into(),
            name: "Madara".into(),
            version: version.into(),
            abi: ABI_VERSION,
            lang: "all".into(),
            nsfw: false,
            base_url: String::new(),
            description: None,
            file: format!("plugins/{id}.wasm"),
            icon: None,
            sha256: String::new(),
        }
    }

    fn source(id: &str, package: &str) -> MihonSource {
        MihonSource {
            id: id.into(),
            name: format!("Site {id}"),
            lang: "en".into(),
            home_url: format!("https://www.site{id}.com/"),
            package: package.into(),
            nsfw: false,
            icon_url: None,
        }
    }

    #[test]
    fn extension_list_sites_are_readable_or_browser_only() {
        let mut templates = Templates::default();
        templates
            .sites
            .insert("p.readable".into(), TemplateSite { template: "madara".into(), options: Default::default() });
        templates
            .sites
            .insert("p.missing".into(), TemplateSite { template: "unknown".into(), options: Default::default() });
        templates.entries.insert("madara".into(), ("https://noctra/index.json".into(), entry("madara", "1.1.0")));
        let repo = PluginRepo { url: "https://kei/index.json".into(), name: "Keiyoushi".into() };
        let index = MihonIndex {
            name: "Keiyoushi".into(),
            sources: vec![source("1", "p.readable"), source("2", "p.custom"), source("3", "p.missing")],
            extensions: vec![],
            signing_key: None,
        };
        let mut installed = HashMap::new();
        let record = InstalledPlugin {
            id: "mihon-1".into(),
            name: "Site 1".into(),
            version: "1.0.0".into(),
            lang: "en".into(),
            nsfw: false,
            base_url: "https://www.site1.com".into(),
            supports_latest: true,
            icon_url: None,
            repo_url: repo.url.clone(),
            sha256: String::new(),
            site: Some("{}".into()),
        };
        installed.insert(record.id.clone(), record);

        let listed: Vec<PluginListing> = site_listings(&repo, &index, &templates, &installed).collect();
        assert_eq!(listed.len(), 3);
        let readable = &listed[0];
        assert_eq!(readable.id, "mihon-1");
        assert_eq!(readable.reader.as_deref(), Some("Madara"));
        assert_eq!(readable.description.as_deref(), Some("site1.com"));
        assert_eq!(readable.home_url.as_deref(), Some("https://www.site1.com/"));
        assert!(readable.has_update, "template 1.1.0 is newer than the installed 1.0.0");
        // No template for its package, or its template isn't published: browser only.
        for browser_only in &listed[1..] {
            assert_eq!(browser_only.reader, None);
            assert!(browser_only.compatible);
            assert!(browser_only.version.is_empty());
        }
    }

    use super::super::extensions::{ExtensionImage, ExtensionInstall, ExtensionSourceInfo};
    use crate::net::DiskCache;
    use std::sync::Mutex;

    /// An extension runner that installs "p.two" with two sources and answers every call.
    #[derive(Default)]
    struct FakeHost {
        log: Mutex<Vec<String>>,
        version: Mutex<String>,
    }

    impl ExtensionHost for FakeHost {
        fn install(&self, package: String, apk_url: String, signing_key: String) -> ExtensionInstall {
            self.log.lock().unwrap().push(format!("install {package} {apk_url} {signing_key}"));
            let source = |id: &str, lang: &str| ExtensionSourceInfo {
                id: id.into(),
                name: "Two".into(),
                lang: lang.into(),
                base_url: "https://two.example".into(),
                supports_latest: true,
            };
            ExtensionInstall {
                version: self.version.lock().unwrap().clone(),
                sources: vec![source("11", "en"), source("12", "es")],
                error: None,
            }
        }

        fn uninstall(&self, package: String) {
            self.log.lock().unwrap().push(format!("uninstall {package}"));
        }

        fn call(&self, package: String, source_id: String, request: String) -> String {
            self.log.lock().unwrap().push(format!("call {package} {source_id} {request}"));
            r#"{"ok":{"items":[{"key":"/m/1","title":"One"}],"has_next":false}}"#.into()
        }

        fn image(&self, _package: String, source_id: String, url: String) -> ExtensionImage {
            self.log.lock().unwrap().push(format!("image {source_id} {url}"));
            ExtensionImage { bytes: vec![1, 2, 3], error: None }
        }
    }

    fn manager(dir: &std::path::Path) -> (PluginManager, Arc<FakeHost>) {
        let db = Arc::new(Database::in_memory().unwrap());
        let http = Arc::new(Http::new("test", DiskCache::new(dir.join("images")).unwrap()).unwrap());
        let runtime = PluginRuntime::new(http.clone(), tokio::runtime::Handle::current());
        let manager = PluginManager::new(db, http, runtime, dir.join("plugins")).unwrap();
        let host = Arc::new(FakeHost::default());
        *host.version.lock().unwrap() = "1.6.1".into();
        manager.set_extension_host(host.clone());
        (manager, host)
    }

    fn extension_list() -> MihonIndex {
        let ext = MihonExtension {
            package: "p.two".into(),
            name: "Two".into(),
            version: "1.6.2".into(),
            lib: "1.6".into(),
            apk_url: "https://x/two.apk".into(),
            icon_url: None,
            nsfw: false,
            sources: vec![source("11", "p.two"), source("12", "p.two")],
        };
        let old = MihonExtension { package: "p.old".into(), lib: "1.4".into(), sources: vec![], ..ext.clone() };
        MihonIndex {
            name: "List".into(),
            sources: ext.sources.clone(),
            extensions: vec![ext, old],
            signing_key: Some("abc".into()),
        }
    }

    #[tokio::test(flavor = "multi_thread")]
    async fn extensions_install_call_and_uninstall_through_the_host() {
        let dir = tempfile::tempdir().unwrap();
        let (manager, host) = manager(dir.path());
        let list = extension_list();
        let item = manager.install_extension("https://list/index.json", &list, "p.two").await.unwrap();
        assert_eq!(item.id, "ext-11");
        let ids: Vec<String> = manager.sources().unwrap().into_iter().map(|s| s.id).collect();
        assert_eq!(ids, ["ext-11", "ext-12"]);
        assert_eq!(host.log.lock().unwrap()[0], "install p.two https://x/two.apk abc");

        // Listed once, as Mihon does, with an update to 1.6.2.
        let repo = PluginRepo { url: "https://list/index.json".into(), name: "List".into() };
        let installed: HashMap<String, InstalledPlugin> =
            manager.db.installed_plugins().unwrap().into_iter().map(|p| (p.id.clone(), p)).collect();
        let listed: Vec<PluginListing> = extension_listings(&repo, &list, &installed).collect();
        assert_eq!(listed[0].id, "ext:p.two");
        assert_eq!(listed[0].installed_version.as_deref(), Some("1.6.1"));
        assert!(listed[0].has_update && listed[0].extension && listed[0].compatible);
        assert!(!listed[1].compatible, "built for an older extension API");

        let page: noctra_plugin_api::MangaPage = manager.call("ext-12", Request::Popular { page: 1 }).await.unwrap();
        assert_eq!(page.items[0].title, "One");
        assert!(host.log.lock().unwrap()[1].starts_with(r#"call p.two 12 {"method":"popular""#));

        let image = manager.extension_image("mihon-page://11/0?u=x", None).await.unwrap().unwrap();
        assert_eq!(image, [1, 2, 3]);
        // Covers of extension sources go through the extension; others don't.
        assert!(manager.extension_image("https://c/1.jpg", Some("ext-11")).await.is_some());
        assert!(manager.extension_image("https://c/1.jpg", Some("madara")).await.is_none());

        // Removing one source keeps the extension; removing the last removes it.
        manager.uninstall("ext-11").unwrap();
        assert!(!host.log.lock().unwrap().iter().any(|l| l.starts_with("uninstall")));
        manager.uninstall("ext-12").unwrap();
        assert_eq!(host.log.lock().unwrap().last().unwrap(), "uninstall p.two");
        assert!(manager.sources().unwrap().is_empty());

        // The whole extension at once, and an update that drops a source.
        manager.install_extension(&repo.url, &list, "p.two").await.unwrap();
        manager
            .db
            .save_plugin(&InstalledPlugin {
                id: "ext-99".into(),
                ..manager.db.installed_plugin("ext-11").unwrap().unwrap()
            })
            .unwrap();
        manager.install_extension(&repo.url, &list, "p.two").await.unwrap();
        assert!(manager.db.installed_plugin("ext-99").unwrap().is_none(), "the new version has no source 99");
        manager.uninstall("ext:p.two").unwrap();
        assert!(manager.sources().unwrap().is_empty());

        let err = manager.install_extension(&repo.url, &list, "p.old").await.unwrap_err();
        assert!(err.to_string().contains("extension version 1.4"), "{err}");
    }

    #[test]
    fn version_comparison() {
        assert!(is_newer("1.10.0", "1.9.3"));
        assert!(is_newer("v2.0.0", "1.0.0"));
        assert!(!is_newer("1.0.0", "1.0.0"));
        assert!(!is_newer("1.0.0-beta", "1.0.0"));
    }
}
