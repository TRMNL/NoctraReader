//! MyAnimeList (API v2) with OAuth 2.0 + PKCE.
//!
//! MAL only supports the `plain` PKCE method, so the verifier is sent as the
//! challenge. Tokens are stored in the database and refreshed automatically.
//! Register a client at <https://myanimelist.net/apiconfig> (App type: Android)
//! with the app's redirect URI.

use crate::db::{Database, now};
use crate::error::{CoreError, Result};
use crate::model::{Track, TrackSearchResult, TrackStatus, TrackerAccount};
use crate::net::Http;
use serde::{Deserialize, Serialize};
use std::sync::Arc;
use tokio::sync::Mutex;

pub const SERVICE: &str = "myanimelist";

const AUTH_URL: &str = "https://myanimelist.net/v1/oauth2/authorize";
const TOKEN_URL: &str = "https://myanimelist.net/v1/oauth2/token";
const API: &str = "https://api.myanimelist.net/v2";

const KEY_TOKENS: &str = "mal.tokens";
const KEY_PENDING: &str = "mal.pending_auth";
const KEY_ACCOUNT: &str = "mal.account";

#[derive(Serialize, Deserialize, Clone)]
struct Tokens {
    access_token: String,
    refresh_token: String,
    expires_at: i64,
}

#[derive(Serialize, Deserialize)]
struct PendingAuth {
    verifier: String,
    state: String,
}

#[derive(Serialize, Deserialize)]
struct StoredAccount {
    username: String,
    avatar_url: Option<String>,
}

#[derive(Deserialize)]
struct TokenResponse {
    access_token: String,
    refresh_token: String,
    expires_in: i64,
}

#[derive(Deserialize)]
struct UserResponse {
    name: String,
    picture: Option<String>,
}

#[derive(Deserialize)]
struct SearchResponse {
    data: Vec<SearchNode>,
}

#[derive(Deserialize)]
struct SearchNode {
    node: MangaNode,
}

#[derive(Deserialize)]
struct Picture {
    medium: Option<String>,
    large: Option<String>,
}

#[derive(Deserialize)]
struct MangaNode {
    id: i64,
    title: String,
    main_picture: Option<Picture>,
    num_chapters: Option<u32>,
    media_type: Option<String>,
    mean: Option<f64>,
    synopsis: Option<String>,
    my_list_status: Option<ListStatus>,
}

#[derive(Deserialize)]
struct ListStatus {
    status: Option<String>,
    score: Option<u32>,
    num_chapters_read: Option<u32>,
}

pub struct MyAnimeList {
    db: Arc<Database>,
    http: Arc<Http>,
    client_id: String,
    redirect_uri: String,
    /// Serialises token refreshes so parallel calls don't race on a single-use refresh token.
    refresh_lock: Mutex<()>,
}

impl MyAnimeList {
    pub fn new(db: Arc<Database>, http: Arc<Http>, client_id: String, redirect_uri: String) -> Self {
        Self { db, http, client_id, redirect_uri, refresh_lock: Mutex::new(()) }
    }

    pub fn is_configured(&self) -> bool {
        !self.client_id.trim().is_empty()
    }

    fn ensure_configured(&self) -> Result<()> {
        if self.is_configured() {
            Ok(())
        } else {
            Err(CoreError::tracker("MyAnimeList is not configured in this build (missing client ID)"))
        }
    }

    // ---- auth ----

    /// URL to open in a browser tab. The redirect comes back to the app, which
    /// passes it to [`Self::finish_auth`].
    pub fn auth_url(&self) -> Result<String> {
        self.ensure_configured()?;
        let pending = PendingAuth { verifier: random_token(96), state: random_token(24) };
        let url = url::Url::parse_with_params(
            AUTH_URL,
            &[
                ("response_type", "code"),
                ("client_id", self.client_id.as_str()),
                ("code_challenge", pending.verifier.as_str()),
                ("code_challenge_method", "plain"),
                ("state", pending.state.as_str()),
                ("redirect_uri", self.redirect_uri.as_str()),
            ],
        )
        .map_err(|e| CoreError::tracker(e.to_string()))?;
        self.db.set_json(KEY_PENDING, &pending)?;
        Ok(url.into())
    }

    pub async fn finish_auth(&self, callback_url: &str) -> Result<TrackerAccount> {
        self.ensure_configured()?;
        let url = url::Url::parse(callback_url).map_err(|e| CoreError::tracker(format!("bad callback: {e}")))?;
        let param = |name: &str| url.query_pairs().find(|(k, _)| k == name).map(|(_, v)| v.into_owned());
        if let Some(err) = param("error") {
            return Err(CoreError::tracker(format!("authorization denied: {err}")));
        }
        let code = param("code").ok_or_else(|| CoreError::tracker("callback has no authorization code"))?;
        let pending: PendingAuth =
            self.db.get_json(KEY_PENDING)?.ok_or_else(|| CoreError::tracker("no login in progress"))?;
        if param("state").as_deref() != Some(pending.state.as_str()) {
            return Err(CoreError::tracker("login state mismatch; please try again"));
        }

        let tokens = self
            .token_request(&[
                ("client_id", self.client_id.as_str()),
                ("grant_type", "authorization_code"),
                ("code", code.as_str()),
                ("code_verifier", pending.verifier.as_str()),
                ("redirect_uri", self.redirect_uri.as_str()),
            ])
            .await?;
        self.db.set_json(KEY_TOKENS, &tokens)?;
        self.db.delete_setting(KEY_PENDING)?;

        let user: UserResponse = self.api_get(&format!("{API}/users/@me?fields=picture")).await?;
        let account = StoredAccount { username: user.name, avatar_url: user.picture };
        self.db.set_json(KEY_ACCOUNT, &account)?;
        Ok(to_account(account))
    }

    pub fn account(&self) -> Result<Option<TrackerAccount>> {
        Ok(self.db.get_json::<StoredAccount>(KEY_ACCOUNT)?.map(to_account))
    }

    pub fn logout(&self) -> Result<()> {
        self.db.delete_setting(KEY_TOKENS)?;
        self.db.delete_setting(KEY_ACCOUNT)?;
        Ok(())
    }

    async fn token_request(&self, form: &[(&str, &str)]) -> Result<Tokens> {
        let res = self.http.client().post(TOKEN_URL).form(form).send().await?;
        let status = res.status();
        if !status.is_success() {
            let body = res.text().await.unwrap_or_default();
            return Err(CoreError::tracker(format!("token request failed ({status}): {body}")));
        }
        let t: TokenResponse = res.json().await.map_err(|e| CoreError::tracker(e.to_string()))?;
        Ok(Tokens { access_token: t.access_token, refresh_token: t.refresh_token, expires_at: now() + t.expires_in })
    }

    async fn access_token(&self) -> Result<String> {
        let _guard = self.refresh_lock.lock().await;
        let tokens: Tokens = self
            .db
            .get_json(KEY_TOKENS)?
            .ok_or_else(|| CoreError::NotAuthenticated { service: "MyAnimeList".into() })?;
        if tokens.expires_at - 120 > now() {
            return Ok(tokens.access_token);
        }
        let refreshed = self
            .token_request(&[
                ("client_id", self.client_id.as_str()),
                ("grant_type", "refresh_token"),
                ("refresh_token", tokens.refresh_token.as_str()),
            ])
            .await
            .map_err(|e| {
                log::warn!("MAL token refresh failed: {e}");
                CoreError::NotAuthenticated { service: "MyAnimeList".into() }
            })?;
        self.db.set_json(KEY_TOKENS, &refreshed)?;
        Ok(refreshed.access_token)
    }

    async fn api_get<T: serde::de::DeserializeOwned>(&self, url: &str) -> Result<T> {
        let token = self.access_token().await?;
        let res = self.http.client().get(url).bearer_auth(token).send().await?;
        decode(res).await
    }

    // ---- list operations ----

    pub async fn search(&self, query: &str) -> Result<Vec<TrackSearchResult>> {
        // MAL rejects queries shorter than 3 or longer than 64 characters.
        let q: String = query.trim().chars().take(64).collect();
        if q.chars().count() < 3 {
            return Ok(Vec::new());
        }
        let url = url::Url::parse_with_params(
            &format!("{API}/manga"),
            &[("q", q.as_str()), ("limit", "20"), ("fields", "num_chapters,media_type,mean,synopsis")],
        )
        .map_err(|e| CoreError::tracker(e.to_string()))?;
        let res: SearchResponse = self.api_get(url.as_str()).await?;
        Ok(res
            .data
            .into_iter()
            .map(|n| {
                let m = n.node;
                TrackSearchResult {
                    remote_id: m.id,
                    title: m.title,
                    cover_url: m.main_picture.and_then(|p| p.large.or(p.medium)),
                    total_chapters: m.num_chapters.filter(|n| *n > 0),
                    media_type: m.media_type,
                    score: m.mean,
                    summary: m.synopsis,
                }
            })
            .collect())
    }

    /// Links a library entry to a MAL entry, merging the remote list status with local progress.
    pub async fn bind(&self, manga_id: i64, remote_id: i64) -> Result<Track> {
        let node: MangaNode =
            self.api_get(&format!("{API}/manga/{remote_id}?fields=num_chapters,my_list_status")).await?;
        let local_read = self.db.max_read_number(manga_id)?.map_or(0, |n| n.floor() as u32);
        let remote = node.my_list_status;
        let remote_read = remote.as_ref().and_then(|s| s.num_chapters_read).unwrap_or(0);
        let status =
            remote.as_ref().and_then(|s| s.status.as_deref()).map(status_from_mal).unwrap_or(TrackStatus::Reading);

        let track = Track {
            manga_id,
            service: SERVICE.into(),
            remote_id,
            title: node.title,
            status,
            score: remote.as_ref().and_then(|s| s.score).unwrap_or(0),
            chapters_read: local_read.max(remote_read),
            total_chapters: node.num_chapters.filter(|n| *n > 0),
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
        let token = self.access_token().await?;
        let score = t.score.to_string();
        let chapters = t.chapters_read.to_string();
        let res = self
            .http
            .client()
            .patch(format!("{API}/manga/{}/my_list_status", t.remote_id))
            .bearer_auth(token)
            .form(&[("status", status_to_mal(t.status)), ("score", &score), ("num_chapters_read", &chapters)])
            .send()
            .await?;
        decode::<serde_json::Value>(res).await.map(|_| ())
    }
}

async fn decode<T: serde::de::DeserializeOwned>(res: reqwest::Response) -> Result<T> {
    let status = res.status();
    if status == reqwest::StatusCode::UNAUTHORIZED {
        return Err(CoreError::NotAuthenticated { service: "MyAnimeList".into() });
    }
    if !status.is_success() {
        let body = res.text().await.unwrap_or_default();
        return Err(CoreError::tracker(format!("MyAnimeList returned {status}: {body}")));
    }
    res.json().await.map_err(|e| CoreError::tracker(format!("unexpected MyAnimeList response: {e}")))
}

fn to_account(a: StoredAccount) -> TrackerAccount {
    TrackerAccount { service: SERVICE.into(), username: a.username, avatar_url: a.avatar_url }
}

fn remote_url(id: i64) -> String {
    format!("https://myanimelist.net/manga/{id}")
}

fn status_to_mal(s: TrackStatus) -> &'static str {
    match s {
        TrackStatus::Reading => "reading",
        TrackStatus::Completed => "completed",
        TrackStatus::OnHold => "on_hold",
        TrackStatus::Dropped => "dropped",
        TrackStatus::PlanToRead => "plan_to_read",
    }
}

fn status_from_mal(s: &str) -> TrackStatus {
    TrackStatus::parse(s)
}

/// URL-safe random string from the OS CSPRNG (PKCE allows 43-128 chars of `[A-Za-z0-9-._~]`).
pub(super) fn random_token(len: usize) -> String {
    const ALPHABET: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~";
    let mut bytes = vec![0u8; len];
    getrandom::fill(&mut bytes).expect("OS random source available");
    // 256 % 66 != 0 gives a tiny bias, irrelevant for a one-time verifier.
    bytes.iter().map(|b| ALPHABET[*b as usize % ALPHABET.len()] as char).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pkce_tokens_are_valid() {
        let t = random_token(96);
        assert_eq!(t.len(), 96);
        assert!(t.bytes().all(|b| b.is_ascii_alphanumeric() || b"-._~".contains(&b)));
        assert_ne!(random_token(32), random_token(32));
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
            assert_eq!(status_from_mal(status_to_mal(s)), s);
        }
    }

    #[test]
    fn auth_url_contains_pkce_params() {
        let db = Arc::new(Database::in_memory().unwrap());
        let dir = tempfile::tempdir().unwrap();
        let http = Arc::new(Http::new("test", crate::net::DiskCache::new(dir.path()).unwrap()).unwrap());
        let mal = MyAnimeList::new(db, http, "client123".into(), "noctra://mal-auth".into());
        let url = url::Url::parse(&mal.auth_url().unwrap()).unwrap();
        let q: std::collections::HashMap<_, _> = url.query_pairs().into_owned().collect();
        assert_eq!(q["client_id"], "client123");
        assert_eq!(q["code_challenge_method"], "plain");
        assert_eq!(q["redirect_uri"], "noctra://mal-auth");
        assert_eq!(q["code_challenge"].len(), 96);
    }
}
