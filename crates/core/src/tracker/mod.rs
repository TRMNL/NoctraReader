//! External list trackers.
//!
//! Each tracker is a module with the same shape (login, search, bind, update).
//! [`Trackers`] dispatches by service id, so adding AniList or Kitsu means
//! adding a module and a match arm, with no change to the API surface.

pub mod mal;

use crate::db::Database;
use crate::error::{CoreError, Result};
use crate::model::{Track, TrackSearchResult, TrackStatus, TrackerAccount};
use crate::net::Http;
use std::sync::Arc;

pub struct Trackers {
    pub mal: mal::MyAnimeList,
}

impl Trackers {
    pub fn new(db: Arc<Database>, http: Arc<Http>, mal_client_id: String, mal_redirect: String) -> Self {
        Self { mal: mal::MyAnimeList::new(db, http, mal_client_id, mal_redirect) }
    }

    fn get(&self, service: &str) -> Result<&mal::MyAnimeList> {
        match service {
            mal::SERVICE => Ok(&self.mal),
            other => Err(CoreError::tracker(format!("unknown tracker '{other}'"))),
        }
    }

    pub fn services(&self) -> Vec<String> {
        if self.mal.is_configured() { vec![mal::SERVICE.to_owned()] } else { Vec::new() }
    }

    pub fn auth_url(&self, service: &str) -> Result<String> {
        self.get(service)?.auth_url()
    }

    pub async fn finish_auth(&self, service: &str, callback_url: &str) -> Result<TrackerAccount> {
        self.get(service)?.finish_auth(callback_url).await
    }

    pub fn account(&self, service: &str) -> Result<Option<TrackerAccount>> {
        self.get(service)?.account()
    }

    pub fn logout(&self, service: &str) -> Result<()> {
        self.get(service)?.logout()
    }

    pub async fn search(&self, service: &str, query: &str) -> Result<Vec<TrackSearchResult>> {
        self.get(service)?.search(query).await
    }

    pub async fn bind(&self, service: &str, manga_id: i64, remote_id: i64) -> Result<Track> {
        self.get(service)?.bind(manga_id, remote_id).await
    }

    pub fn track(&self, service: &str, manga_id: i64) -> Result<Option<Track>> {
        self.get(service)?.local_track(manga_id)
    }

    pub async fn update(
        &self,
        service: &str,
        manga_id: i64,
        status: TrackStatus,
        score: u32,
        chapters_read: u32,
    ) -> Result<Track> {
        self.get(service)?.update(manga_id, status, score, chapters_read).await
    }

    pub fn unbind(&self, service: &str, manga_id: i64) -> Result<()> {
        self.get(service)?.unbind(manga_id)
    }

    /// Pushes local reading progress to every tracker bound to `manga_id`.
    /// Failures are logged, never surfaced: reading must not depend on the network.
    pub async fn sync_progress(&self, manga_id: i64) {
        if let Err(e) = self.mal.sync_progress(manga_id).await {
            log::warn!("MyAnimeList sync failed for manga {manga_id}: {e}");
        }
    }
}
