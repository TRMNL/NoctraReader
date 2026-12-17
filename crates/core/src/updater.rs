//! App self-update from GitHub Releases.
//!
//! The newest non-draft, non-prerelease release is compared with the
//! installed version. With nightly builds turned on, prereleases (the
//! `vX.Y.Z-nightly.N` builds of the `nightly` branch) count too, so the app
//! moves to the newest nightly, and back to a stable release once one is newer. Its `.apk` asset is downloaded to a path the app picks,
//! and the app hands that file to the Android package installer.
//!
//! GitHub's API allows 60 unauthenticated requests an hour per network, which
//! a household can use up. When it refuses, the check falls back to the
//! public release page (not rate limited), whose `latest` link redirects to
//! the newest tag; the APK name follows the release workflow's pattern.

use crate::error::{CoreError, Result};
use crate::model::{DownloadProgress, UpdateInfo};
use crate::net::Http;
use crate::plugins::is_newer;
use serde::Deserialize;
use std::io::Write;
use std::path::Path;

#[derive(Deserialize)]
struct Release {
    tag_name: String,
    name: Option<String>,
    body: Option<String>,
    html_url: String,
    published_at: Option<String>,
    #[serde(default)]
    draft: bool,
    #[serde(default)]
    prerelease: bool,
    assets: Vec<Asset>,
}

#[derive(Deserialize)]
struct Asset {
    name: String,
    browser_download_url: String,
    size: u64,
}

pub async fn check(http: &Http, repo: &str, current_version: &str, nightly: bool) -> Result<Option<UpdateInfo>> {
    let url = if nightly {
        // Newest first; nightly releases are pruned, so a page covers them all.
        format!("https://api.github.com/repos/{repo}/releases?per_page=30")
    } else {
        format!("https://api.github.com/repos/{repo}/releases/latest")
    };
    let res = http
        .client()
        .get(&url)
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2022-11-28")
        .send()
        .await?;
    match res.status().as_u16() {
        404 => return Ok(None), // no releases yet
        403 | 429 => return check_release_page(http, repo, current_version).await,
        s if !(200..300).contains(&s) => {
            return Err(CoreError::Network { reason: format!("GitHub returned {s}") });
        }
        _ => {}
    }
    if nightly {
        let releases: Vec<Release> = res.json().await?;
        return Ok(newest(releases).and_then(|r| select_update(r, current_version, true)));
    }
    let release: Release = res.json().await?;
    Ok(select_update(release, current_version, false))
}

/// The newest non-draft release by version, prereleases included.
fn newest(releases: Vec<Release>) -> Option<Release> {
    releases.into_iter().filter(|r| !r.draft).reduce(|best, r| {
        if is_newer(r.tag_name.trim_start_matches('v'), best.tag_name.trim_start_matches('v')) { r } else { best }
    })
}

/// The fallback: `/releases/latest` on github.com redirects to `/releases/tag/<tag>`.
async fn check_release_page(http: &Http, repo: &str, current_version: &str) -> Result<Option<UpdateInfo>> {
    let res = http.client().get(format!("https://github.com/{repo}/releases/latest")).send().await?;
    if res.status().as_u16() == 404 {
        return Ok(None);
    }
    if !res.status().is_success() {
        return Err(CoreError::Network { reason: format!("GitHub returned {}", res.status()) });
    }
    let page_url = res.url().to_string();
    Ok(update_from_tag_url(repo, &page_url, current_version))
}

fn update_from_tag_url(repo: &str, page_url: &str, current_version: &str) -> Option<UpdateInfo> {
    let tag = page_url.split("/releases/tag/").nth(1)?.split(['?', '#', '/']).next()?;
    let version = tag.trim_start_matches('v').to_owned();
    if version.is_empty() || !is_newer(&version, current_version) {
        return None;
    }
    Some(UpdateInfo {
        download_url: format!("https://github.com/{repo}/releases/download/{tag}/noctra-{version}-universal.apk"),
        notes: String::new(),
        published_at: None,
        size_bytes: 0,
        page_url: page_url.to_owned(),
        version,
    })
}

fn select_update(release: Release, current_version: &str, allow_prerelease: bool) -> Option<UpdateInfo> {
    if release.draft || (release.prerelease && !allow_prerelease) {
        return None;
    }
    let version = release.tag_name.trim_start_matches('v').to_owned();
    if !is_newer(&version, current_version) {
        return None;
    }
    let apks: Vec<&Asset> = release.assets.iter().filter(|a| a.name.to_ascii_lowercase().ends_with(".apk")).collect();
    let asset = apks.iter().find(|a| a.name.to_ascii_lowercase().contains("universal")).or_else(|| apks.first())?;
    Some(UpdateInfo {
        version,
        notes: release.body.or(release.name).unwrap_or_default(),
        published_at: release.published_at,
        download_url: asset.browser_download_url.clone(),
        size_bytes: asset.size,
        page_url: release.html_url,
    })
}

/// Streams the APK to `dest`, reporting progress, then atomically moves it into place.
pub async fn download(http: &Http, info: &UpdateInfo, dest: &Path, progress: &dyn DownloadProgress) -> Result<()> {
    if let Some(parent) = dest.parent() {
        std::fs::create_dir_all(parent)?;
    }
    let mut res = http.client().get(&info.download_url).send().await?;
    if !res.status().is_success() {
        return Err(CoreError::Network { reason: format!("download failed with {}", res.status()) });
    }
    let total = res.content_length().unwrap_or(info.size_bytes);
    let tmp = dest.with_extension("part");
    let mut file = std::fs::File::create(&tmp)?;
    let mut downloaded = 0u64;
    progress.on_progress(0, total);
    while let Some(chunk) = res.chunk().await? {
        file.write_all(&chunk)?;
        downloaded += chunk.len() as u64;
        progress.on_progress(downloaded, total);
    }
    file.sync_all()?;
    drop(file);
    if total > 0 && downloaded != total {
        let _ = std::fs::remove_file(&tmp);
        return Err(CoreError::Network { reason: format!("download incomplete ({downloaded} of {total} bytes)") });
    }
    std::fs::rename(&tmp, dest)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn release(tag: &str, assets: &[&str]) -> Release {
        Release {
            tag_name: tag.into(),
            name: Some("Release".into()),
            body: Some("Notes".into()),
            html_url: "https://github.com/o/r/releases/tag/x".into(),
            published_at: None,
            draft: false,
            prerelease: false,
            assets: assets
                .iter()
                .map(|n| Asset { name: (*n).into(), browser_download_url: format!("https://dl/{n}"), size: 10 })
                .collect(),
        }
    }

    #[test]
    fn picks_newer_universal_apk() {
        let r = release("v1.2.0", &["noctra-1.2.0-arm64-v8a.apk", "noctra-1.2.0-universal.apk", "checksums.txt"]);
        let u = select_update(r, "1.1.9", false).unwrap();
        assert_eq!(u.version, "1.2.0");
        assert_eq!(u.download_url, "https://dl/noctra-1.2.0-universal.apk");
        assert_eq!(u.notes, "Notes");
    }

    #[test]
    fn release_page_fallback() {
        let u = update_from_tag_url("o/r", "https://github.com/o/r/releases/tag/v0.4.0", "0.3.3").unwrap();
        assert_eq!(u.version, "0.4.0");
        assert_eq!(u.download_url, "https://github.com/o/r/releases/download/v0.4.0/noctra-0.4.0-universal.apk");
        assert!(update_from_tag_url("o/r", "https://github.com/o/r/releases/tag/v0.3.3", "0.3.3").is_none());
        // No releases: the redirect lands on the releases list.
        assert!(update_from_tag_url("o/r", "https://github.com/o/r/releases", "0.3.3").is_none());
    }

    #[test]
    fn ignores_same_or_older_and_missing_apk() {
        assert!(select_update(release("v1.0.0", &["a.apk"]), "1.0.0", false).is_none());
        assert!(select_update(release("v0.9.0", &["a.apk"]), "1.0.0", false).is_none());
        assert!(select_update(release("v2.0.0", &["notes.txt"]), "1.0.0", false).is_none());
        let mut pre = release("v3.0.0", &["a.apk"]);
        pre.prerelease = true;
        assert!(select_update(pre, "1.0.0", false).is_none());
    }

    fn nightly(tag: &str) -> Release {
        let mut r = release(tag, &["noctra-universal.apk"]);
        r.prerelease = true;
        r
    }

    #[test]
    fn nightly_channel_picks_newest_build() {
        let list = vec![nightly("v0.3.6-nightly.9"), nightly("v0.3.6-nightly.12"), release("v0.3.5", &["a.apk"])];
        let u = select_update(newest(list).unwrap(), "0.3.5", true).unwrap();
        assert_eq!(u.version, "0.3.6-nightly.12");
        // Already on the newest nightly.
        let list = vec![nightly("v0.3.6-nightly.12"), release("v0.3.5", &["a.apk"])];
        assert!(select_update(newest(list).unwrap(), "0.3.6-nightly.12", true).is_none());
    }

    #[test]
    fn nightly_moves_to_stable_once_released() {
        let list = vec![nightly("v0.3.6-nightly.12"), release("v0.3.6", &["a.apk"])];
        let u = select_update(newest(list).unwrap(), "0.3.6-nightly.12", true).unwrap();
        assert_eq!(u.version, "0.3.6");
        // With nightly builds off, a nightly user still gets the stable release.
        assert!(select_update(release("v0.3.6", &["a.apk"]), "0.3.6-nightly.12", false).is_some());
    }
}
