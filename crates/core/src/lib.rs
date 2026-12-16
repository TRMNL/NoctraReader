//! Noctra application core.
//!
//! Layers, bottom to top:
//!
//! | module      | responsibility                                              |
//! |-------------|-------------------------------------------------------------|
//! | [`db`]      | SQLite schema, migrations and queries                       |
//! | [`net`]     | shared HTTP client, cookies, anti-bot detection, disk cache |
//! | [`plugins`] | plugin repositories, install/update, wasm sandbox           |
//! | `imaging`   | page decoding plus the C++ trim/scale/tile pipeline         |
//! | `tracker`   | MyAnimeList (and future trackers)                           |
//! | `updater`   | GitHub Releases self-update                                 |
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
mod tracker;
mod updater;

pub use api::{Listing, NoctraCore};
pub use error::{CoreError, Result};
pub use model::*;
pub use services::MangaWithChapters;
