//! AniList (GraphQL API v2) with the OAuth 2.0 implicit grant.
//!
//! AniList's code grant needs a client secret, which can't be kept in an app,
//! so mobile clients use the implicit grant: the redirect carries the access
//! token in the URL fragment (`#access_token=…&expires_in=…`). Tokens last about
//! a year and can't be refreshed, so an expired token means signing in again.
//! Register a client at <https://anilist.co/settings/developer> with the app's
//! redirect URI; AniList redirects there without a `redirect_uri` parameter.

use crate::db::{Database, now};
use crate::error::{CoreError, Result};
use crate::model::{Track, TrackSearchResult, TrackStatus, TrackerAccount};
use crate::net::Http;
use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use serde_json::json;
use std::sync::Arc;

pub const SERVICE: &str = "anilist";

const AUTH_URL: &str = "https://anilist.co/api/v2/oauth/authorize";
const API: &str = "https://graphql.anilist.co";

const KEY_TOKEN: &str = "anilist.token";
const KEY_PENDING: &str = "anilist.pending_auth";
const KEY_ACCOUNT: &str = "anilist.account";

#[derive(Serialize, Deserialize)]
struct Token {
    access_token: String,
    expires_at: i64,
}

#[derive(Serialize, Deserialize)]
struct PendingAuth {
    state: String,
}

#[derive(Serialize, Deserialize)]
struct StoredAccount {
    username: String,
    avatar_url: Option<String>,
}

#[derive(Deserialize)]
struct GqlResponse<T> {
    data: Option<T>,
    #[serde(default)]
    errors: Vec<GqlError>,
}

#[derive(Deserialize)]
struct GqlError {
    message: String,
    status: Option<u16>,
}

#[derive(Deserialize)]
struct ViewerData {
    #[serde(rename = "Viewer")]
    viewer: Viewer,
}

#[derive(Deserialize)]
struct Viewer {
    name: String,
    avatar: Option<Avatar>,
}

#[derive(Deserialize)]
struct Avatar {
    medium: Option<String>,
    large: Option<String>,
}

#[derive(Deserialize)]
struct SearchData {
    #[serde(rename = "Page")]
    page: SearchPage,
}

#[derive(Deserialize)]
struct SearchPage {
    media: Vec<Media>,
}

#[derive(Deserialize)]
struct MediaData {
    #[serde(rename = "Media")]
    media: Media,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Media {
    id: i64,
    title: Title,
    cover_image: Option<CoverImage>,
    chapters: Option<u32>,
    format: Option<String>,
    /// 0-100.
    average_score: Option<u32>,
    description: Option<String>,
    media_list_entry: Option<ListEntry>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Title {
    user_preferred: Option<String>,
    romaji: Option<String>,
    english: Option<String>,
}

impl Title {
    fn best(self) -> String {
        self.user_preferred.or(self.romaji).or(self.english).unwrap_or_default()
    }
}

#[derive(Deserialize)]
struct CoverImage {
    large: Option<String>,
    medium: Option<String>,
}

#[derive(Deserialize)]
struct ListEntry {
    status: Option<String>,
    /// Requested as `score(format: POINT_10)`, so 0-10 whatever the user's own format.
    score: Option<f64>,
    progress: Option<u32>,
}

const VIEWER_QUERY: &str = "query { Viewer { name avatar { medium large } } }";

const SEARCH_QUERY: &str = "query ($search: String) {
  Page(perPage: 20) {
    media(search: $search, type: MANGA) {
      id title { userPreferred romaji english } coverImage { large medium }
      chapters format averageScore description(asHtml: false)
    }
  }
}";

const MEDIA_QUERY: &str = "query ($id: Int) {
  Media(id: $id, type: MANGA) {
    id title { userPreferred romaji english } chapters
    mediaListEntry { status score(format: POINT_10) progress }
  }
}";

const SAVE_MUTATION: &str = "mutation ($mediaId: Int, $status: MediaListStatus, $scoreRaw: Int, $progress: Int) {
  SaveMediaListEntry(mediaId: $mediaId, status: $status, scoreRaw: $scoreRaw, progress: $progress) { id }
}";

pub struct AniList {
    db: Arc<Database>,
    http: Arc<Http>,
    client_id: String,
}

impl AniList {
    pub fn new(db: Arc<Database>, http: Arc<Http>, client_id: String) -> Self {
        Self { db, http, client_id }
    }

    pub fn is_configured(&self) -> bool {
        !self.client_id.trim().is_empty()
    }

    fn ensure_configured(&self) -> Result<()> {
        if self.is_configured() {
            Ok(())
        } else {
            Err(CoreError::tracker("AniList is not configured in this build (missing client ID)"))
        }
    }

    // ---- auth ----

    pub fn auth_url(&self) -> Result<String> {
        self.ensure_configured()?;
        let pending = PendingAuth { state: super::mal::random_token(24) };
        let url = url::Url::parse_with_params(
            AUTH_URL,
            &[("client_id", self.client_id.as_str()), ("response_type", "token"), ("state", pending.state.as_str())],
        )
        .map_err(|e| CoreError::tracker(e.to_string()))?;
        self.db.set_json(KEY_PENDING, &pending)?;
        Ok(url.into())
    }

    pub async fn finish_auth(&self, callback_url: &str) -> Result<TrackerAccount> {
        self.ensure_configured()?;
        let params = callback_params(callback_url)?;
        let param = |name: &str| params.iter().find(|(k, _)| k == name).map(|(_, v)| v.clone());
        if let Some(err) = param("error") {
            return Err(CoreError::tracker(format!("authorization denied: {err}")));
        }
        let access_token = param("access_token").ok_or_else(|| CoreError::tracker("callback has no access token"))?;
        let pending: PendingAuth =
            self.db.get_json(KEY_PENDING)?.ok_or_else(|| CoreError::tracker("no login in progress"))?;
        // Not sure AniList echoes `state` on the implicit grant, so only reject a mismatch.
        if param("state").is_some_and(|s| s != pending.state) {
            return Err(CoreError::tracker("login state mismatch; please try again"));
        }
        let expires_in = param("expires_in").and_then(|s| s.parse::<i64>().ok()).unwrap_or(365 * 24 * 3600);
        self.db.set_json(KEY_TOKEN, &Token { access_token, expires_at: now() + expires_in })?;
        self.db.delete_setting(KEY_PENDING)?;

        let data: ViewerData = self.graphql(VIEWER_QUERY, json!({})).await?;
        let v = data.viewer;
        let account = StoredAccount { username: v.name, avatar_url: v.avatar.and_then(|a| a.large.or(a.medium)) };
        self.db.set_json(KEY_ACCOUNT, &account)?;
        Ok(to_account(account))
    }

    pub fn account(&self) -> Result<Option<TrackerAccount>> {
        Ok(self.db.get_json::<StoredAccount>(KEY_ACCOUNT)?.map(to_account))
    }

    pub fn logout(&self) -> Result<()> {
        self.db.delete_setting(KEY_TOKEN)?;
        self.db.delete_setting(KEY_ACCOUNT)?;
        Ok(())
    }

    fn access_token(&self) -> Result<String> {
        let token: Token = self.db.get_json(KEY_TOKEN)?.ok_or_else(not_authenticated)?;
        if token.expires_at <= now() {
            return Err(not_authenticated());
        }
        Ok(token.access_token)
    }

    async fn graphql<T: DeserializeOwned>(&self, query: &str, variables: serde_json::Value) -> Result<T> {
        let token = self.access_token()?;
        let res = self
            .http
            .client()
            .post(API)
            .bearer_auth(token)
            .header("Accept", "application/json")
            .json(&json!({ "query": query, "variables": variables }))
            .send()
            .await?;
        let status = res.status();
        if status == reqwest::StatusCode::UNAUTHORIZED {
            return Err(not_authenticated());
        }
        if status == reqwest::StatusCode::TOO_MANY_REQUESTS {
            return Err(CoreError::tracker("AniList rate limit reached; try again in a minute"));
        }
        // GraphQL errors come back with a non-2xx status and a JSON body, so parse before checking it.
        let body = res.text().await?;
        let parsed: GqlResponse<T> = serde_json::from_str(&body).map_err(|e| {
            if status.is_success() {
                CoreError::tracker(format!("unexpected AniList response: {e}"))
            } else {
                CoreError::tracker(format!("AniList returned {status}: {body}"))
            }
        })?;
        if let Some(err) = parsed.errors.first() {
            if err.status == Some(401) || err.message.to_ascii_lowercase().contains("invalid token") {
                return Err(not_authenticated());
            }
            return Err(CoreError::tracker(format!("AniList: {}", err.message)));
        }
        parsed.data.ok_or_else(|| CoreError::tracker(format!("AniList returned {status} with no data")))
    }

    // ---- list operations ----

    pub async fn search(&self, query: &str) -> Result<Vec<TrackSearchResult>> {
        let q = query.trim();
        if q.is_empty() {
            return Ok(Vec::new());
        }
        let data: SearchData = self.graphql(SEARCH_QUERY, json!({ "search": q })).await?;
        Ok(data
            .page
            .media
            .into_iter()
            .map(|m| TrackSearchResult {
                remote_id: m.id,
                title: m.title.best(),
                cover_url: m.cover_image.and_then(|c| c.large.or(c.medium)),
                total_chapters: m.chapters.filter(|n| *n > 0),
                media_type: m.format.map(|f| format_label(&f)),
                score: m.average_score.map(|s| f64::from(s) / 10.0),
                summary: m.description.map(|d| strip_html(&d)),
            })
            .collect())
    }

    pub async fn bind(&self, manga_id: i64, remote_id: i64) -> Result<Track> {
        let data: MediaData = self.graphql(MEDIA_QUERY, json!({ "id": remote_id })).await?;
        let media = data.media;
        let local_read = self.db.max_read_number(manga_id)?.map_or(0, |n| n.floor() as u32);
        let remote = media.media_list_entry;
        let remote_read = remote.as_ref().and_then(|e| e.progress).unwrap_or(0);
        let status =
            remote.as_ref().and_then(|e| e.status.as_deref()).map(status_from_anilist).unwrap_or(TrackStatus::Reading);

        let track = Track {
            manga_id,
            service: SERVICE.into(),
            remote_id,
            title: media.title.best(),
            status,
            score: remote.as_ref().and_then(|e| e.score).map_or(0, |s| s.round().clamp(0.0, 10.0) as u32),
            chapters_read: local_read.max(remote_read),
            total_chapters: media.chapters.filter(|n| *n > 0),
            remote_url: remote_url(remote_id),
        };
        self.push(&track).await?;
        self.db.save_track(&track)?;
        Ok(track)
    }

    pub fn local_track(&self, manga_id: i64) -> Result<Option<Track>> {
        Ok(self.db.track(manga_id, SERVICE)?.map(|row| {
            let url = remote_url(row.remote_id);
            row.into_track(url)
        }))
    }

    pub async fn update(&self, manga_id: i64, status: TrackStatus, score: u32, chapters_read: u32) -> Result<Track> {
        let mut track = self.local_track(manga_id)?.ok_or_else(|| CoreError::not_found("tracker link"))?;
        track.status = status;
        track.score = score.min(10);
        track.chapters_read = match track.total_chapters {
            Some(total) => chapters_read.min(total),
            None => chapters_read,
        };
        self.push(&track).await?;
        self.db.save_track(&track)?;
        Ok(track)
    }

    pub fn unbind(&self, manga_id: i64) -> Result<()> {
        self.db.delete_track(manga_id, SERVICE)
    }

    /// Raises the remote chapter count to the local one after reading.
    pub async fn sync_progress(&self, manga_id: i64) -> Result<()> {
        let Some(mut track) = self.local_track(manga_id)? else { return Ok(()) };
        let local = self.db.max_read_number(manga_id)?.map_or(0, |n| n.floor() as u32);
        if local <= track.chapters_read {
            return Ok(());
        }
        track.chapters_read = local;
        if track.status == TrackStatus::PlanToRead || track.status == TrackStatus::OnHold {
            track.status = TrackStatus::Reading;
        }
        if track.total_chapters.is_some_and(|total| local >= total) {
            track.status = TrackStatus::Completed;
        }
        self.push(&track).await?;
        self.db.save_track(&track)?;
        Ok(())
    }

    async fn push(&self, t: &Track) -> Result<()> {
        // `scoreRaw` is always 0-100, independent of the user's chosen score format.
        let vars = json!({
            "mediaId": t.remote_id,
            "status": status_to_anilist(t.status),
            "scoreRaw": t.score * 10,
            "progress": t.chapters_read,
        });
        self.graphql::<serde_json::Value>(SAVE_MUTATION, vars).await.map(|_| ())
    }
}

/// Key/value pairs from the redirect's fragment (implicit grant) and query (errors).
fn callback_params(callback_url: &str) -> Result<Vec<(String, String)>> {
    let url = url::Url::parse(callback_url).map_err(|e| CoreError::tracker(format!("bad callback: {e}")))?;
    let mut params: Vec<(String, String)> = url.query_pairs().into_owned().collect();
    if let Some(fragment) = url.fragment() {
        params.extend(url::form_urlencoded::parse(fragment.as_bytes()).into_owned());
    }
    Ok(params)
}

fn not_authenticated() -> CoreError {
    CoreError::NotAuthenticated { service: "AniList".into() }
}

fn to_account(a: StoredAccount) -> TrackerAccount {
    TrackerAccount { service: SERVICE.into(), username: a.username, avatar_url: a.avatar_url }
}

fn remote_url(id: i64) -> String {
    format!("https://anilist.co/manga/{id}")
}

fn status_to_anilist(s: TrackStatus) -> &'static str {
    match s {
        TrackStatus::Reading => "CURRENT",
        TrackStatus::Completed => "COMPLETED",
        TrackStatus::OnHold => "PAUSED",
        TrackStatus::Dropped => "DROPPED",
        TrackStatus::PlanToRead => "PLANNING",
    }
}

fn status_from_anilist(s: &str) -> TrackStatus {
    match s {
        "COMPLETED" => TrackStatus::Completed,
        "PAUSED" => TrackStatus::OnHold,
        "DROPPED" => TrackStatus::Dropped,
        "PLANNING" => TrackStatus::PlanToRead,
        // CURRENT and REPEATING (rereading) both count as reading.
        _ => TrackStatus::Reading,
    }
}

/// `MANGA` → `Manga`, `ONE_SHOT` → `One shot`.
fn format_label(f: &str) -> String {
    let lower = f.replace('_', " ").to_lowercase();
    let mut chars = lower.chars();
    chars.next().map(|c| c.to_uppercase().chain(chars).collect()).unwrap_or_default()
}

/// AniList descriptions contain `<br>` and `<i>` even with `asHtml: false`.
fn strip_html(s: &str) -> String {
    let s = s.replace("<br>", "\n").replace("<br/>", "\n").replace("<br />", "\n");
    let mut out = String::with_capacity(s.len());
    let mut in_tag = false;
    for c in s.chars() {
        match c {
            '<' => in_tag = true,
            '>' if in_tag => in_tag = false,
            _ if !in_tag => out.push(c),
            _ => {}
        }
    }
    out.trim().to_owned()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn anilist() -> AniList {
        let db = Arc::new(Database::in_memory().unwrap());
        let dir = tempfile::tempdir().unwrap();
        let http = Arc::new(Http::new("test", crate::net::DiskCache::new(dir.path()).unwrap()).unwrap());
        AniList::new(db, http, "4321".into())
    }

    #[test]
    fn status_mapping_round_trips() {
        for s in [
            TrackStatus::Reading,
            TrackStatus::Completed,
            TrackStatus::OnHold,
            TrackStatus::Dropped,
            TrackStatus::PlanToRead,
        ] {
            assert_eq!(status_from_anilist(status_to_anilist(s)), s);
        }
        assert_eq!(status_from_anilist("REPEATING"), TrackStatus::Reading);
    }

    #[test]
    fn auth_url_uses_implicit_grant() {
        let url = url::Url::parse(&anilist().auth_url().unwrap()).unwrap();
        let q: std::collections::HashMap<_, _> = url.query_pairs().into_owned().collect();
        assert_eq!(q["client_id"], "4321");
        assert_eq!(q["response_type"], "token");
        assert!(!q.contains_key("redirect_uri"));
    }

    #[test]
    fn callback_reads_fragment_and_query() {
        let p = callback_params("noctra://anilist-auth#access_token=abc.def&token_type=Bearer&expires_in=31536000")
            .unwrap();
        assert!(p.contains(&("access_token".into(), "abc.def".into())));
        assert!(p.contains(&("expires_in".into(), "31536000".into())));
        let p = callback_params("noctra://anilist-auth?error=access_denied").unwrap();
        assert_eq!(p, vec![("error".to_owned(), "access_denied".to_owned())]);
    }

    #[test]
    fn signed_out_calls_report_not_authenticated() {
        assert!(matches!(anilist().access_token(), Err(CoreError::NotAuthenticated { .. })));
    }

    #[test]
    fn helpers() {
        assert_eq!(format_label("ONE_SHOT"), "One shot");
        assert_eq!(format_label("MANGA"), "Manga");
        assert_eq!(strip_html("A <i>tale</i>.<br><br>More"), "A tale.\n\nMore");
    }
}
