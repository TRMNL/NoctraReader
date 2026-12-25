//! Noctra application core.
//!
//! Layers, bottom to top:
//!
//! | module      | responsibility                                              |
//! |-------------|-------------------------------------------------------------|
//! | [`db`]      | SQLite schema, migrations and queries                       |
//! | [`net`]     | shared HTTP client, cookies, anti-bot detection, disk cache |
//! | [`plugins`] | plugin repositories, install/update, wasm sandbox, local files |
//! | `imaging`   | page decoding plus the C++ trim/scale/tile pipeline         |
//! | `sync`      | finding and talking to a paired device over Wi-Fi           |
//! | `tracker`   | MyAnimeList and AniList                                     |
//! | `updater`   | GitHub Releases self-update                                 |
//! | [`themes`]  | theme file format and validation                            |
//! | `services`  | use cases composed from the layers above                    |
//! | `api`       | the UniFFI object the Android app talks to                  |

uniffi::setup_scaffolding!();

mod api;
pub mod db;
mod error;
mod imaging;
mod model;
pub mod net;
pub mod plugins;
mod services;
mod sync;
pub mod themes;
mod tracker;
mod updater;

pub use api::{Listing, NoctraCore};
pub use error::{CoreError, Result};
pub use model::*;
pub use services::MangaWithChapters;
pub use sync::SyncNetwork;
