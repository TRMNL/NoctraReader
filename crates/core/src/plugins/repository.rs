//! Plugin repositories: a static `index.json` plus the files it references,
//! typically served from a GitHub branch via raw.githubusercontent.com or GitHub Pages.

use super::mihon::{self, MihonIndex};
use crate::error::{CoreError, Result};
use crate::net::Http;
use noctra_plugin_api::{RepoIndex, RepoPluginEntry, TemplateSites};

/// A repository's list: Noctra's own format, or a Mihon/Tachiyomi extension list.
#[derive(Debug, Clone)]
pub enum AnyIndex {
    Noctra(RepoIndex),
    Mihon(MihonIndex),
}

impl AnyIndex {
    pub fn name(&self) -> &str {
        match self {
            Self::Noctra(i) => &i.name,
            Self::Mihon(i) => &i.name,
        }
    }
}

/// Accepts a full index URL or a GitHub shorthand:
/// * `owner/repo` → `https://raw.githubusercontent.com/owner/repo/repo/index.json`
/// * any GitHub page of the repository (`https://github.com/owner/repo`, with or
///   without `https://` or `www.`, a `.git` clone URL, a `/tree/main` link) → same as above
pub fn normalize_repo_url(input: &str) -> Result<String> {
    let s = input.trim().trim_end_matches('/');
    let github_short = |path: &str| -> Option<String> {
        let mut parts = path.split(['/', '?', '#']).filter(|p| !p.is_empty());
        let (owner, repo) = (parts.next()?, parts.next()?);
        let repo = repo.strip_suffix(".git").unwrap_or(repo);
        Some(format!("https://raw.githubusercontent.com/{owner}/{repo}/repo/index.json"))
    };
    let bare = s.strip_prefix("https://").or_else(|| s.strip_prefix("http://")).unwrap_or(s);
    if let Some(rest) = bare.strip_prefix("github.com/").or_else(|| bare.strip_prefix("www.github.com/")) {
        return github_short(rest).ok_or_else(|| invalid(input));
    }
    if s.starts_with("https://") || s.starts_with("http://") {
        return Ok(if s.ends_with(".json") { s.to_owned() } else { format!("{s}/index.json") });
    }
    if s.matches('/').count() == 1 && !s.contains(' ') {
        return github_short(s).ok_or_else(|| invalid(input));
    }
    Err(invalid(input))
}

fn invalid(input: &str) -> CoreError {
    CoreError::plugin(format!("'{input}' is not a repository URL or GitHub owner/repo"))
}

/// Resolves a path from the index relative to the index URL.
pub fn resolve(index_url: &str, path: &str) -> String {
    if path.starts_with("https://") || path.starts_with("http://") {
        return path.to_owned();
    }
    let base = index_url.rsplit_once('/').map_or(index_url, |(b, _)| b);
    format!("{base}/{}", path.trim_start_matches("./").trim_start_matches('/'))
}

pub async fn fetch_index(http: &Http, url: &str) -> Result<RepoIndex> {
    match fetch_any(http, url).await? {
        AnyIndex::Noctra(index) => Ok(index),
        AnyIndex::Mihon(_) => {
            Err(CoreError::plugin(format!("{url} is an extension list, not a Noctra plugin repository")))
        }
    }
}

/// Fetches and reads a repository list of either kind.
pub async fn fetch_any(http: &Http, url: &str) -> Result<AnyIndex> {
    let body = fetch_text(http, url).await?;
    match serde_json::from_str::<RepoIndex>(&body) {
        Ok(index) => Ok(AnyIndex::Noctra(index)),
        Err(e) => match mihon::parse(&body, url) {
            Some(index) => Ok(AnyIndex::Mihon(index)),
            None => Err(CoreError::plugin(format!("invalid index at {url}: {e}"))),
        },
    }
}

/// Resolves what the user typed to a list that loads: `normalize_repo_url`'s guess,
/// or `index.min.json` next to it, where classic Mihon and Tachiyomi repositories keep theirs.
pub async fn locate(http: &Http, input: &str) -> Result<(String, AnyIndex)> {
    let url = normalize_repo_url(input)?;
    match fetch_any(http, &url).await {
        Ok(index) => Ok((url, index)),
        Err(first) => {
            let Some(min) = url.strip_suffix("/index.json").map(|b| format!("{b}/index.min.json")) else {
                return Err(first);
            };
            match fetch_any(http, &min).await {
                Ok(index) => Ok((min, index)),
                Err(_) => Err(first),
            }
        }
    }
}

/// The signing key a classic Mihon list publishes in `repo.json` next to its
/// `index.min.json`: the SHA-256 of its extensions' certificate, lowercase hex.
pub async fn fetch_signing_key(http: &Http, index_url: &str) -> Result<Option<String>> {
    #[derive(serde::Deserialize)]
    struct RepoJson {
        meta: Meta,
    }
    #[derive(serde::Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct Meta {
        signing_key_fingerprint: Option<String>,
    }
    let Ok(body) = fetch_text(http, &resolve(index_url, "repo.json")).await else { return Ok(None) };
    Ok(serde_json::from_str::<RepoJson>(&body)
        .ok()
        .and_then(|r| r.meta.signing_key_fingerprint)
        .map(|k| k.to_ascii_lowercase()))
}

/// The [`TemplateSites`] file a Noctra repository points to, if any.
pub async fn fetch_sites(http: &Http, index_url: &str, index: &RepoIndex) -> Result<TemplateSites> {
    let Some(path) = &index.sites else { return Ok(TemplateSites::default()) };
    let url = resolve(index_url, path);
    let body = fetch_text(http, &url).await?;
    serde_json::from_str(&body).map_err(|e| CoreError::plugin(format!("invalid site list at {url}: {e}")))
}

async fn fetch_text(http: &Http, url: &str) -> Result<String> {
    let res = http.client().get(url).header("Cache-Control", "no-cache").send().await?;
    if !res.status().is_success() {
        return Err(CoreError::Network { reason: format!("{url} returned {}", res.status()) });
    }
    Ok(res.text().await?)
}

pub async fn download_plugin(http: &Http, index_url: &str, entry: &RepoPluginEntry) -> Result<Vec<u8>> {
    let url = resolve(index_url, &entry.file);
    let res = http.client().get(&url).send().await?;
    if !res.status().is_success() {
        return Err(CoreError::Network { reason: format!("{url} returned {}", res.status()) });
    }
    let bytes = res.bytes().await?.to_vec();
    let actual = crate::net::hex_sha256(&bytes);
    if !actual.eq_ignore_ascii_case(&entry.sha256) {
        return Err(CoreError::plugin(format!(
            "{} failed its integrity check (expected sha256 {}, got {actual})",
            entry.name, entry.sha256
        )));
    }
    Ok(bytes)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn repo_urls() {
        let raw = "https://raw.githubusercontent.com/me/noctra/repo/index.json";
        assert_eq!(normalize_repo_url("me/noctra").unwrap(), raw);
        assert_eq!(normalize_repo_url("https://github.com/me/noctra/").unwrap(), raw);
        assert_eq!(normalize_repo_url("github.com/me/noctra").unwrap(), raw);
        assert_eq!(normalize_repo_url("https://www.github.com/me/noctra.git").unwrap(), raw);
        assert_eq!(normalize_repo_url("https://github.com/me/noctra/tree/main").unwrap(), raw);
        assert_eq!(normalize_repo_url("https://github.com/me/noctra#readme").unwrap(), raw);
        assert_eq!(
            normalize_repo_url("https://github.com/TRMNL/Noctra-Themes").unwrap(),
            "https://raw.githubusercontent.com/TRMNL/Noctra-Themes/repo/index.json"
        );
        assert_eq!(normalize_repo_url("https://x.dev/repo").unwrap(), "https://x.dev/repo/index.json");
        assert_eq!(normalize_repo_url("https://x.dev/i.json").unwrap(), "https://x.dev/i.json");
        assert!(normalize_repo_url("not a repo").is_err());
    }

    #[test]
    fn resolves_relative_paths() {
        let idx = "https://raw.githubusercontent.com/me/noctra/repo/index.json";
        assert_eq!(resolve(idx, "plugins/a.wasm"), "https://raw.githubusercontent.com/me/noctra/repo/plugins/a.wasm");
        assert_eq!(resolve(idx, "https://cdn/x.png"), "https://cdn/x.png");
    }
}
