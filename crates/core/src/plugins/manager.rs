//! Installing, updating, removing and loading plugins.

use super::local::{LOCAL_SOURCE_ID, LocalSource};
use super::maker::{self, PluginFile};
use super::mihon::{self, MihonIndex, MihonSource};
use super::repository::{self, AnyIndex, resolve};
use super::runtime::{LoadedPlugin, PluginRuntime};
use crate::db::{Database, InstalledPlugin};
use crate::error::{CoreError, Result};
use crate::model::{
    MakerDraft, MakerSite, MakerStep, MakerTest, PluginCatalog, PluginListing, PluginRepo, RepoError, SourceItem,
};
use crate::net::Http;
use noctra_plugin_api::{ABI_VERSION, RepoIndex, RepoPluginEntry, Request, SiteConfig, TemplateSite};
use noctra_plugin_api::{ChapterEntry, HttpRequest, MangaDetails, MangaPage, PageEntry, PluginError};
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
}

impl PluginManager {
    pub fn new(db: Arc<Database>, http: Arc<Http>, runtime: PluginRuntime, dir: PathBuf) -> Result<Self> {
        std::fs::create_dir_all(&dir)?;
        Ok(Self { db, http, runtime, dir, loaded: RwLock::new(HashMap::new()), local: Arc::default() })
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

        let has_lists = fetched.iter().any(|(_, i)| matches!(i, AnyIndex::Mihon(_)));
        let templates = if has_lists {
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
                AnyIndex::Mihon(index) => catalog.plugins.extend(site_listings(repo, index, &templates, &installed)),
            }
        }
        let newest_templates: HashMap<String, (String, RepoPluginEntry)> = fetched
            .iter()
            .rev()
            .filter_map(|(r, i)| match i {
                AnyIndex::Noctra(index) => Some((r, index)),
                AnyIndex::Mihon(_) => None,
            })
            .flat_map(|(r, index)| index.templates.iter().map(move |t| (t.id.clone(), (r.url.clone(), t.clone()))))
            .collect();
        catalog.plugins.extend(made_listings(&newest_templates, &installed));
        catalog.plugins.sort_by_key(|p| p.name.to_lowercase());
        Ok(catalog)
    }

    // ---- install / uninstall ----

    /// Downloads, verifies, validates and installs (or updates) a plugin, or a site
    /// from an extension list through the template plugin that reads it.
    pub async fn install(&self, repo_url: &str, plugin_id: &str) -> Result<SourceItem> {
        if let Some(template) = repo_url.strip_prefix(MADE_PREFIX) {
            return self.update_made(template, plugin_id).await;
        }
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
            AnyIndex::Mihon(index) => self.install_site(repo_url, &index, plugin_id).await,
        }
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

    pub fn uninstall(&self, plugin_id: &str) -> Result<()> {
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
        let plugin = self.get(plugin_id).await?;
        let runtime = self.runtime.clone();
        let result = tokio::task::spawn_blocking(move || runtime.call::<T>(&plugin, &request)).await?;
        Ok(result?)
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

/// The repository address that plugins made in the app are recorded under:
/// `made:<template id>`.
const MADE_PREFIX: &str = "made:";

/// How many addresses the maker tries for each step, so a site that doesn't fit
/// fails in seconds rather than minutes.
const MAKER_TRIES: usize = 6;

// ---- the plugin maker (see maker.rs) ----
impl PluginManager {
    /// Looks at a site address. When Noctra reads the site's design, the plugin is
    /// ready at once; otherwise `maker_learn` makes one from a manga's name.
    pub async fn maker_start(&self, input: &str) -> Result<MakerSite> {
        let base_url = maker::site_address(input).ok_or_else(|| {
            CoreError::invalid("That doesn't look like a website address. Try something like mangasite.com")
        })?;
        let (home, final_url) = self.page(&base_url).await?;
        // Follow a redirect to the site's real address (http → https, a new domain).
        let base_url = maker::site_address(&final_url).unwrap_or(base_url);
        let facts = maker::site_facts(&base_url, &home);
        let draft = match facts.theme {
            Some((template, _)) if self.template_entry(template).await.is_ok() => {
                Some(self.draft(&facts, template, Default::default())?)
            }
            _ => None,
        };
        Ok(MakerSite {
            base_url: facts.base_url.clone(),
            name: facts.name.clone(),
            icon_url: facts.icon_url.clone(),
            design: facts.theme.filter(|_| draft.is_some()).map(|(_, name)| name.to_owned()),
            draft,
        })
    }

    /// Makes a plugin for a site from the name of one manga on it: finds it with the
    /// site's search, then works out the series cards, chapter list and page images.
    pub async fn maker_learn(&self, base_url: &str, manga: &str) -> Result<MakerDraft> {
        let manga = manga.trim();
        if manga.is_empty() {
            return Err(CoreError::invalid("Type the name of a manga that's on the site."));
        }
        let (home, _) = self.page(base_url).await?;
        let facts = maker::site_facts(base_url, &home);

        // 1. Search for the manga and learn what a result looks like.
        let mut found = None;
        for address in maker::search_addresses(base_url, &home).into_iter().take(MAKER_TRIES) {
            let url = maker::fill(&address, manga);
            let Ok((html, final_url)) = self.page(&url).await else { continue };
            if let Some((shape, href)) = maker::learn_list(&final_url, &html, manga) {
                found = Some((address, shape, href));
                break;
            }
        }
        let Some((search, list, series_url)) = found else {
            return Err(CoreError::plugin(format!(
                "Couldn't find \"{manga}\" with the site's search. Check the spelling, or try a different manga."
            )));
        };
        let search = maker::with_page(&search);

        // 2. A listing of the whole catalogue for Popular, with working page numbers.
        let mut popular = None;
        'listing: for address in maker::listing_addresses(base_url, &home).into_iter().take(MAKER_TRIES) {
            for paged in maker::paged(&address) {
                let Ok((first, url1)) = self.page(&paged.replace("{page}", "1")).await else { continue };
                if maker::count_items(&first, &list) < 4 {
                    continue;
                }
                let Ok((second, url2)) = self.page(&paged.replace("{page}", "2")).await else { continue };
                if maker::count_items(&second, &list) > 0
                    && maker::first_item(&url1, &first, &list) != maker::first_item(&url2, &second, &list)
                {
                    popular = Some((paged, maker::next_page_rule(&first)));
                    break 'listing;
                }
            }
        }
        // Otherwise an empty search, which most sites answer with everything.
        let (popular, next_page) = popular.unwrap_or_else(|| (search.replace("{query}", ""), None));

        // 3. The chapter list on the manga's page.
        let (series_html, series_final) = self.page(&series_url).await?;
        let chapters = maker::learn_chapters(&series_final, &series_html).ok_or_else(|| {
            CoreError::plugin(format!(
                "Found \"{manga}\" but not its chapters. This site builds its chapter list with scripts, so a made plugin can't read it."
            ))
        })?;

        // 4. The page images of a chapter.
        let chapter_url = chapters.chapters.first().cloned().unwrap_or_default();
        let (chapter_html, _) = self.page(&chapter_url).await?;
        let (pages, _) = maker::learn_pages(&chapter_html).ok_or_else(|| {
            CoreError::plugin(
                "Found the chapters but not their pictures. This site shows pages with scripts, so a made plugin can't read it.",
            )
        })?;

        let recipe = maker::recipe(&maker::Learnt {
            facts: &facts,
            popular,
            search,
            list: &list,
            next_page,
            chapters: &chapters,
            pages: &pages,
        });
        let mut options = std::collections::BTreeMap::new();
        options.insert("recipe".to_owned(), serde_json::to_string(&recipe)?);
        self.draft(&facts, maker::RECIPE_TEMPLATE, options)
    }

    fn draft(
        &self,
        facts: &maker::SiteFacts,
        template: &str,
        options: std::collections::BTreeMap<String, String>,
    ) -> Result<MakerDraft> {
        let site = SiteConfig {
            id: maker::plugin_id(&facts.base_url),
            name: facts.name.clone(),
            base_url: facts.base_url.clone(),
            lang: facts.lang.clone(),
            nsfw: false,
            options,
        };
        let mut file = PluginFile::new(template, site);
        if let Some(icon) = &facts.icon_url {
            file.site.options.insert("icon".into(), icon.clone());
        }
        draft_of(&file)
    }

    /// Reads a shared plugin file, ready to try and add.
    pub fn maker_read_file(&self, text: &str) -> Result<MakerDraft> {
        let file = PluginFile::parse(text).map_err(CoreError::invalid)?;
        draft_of(&file)
    }

    /// The plugin file of a plugin made in the app, to share.
    pub fn maker_file(&self, plugin_id: &str) -> Result<String> {
        let record =
            self.db.installed_plugin(plugin_id)?.ok_or_else(|| CoreError::not_found(format!("plugin {plugin_id}")))?;
        let template = record
            .repo_url
            .strip_prefix(MADE_PREFIX)
            .ok_or_else(|| CoreError::invalid("Only plugins made in the app can be shared as a file."))?;
        let site: SiteConfig = serde_json::from_str(record.site.as_deref().unwrap_or("null"))?;
        Ok(serde_json::to_string_pretty(&PluginFile::new(template, site))?)
    }

    /// Tries a plugin before adding it, step by step, the way the app will use it.
    pub async fn maker_test(&self, draft: &MakerDraft, query: &str) -> Result<MakerTest> {
        let file = PluginFile::parse(&draft.file).map_err(CoreError::invalid)?;
        let (repo, entry) = self.template_entry(&file.template).await?;
        let wasm = repository::download_plugin(&self.http, &repo, &entry).await?;
        let runtime = self.runtime.clone();
        let site = file.site.clone();
        let loaded = tokio::task::spawn_blocking(move || runtime.load_site(&wasm, Some(&site)))
            .await?
            .map_err(|e| CoreError::plugin(format!("The plugin didn't start: {e}")))?;
        let plugin = Arc::new(loaded);

        let mut test = MakerTest { steps: Vec::new(), passed: false, check_url: None };
        let popular: Option<MangaPage> = self
            .try_step(&plugin, &mut test, "Lists manga", Request::Popular { page: 1 }, |p: &MangaPage| {
                (!p.items.is_empty()).then(|| (list_summary(p), p.items[0].cover_url.clone()))
            })
            .await;
        let query = match query.trim() {
            "" => popular.as_ref().and_then(|p| p.items.first()).map(|m| m.title.clone()).unwrap_or_default(),
            q => q.to_owned(),
        };
        let search: Option<MangaPage> = self
            .try_step(
                &plugin,
                &mut test,
                "Searches",
                Request::Search { query: query.clone(), page: 1, filters: Default::default() },
                |p: &MangaPage| (!p.items.is_empty()).then(|| (list_summary(p), p.items[0].cover_url.clone())),
            )
            .await;
        let Some(manga) = search.or(popular).and_then(|p| p.items.into_iter().next()) else {
            return Ok(finish(test));
        };
        let _: Option<MangaDetails> = self
            .try_step(
                &plugin,
                &mut test,
                "Opens a manga",
                Request::Details { key: manga.key.clone() },
                |d: &MangaDetails| Some((d.title.clone(), d.cover_url.clone())),
            )
            .await;
        let chapters: Option<Vec<ChapterEntry>> = self
            .try_step(
                &plugin,
                &mut test,
                "Lists chapters",
                Request::Chapters { key: manga.key.clone() },
                |c: &Vec<ChapterEntry>| {
                    (!c.is_empty()).then(|| {
                        let newest = c[0].title.clone().unwrap_or_default();
                        (format!("{} chapters, newest: {newest}", c.len()), None)
                    })
                },
            )
            .await;
        let Some(chapter) = chapters.and_then(|c| c.into_iter().next()) else { return Ok(finish(test)) };
        let _: Option<Vec<PageEntry>> = self
            .try_step(
                &plugin,
                &mut test,
                "Loads pages",
                Request::Pages { chapter_key: chapter.key },
                |p: &Vec<PageEntry>| (!p.is_empty()).then(|| (format!("{} pages", p.len()), Some(p[0].url.clone()))),
            )
            .await;
        Ok(finish(test))
    }

    /// Runs one request for `maker_test` and records how it went.
    async fn try_step<T, F>(
        &self,
        plugin: &Arc<LoadedPlugin>,
        test: &mut MakerTest,
        title: &str,
        request: Request,
        summary: F,
    ) -> Option<T>
    where
        T: DeserializeOwned + Send + 'static,
        F: FnOnce(&T) -> Option<(String, Option<String>)>,
    {
        let (runtime, plugin) = (self.runtime.clone(), plugin.clone());
        let result = tokio::task::spawn_blocking(move || runtime.call::<T>(&plugin, &request))
            .await
            .unwrap_or_else(|e| Err(PluginError::other(e.to_string())));
        let (ok, detail, image_url, value) = match result {
            Ok(value) => match summary(&value) {
                Some((detail, image)) => (true, detail, image, Some(value)),
                None => (false, "Found nothing here.".to_owned(), None, None),
            },
            Err(PluginError::Challenge { url }) => {
                test.check_url = Some(url);
                (false, "The site asked for a check. Open the site, pass it, then try again.".to_owned(), None, None)
            }
            Err(e) => (false, plain_error(&e), None, None),
        };
        test.steps.push(MakerStep { title: title.to_owned(), ok, detail, image_url });
        value
    }

    /// Adds a plugin made in the app, or updates it.
    pub async fn maker_install(&self, draft: &MakerDraft) -> Result<SourceItem> {
        let file = PluginFile::parse(&draft.file).map_err(CoreError::invalid)?;
        self.install_made(&file.template, file.site).await
    }

    async fn install_made(&self, template: &str, site: SiteConfig) -> Result<SourceItem> {
        let (repo, entry) = self.template_entry(template).await?;
        let icon = site.options.get("icon").cloned();
        self.install_entry(&repo, &entry, &format!("{MADE_PREFIX}{template}"), icon, Some(site)).await
    }

    /// Reinstalls a made plugin with the newest version of its template.
    async fn update_made(&self, template: &str, plugin_id: &str) -> Result<SourceItem> {
        let record =
            self.db.installed_plugin(plugin_id)?.ok_or_else(|| CoreError::not_found(format!("plugin {plugin_id}")))?;
        let site: SiteConfig = serde_json::from_str(record.site.as_deref().unwrap_or("null"))?;
        self.install_made(template, site).await
    }

    /// The newest template with this id in the person's repositories, first added first.
    async fn template_entry(&self, template: &str) -> Result<(String, RepoPluginEntry)> {
        for repo in self.db.repos()? {
            if let Ok(AnyIndex::Noctra(index)) = repository::fetch_any(&self.http, &repo.url).await
                && let Some(entry) = index.templates.iter().find(|t| t.id == template)
            {
                return Ok((repo.url, entry.clone()));
            }
        }
        Err(CoreError::plugin(format!(
            "The \"{template}\" reader isn't in your plugin repositories. Add Noctra's plugin repository and try again."
        )))
    }

    /// Fetches a page as the plugins would, through the site check when there is one.
    /// Returns its HTML and its final address.
    async fn page(&self, url: &str) -> Result<(String, String)> {
        let req = HttpRequest { method: "GET".into(), url: url.to_owned(), headers: Vec::new(), body: None };
        let res = self.http.execute(&req).await?;
        if res.status >= 400 {
            return Err(CoreError::Network { reason: format!("{url} answered {}", res.status) });
        }
        Ok((res.body, res.url))
    }
}

fn draft_of(file: &PluginFile) -> Result<MakerDraft> {
    Ok(MakerDraft {
        id: file.site.id.clone(),
        name: file.site.name.clone(),
        base_url: file.site.base_url.clone(),
        icon_url: file.site.options.get("icon").cloned(),
        file: serde_json::to_string_pretty(file)?,
    })
}

fn finish(mut test: MakerTest) -> MakerTest {
    test.passed = test.steps.len() == 5 && test.steps.iter().all(|s| s.ok);
    test
}

fn list_summary(page: &MangaPage) -> String {
    let names: Vec<&str> = page.items.iter().take(3).map(|m| m.title.as_str()).collect();
    let more = if page.items.len() > 3 { "…" } else { "" };
    format!("{} manga: {}{more}", page.items.len(), names.join(", "))
}

fn plain_error(e: &PluginError) -> String {
    match e {
        PluginError::Http { status: Some(status), .. } => format!("The site answered with error {status}."),
        PluginError::Http { status: None, .. } => "Couldn't reach the site. Check your connection.".into(),
        other => other.to_string(),
    }
}

/// Plugins made in the app, listed with the rest so they update like any other.
fn made_listings(
    templates: &HashMap<String, (String, RepoPluginEntry)>,
    installed: &HashMap<String, InstalledPlugin>,
) -> Vec<PluginListing> {
    installed
        .values()
        .filter_map(|p| {
            let template = p.repo_url.strip_prefix(MADE_PREFIX)?;
            let newest = templates.get(template).map(|(_, e)| e);
            Some(PluginListing {
                id: p.id.clone(),
                name: p.name.clone(),
                version: newest.map_or_else(|| p.version.clone(), |e| e.version.clone()),
                lang: p.lang.clone(),
                nsfw: p.nsfw,
                description: Some(format!("Made by you · {}", host_of(&p.base_url))),
                icon_url: p.icon_url.clone(),
                repo_url: p.repo_url.clone(),
                repo_name: "Made by you".into(),
                installed_version: Some(p.version.clone()),
                has_update: newest.is_some_and(|e| is_newer(&e.version, &p.version)),
                compatible: newest.is_none_or(|e| e.abi == ABI_VERSION),
                home_url: Some(p.base_url.clone()),
                reader: newest.map(|e| e.name.clone()),
            })
        })
        .collect()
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

    #[test]
    fn version_comparison() {
        assert!(is_newer("1.10.0", "1.9.3"));
        assert!(is_newer("v2.0.0", "1.0.0"));
        assert!(!is_newer("1.0.0", "1.0.0"));
        assert!(!is_newer("1.0.0-beta", "1.0.0"));
    }
}
