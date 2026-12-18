//! Extension lists made for Mihon and Tachiyomi, such as Keiyoushi's.
//!
//! Each extension is an Android package that the app installs and runs, as Mihon
//! does (see [`ExtensionHost`](super::extensions::ExtensionHost)). Sites that an
//! earlier version installed through Noctra's own template plugin for their site
//! theme (see [`TemplateSites`](noctra_plugin_api::TemplateSites)) keep working.

use serde::Deserialize;

/// One source of an extension list. Extensions for several languages list one source each.
#[derive(Debug, Clone, PartialEq)]
pub struct MihonSource {
    /// Mihon's numeric source id, unique across lists.
    pub id: String,
    pub name: String,
    pub lang: String,
    pub home_url: String,
    /// The extension's package, which [`TemplateSites`](noctra_plugin_api::TemplateSites) is keyed by.
    pub package: String,
    pub nsfw: bool,
    pub icon_url: Option<String>,
}

/// One extension of a list: an APK with one or more sources.
#[derive(Debug, Clone, PartialEq)]
pub struct MihonExtension {
    pub package: String,
    /// Display name, without the "Tachiyomi: " that classic lists put in front.
    pub name: String,
    pub version: String,
    /// The extension API version it was built for, such as "1.6".
    pub lib: String,
    pub apk_url: String,
    pub icon_url: Option<String>,
    pub nsfw: bool,
    pub sources: Vec<MihonSource>,
}

impl MihonExtension {
    /// The language of its sources, or "all" when they differ.
    pub fn lang(&self) -> String {
        let mut langs = self.sources.iter().map(|s| s.lang.as_str());
        match langs.next() {
            Some(first) if langs.all(|l| l == first) => first.to_owned(),
            Some(_) => "all".to_owned(),
            None => String::new(),
        }
    }
}

#[derive(Debug, Clone, PartialEq)]
pub struct MihonIndex {
    pub name: String,
    /// Every source of every extension, in list order.
    pub sources: Vec<MihonSource>,
    pub extensions: Vec<MihonExtension>,
    /// SHA-256 of the certificate the list's extensions are signed with, lowercase hex.
    /// Classic lists keep it in a separate `repo.json`, so it's `None` for them here.
    pub signing_key: Option<String>,
}

/// Prefix of the listing ids of extensions: `ext:` and the package name.
pub const EXTENSION_PREFIX: &str = "ext:";
/// Prefix of the source ids of installed extensions: `ext-` and Mihon's source id.
pub const EXT_SOURCE_PREFIX: &str = "ext-";

pub fn extension_id(package: &str) -> String {
    format!("{EXTENSION_PREFIX}{package}")
}

pub fn ext_source_id(mihon_id: &str) -> String {
    format!("{EXT_SOURCE_PREFIX}{mihon_id}")
}

/// Prefix of the source ids Noctra gives to sites from extension lists.
pub const ID_PREFIX: &str = "mihon-";

pub fn source_id(mihon_id: &str) -> String {
    format!("{ID_PREFIX}{mihon_id}")
}

/// Reads either list format: Keiyoushi's current `index.json`
/// (`{"name", "extensionList": {"extensions": [...]}}`) or the classic
/// `index.min.json` array that Mihon and Tachiyomi repositories serve.
/// `index_url` resolves the classic format's icon paths.
pub fn parse(json: &str, index_url: &str) -> Option<MihonIndex> {
    let value: serde_json::Value = serde_json::from_str(json).ok()?;
    if value.get("extensionList").is_some() {
        let index: KeiIndex = serde_json::from_value(value).ok()?;
        let extensions: Vec<MihonExtension> = index
            .extension_list
            .extensions
            .into_iter()
            .map(|ext| {
                let nsfw = ext.content_warning.as_deref() == Some("CONTENT_WARNING_NSFW");
                let icon = ext.resources.icon_url;
                let package = ext.package_name;
                let sources = ext
                    .sources
                    .into_iter()
                    .map(|s| MihonSource {
                        id: s.id.to_string(),
                        name: s.name,
                        lang: s.language,
                        home_url: s.home_url,
                        package: package.clone(),
                        nsfw,
                        icon_url: icon.clone(),
                    })
                    .collect();
                MihonExtension {
                    name: ext.name.unwrap_or_else(|| package.clone()),
                    package,
                    version: ext.version_name.unwrap_or_default(),
                    lib: ext.extension_lib.unwrap_or_default(),
                    apk_url: ext.resources.apk_url.unwrap_or_default(),
                    icon_url: icon,
                    nsfw,
                    sources,
                }
            })
            .collect();
        let sources = extensions.iter().flat_map(|e| e.sources.iter().cloned()).collect();
        return Some(MihonIndex {
            name: index.name.unwrap_or_else(|| "Extensions".into()),
            sources,
            extensions,
            signing_key: index.signing_key.map(|k| k.to_ascii_lowercase()),
        });
    }
    let extensions: Vec<ClassicExtension> = serde_json::from_value(value).ok()?;
    let base = index_url.rsplit_once('/').map_or(index_url, |(b, _)| b).to_owned();
    let extensions: Vec<MihonExtension> = extensions
        .into_iter()
        .map(|ext| {
            let icon = Some(format!("{base}/icon/{}.png", ext.pkg));
            let nsfw = ext.nsfw == 1;
            let package = ext.pkg;
            let sources = ext
                .sources
                .into_iter()
                .map(|s| MihonSource {
                    id: s.id.to_string(),
                    name: s.name,
                    lang: s.lang,
                    home_url: s.base_url,
                    package: package.clone(),
                    nsfw,
                    icon_url: icon.clone(),
                })
                .collect();
            // "1.4.19": built for extension API 1.4.
            let lib = ext.version.splitn(3, '.').take(2).collect::<Vec<_>>().join(".");
            MihonExtension {
                name: ext.name.strip_prefix("Tachiyomi: ").unwrap_or(&ext.name).to_owned(),
                apk_url: format!("{base}/apk/{}", ext.apk),
                package,
                version: ext.version,
                lib,
                icon_url: icon,
                nsfw,
                sources,
            }
        })
        .collect();
    let sources = extensions.iter().flat_map(|e| e.sources.iter().cloned()).collect();
    // The classic format has no name of its own: use the repository's, from its address.
    let name = index_url
        .strip_prefix("https://raw.githubusercontent.com/")
        .and_then(|p| p.split('/').next())
        .map_or_else(|| "Extensions".to_owned(), |owner| format!("{owner} extensions"));
    Some(MihonIndex { name, sources, extensions, signing_key: None })
}

/// Ids are numbers, as JSON strings in one format and numbers in the other.
#[derive(Debug, Deserialize)]
#[serde(untagged)]
enum Id {
    Text(String),
    Number(u64),
}

impl std::fmt::Display for Id {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Text(s) => f.write_str(s),
            Self::Number(n) => write!(f, "{n}"),
        }
    }
}

#[derive(Deserialize)]
struct KeiIndex {
    name: Option<String>,
    #[serde(rename = "signingKey")]
    signing_key: Option<String>,
    #[serde(rename = "extensionList")]
    extension_list: KeiList,
}

#[derive(Deserialize)]
struct KeiList {
    #[serde(default)]
    extensions: Vec<KeiExtension>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct KeiExtension {
    #[serde(default)]
    name: Option<String>,
    package_name: String,
    #[serde(default)]
    version_name: Option<String>,
    #[serde(default)]
    extension_lib: Option<String>,
    #[serde(default)]
    content_warning: Option<String>,
    #[serde(default)]
    resources: KeiResources,
    #[serde(default)]
    sources: Vec<KeiSource>,
}

#[derive(Default, Deserialize)]
#[serde(rename_all = "camelCase")]
struct KeiResources {
    #[serde(default)]
    icon_url: Option<String>,
    #[serde(default)]
    apk_url: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct KeiSource {
    id: Id,
    name: String,
    language: String,
    home_url: String,
}

#[derive(Deserialize)]
struct ClassicExtension {
    #[serde(default)]
    name: String,
    pkg: String,
    #[serde(default)]
    apk: String,
    #[serde(default)]
    version: String,
    #[serde(default)]
    nsfw: u8,
    #[serde(default)]
    sources: Vec<ClassicSource>,
}

#[derive(Deserialize)]
struct ClassicSource {
    id: Id,
    name: String,
    lang: String,
    #[serde(rename = "baseUrl")]
    base_url: String,
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_keiyoushi_index() {
        let json = r#"{"name":"Keiyoushi","badgeLabel":"KEI","signingKey":"9a","extensionList":{"extensions":[
            {"name":"AchyManga","packageName":"eu.kanade.tachiyomi.extension.all.achymanga",
             "resources":{"apkUrl":"https://x/a.apk","iconUrl":"https://cdn/a.png"},"extensionLib":"1.6",
             "versionCode":"106001","versionName":"1.6.1","contentWarning":"CONTENT_WARNING_MIXED",
             "sources":[{"id":"9124545289113350724","name":"AchyManga","language":"es","homeUrl":"https://achymanga.online"},
                        {"id":"2311891545723109443","name":"AchyManga","language":"en","homeUrl":"https://achymanga.online"}]},
            {"name":"X","packageName":"p.x","contentWarning":"CONTENT_WARNING_NSFW",
             "sources":[{"id":"1","name":"X","language":"ja","homeUrl":"https://x.jp"}]}]}}"#;
        let index = parse(json, "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.json").unwrap();
        assert_eq!(index.name, "Keiyoushi");
        assert_eq!(index.sources.len(), 3);
        let first = &index.sources[0];
        assert_eq!(first.id, "9124545289113350724");
        assert_eq!(first.lang, "es");
        assert_eq!(first.package, "eu.kanade.tachiyomi.extension.all.achymanga");
        assert_eq!(first.icon_url.as_deref(), Some("https://cdn/a.png"));
        assert!(!first.nsfw);
        assert!(index.sources[2].nsfw);
        assert_eq!(index.signing_key.as_deref(), Some("9a"));
        let ext = &index.extensions[0];
        assert_eq!(ext.name, "AchyManga");
        assert_eq!(ext.version, "1.6.1");
        assert_eq!(ext.lib, "1.6");
        assert_eq!(ext.apk_url, "https://x/a.apk");
        assert_eq!(ext.lang(), "all");
        assert_eq!(ext.sources.len(), 2);
        assert_eq!(index.extensions[1].lang(), "ja");
    }

    #[test]
    fn reads_classic_index() {
        let json = r#"[{"name":"Tachiyomi: Toonily","pkg":"eu.kanade.tachiyomi.extension.en.toonily","apk":"t.apk",
            "lang":"en","code":19,"version":"1.4.19","nsfw":1,
            "sources":[{"name":"Toonily","lang":"en","id":5190569675461947007,"baseUrl":"https://toonily.com"}]}]"#;
        let url = "https://raw.githubusercontent.com/someone/extensions/repo/index.min.json";
        let index = parse(json, url).unwrap();
        assert_eq!(index.name, "someone extensions");
        let ext = &index.extensions[0];
        assert_eq!(ext.name, "Toonily");
        assert_eq!(ext.lib, "1.4");
        assert_eq!(ext.apk_url, "https://raw.githubusercontent.com/someone/extensions/repo/apk/t.apk");
        assert_eq!(index.signing_key, None);
        let s = &index.sources[0];
        assert_eq!(s.id, "5190569675461947007");
        assert_eq!(s.home_url, "https://toonily.com");
        assert!(s.nsfw);
        assert_eq!(
            s.icon_url.as_deref(),
            Some(
                "https://raw.githubusercontent.com/someone/extensions/repo/icon/eu.kanade.tachiyomi.extension.en.toonily.png"
            )
        );
    }

    #[test]
    fn rejects_other_json() {
        assert!(parse(r#"{"schema":1,"name":"Noctra","plugins":[]}"#, "https://x/index.json").is_none());
        assert!(parse("not json", "https://x/index.json").is_none());
    }
}
