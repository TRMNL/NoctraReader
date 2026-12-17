//! Extension lists made for Mihon and Tachiyomi, such as Keiyoushi's.
//!
//! Noctra doesn't run Mihon extensions: they are Android code outside the plugin
//! sandbox. It reads the list instead, and every site built on a common site theme
//! (see [`TemplateSites`](noctra_plugin_api::TemplateSites)) becomes a source through
//! Noctra's own template plugin for that theme. The rest are listed so they can be
//! opened in the browser.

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

#[derive(Debug, Clone, PartialEq)]
pub struct MihonIndex {
    pub name: String,
    pub sources: Vec<MihonSource>,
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
        let sources = index
            .extension_list
            .extensions
            .into_iter()
            .flat_map(|ext| {
                let nsfw = ext.content_warning.as_deref() == Some("CONTENT_WARNING_NSFW");
                let icon = ext.resources.icon_url;
                let package = ext.package_name;
                ext.sources.into_iter().map(move |s| MihonSource {
                    id: s.id.to_string(),
                    name: s.name,
                    lang: s.language,
                    home_url: s.home_url,
                    package: package.clone(),
                    nsfw,
                    icon_url: icon.clone(),
                })
            })
            .collect();
        return Some(MihonIndex { name: index.name.unwrap_or_else(|| "Extensions".into()), sources });
    }
    let extensions: Vec<ClassicExtension> = serde_json::from_value(value).ok()?;
    let base = index_url.rsplit_once('/').map_or(index_url, |(b, _)| b).to_owned();
    let sources = extensions
        .into_iter()
        .flat_map(|ext| {
            let icon = Some(format!("{base}/icon/{}.png", ext.pkg));
            let nsfw = ext.nsfw == 1;
            let package = ext.pkg;
            ext.sources.into_iter().map(move |s| MihonSource {
                id: s.id.to_string(),
                name: s.name,
                lang: s.lang,
                home_url: s.base_url,
                package: package.clone(),
                nsfw,
                icon_url: icon.clone(),
            })
        })
        .collect();
    // The classic format has no name of its own: use the repository's, from its address.
    let name = index_url
        .strip_prefix("https://raw.githubusercontent.com/")
        .and_then(|p| p.split('/').next())
        .map_or_else(|| "Extensions".to_owned(), |owner| format!("{owner} extensions"));
    Some(MihonIndex { name, sources })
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
    package_name: String,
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
    pkg: String,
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
    }

    #[test]
    fn reads_classic_index() {
        let json = r#"[{"name":"Tachiyomi: Toonily","pkg":"eu.kanade.tachiyomi.extension.en.toonily","apk":"t.apk",
            "lang":"en","code":19,"version":"1.4.19","nsfw":1,
            "sources":[{"name":"Toonily","lang":"en","id":5190569675461947007,"baseUrl":"https://toonily.com"}]}]"#;
        let url = "https://raw.githubusercontent.com/someone/extensions/repo/index.min.json";
        let index = parse(json, url).unwrap();
        assert_eq!(index.name, "someone extensions");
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
