//! External list trackers.
//!
//! Each tracker is a module with the same shape (login, search, bind, update).
//! [`Trackers`] dispatches by service id, so adding another tracker (Kitsu,
//! MangaUpdates) means adding a module and a match arm in `dispatch!`, with
//! no change to the API surface.

pub mod anilist;
pub mod mal;

use crate::db::Database;
use crate::error::{CoreError, Result};
use crate::model::{Track, TrackSearchResult, TrackStatus, TrackerAccount};
use crate::net::Http;
use std::sync::Arc;

pub struct Trackers {
    pub mal: mal::MyAnimeList,
    pub anilist: anilist::AniList,
}

/// Calls the same method on whichever tracker `service` names.
macro_rules! dispatch {
    ($self:ident, $service:expr, |$t:ident| $call:expr) => {
        match $service {
            mal::SERVICE => {
                let $t = &$self.mal;
                $call
            }
            anilist::SERVICE => {
                let $t = &$self.anilist;
                $call
            }
            other => Err(CoreError::tracker(format!("unknown tracker '{other}'"))),
        }
    };
}

impl Trackers {
    pub fn new(
        db: Arc<Database>,
        http: Arc<Http>,
        mal_client_id: String,
        mal_redirect: String,
        anilist_client_id: String,
    ) -> Self {
        Self {
            mal: mal::MyAnimeList::new(db.clone(), http.clone(), mal_client_id, mal_redirect),
            anilist: anilist::AniList::new(db, http, anilist_client_id),
        }
    }

    /// Configured services, in the order the app should list them.
    pub fn services(&self) -> Vec<String> {
        let mut out = Vec::new();
        if self.mal.is_configured() {
            out.push(mal::SERVICE.to_owned());
        }
        if self.anilist.is_configured() {
            out.push(anilist::SERVICE.to_owned());
        }
        out
    }

    pub fn auth_url(&self, service: &str) -> Result<String> {
        dispatch!(self, service, |t| t.auth_url())
    }

    pub async fn finish_auth(&self, service: &str, callback_url: &str) -> Result<TrackerAccount> {
        dispatch!(self, service, |t| t.finish_auth(callback_url).await)
    }

    pub fn account(&self, service: &str) -> Result<Option<TrackerAccount>> {
        dispatch!(self, service, |t| t.account())
    }

    pub fn logout(&self, service: &str) -> Result<()> {
        dispatch!(self, service, |t| t.logout())
    }

    pub async fn search(&self, service: &str, query: &str) -> Result<Vec<TrackSearchResult>> {
        dispatch!(self, service, |t| t.search(query).await)
    }

    pub async fn bind(&self, service: &str, manga_id: i64, remote_id: i64) -> Result<Track> {
        dispatch!(self, service, |t| t.bind(manga_id, remote_id).await)
    }

    pub fn track(&self, service: &str, manga_id: i64) -> Result<Option<Track>> {
        dispatch!(self, service, |t| t.local_track(manga_id))
    }

    pub async fn update(
        &self,
        service: &str,
        manga_id: i64,
        status: TrackStatus,
        score: u32,
        chapters_read: u32,
    ) -> Result<Track> {
        dispatch!(self, service, |t| t.update(manga_id, status, score, chapters_read).await)
    }

    pub fn unbind(&self, service: &str, manga_id: i64) -> Result<()> {
        dispatch!(self, service, |t| t.unbind(manga_id))
    }

    /// Pushes local reading progress to every tracker bound to `manga_id`.
    /// Failures are logged, never surfaced: reading must not depend on the network.
    pub async fn sync_progress(&self, manga_id: i64) {
        let (mal, anilist) = tokio::join!(self.mal.sync_progress(manga_id), self.anilist.sync_progress(manga_id));
        if let Err(e) = mal {
            log::warn!("MyAnimeList sync failed for manga {manga_id}: {e}");
        }
        if let Err(e) = anilist {
            log::warn!("AniList sync failed for manga {manga_id}: {e}");
        }
    }
}
