//! Advanced tools: network options and database upkeep.

use super::App;
use crate::error::{CoreError, Result};
use crate::net::{DohProvider, NetworkOptions};

pub(crate) const KEY_USER_AGENT: &str = "network.user_agent";
pub(crate) const KEY_DOH: &str = "network.doh";

impl App {
    /// Applies the network settings stored in the database.
    pub(crate) fn load_network_options(&self) -> Result<()> {
        let options = NetworkOptions {
            user_agent: self.db.get_setting(KEY_USER_AGENT)?.unwrap_or_default(),
            doh: self.db.get_setting(KEY_DOH)?.as_deref().and_then(DohProvider::from_id),
        };
        if let Err(e) = self.http.set_options(options) {
            // A setting that no longer works must not stop the app from starting.
            log::warn!("ignoring stored network settings: {e}");
        }
        Ok(())
    }

    /// Stores and applies network settings. `doh` is a provider id or empty for
    /// the system's DNS; `user_agent` is empty for the WebView's.
    pub fn set_network_options(&self, user_agent: &str, doh: &str) -> Result<()> {
        let user_agent = user_agent.trim();
        if reqwest::header::HeaderValue::from_str(user_agent).is_err() {
            return Err(CoreError::invalid("The user agent can only use plain text characters"));
        }
        let provider = match doh {
            "" => None,
            id => {
                Some(DohProvider::from_id(id).ok_or_else(|| CoreError::invalid(format!("Unknown DNS provider {id}")))?)
            }
        };
        self.http.set_options(NetworkOptions { user_agent: user_agent.to_owned(), doh: provider })?;
        self.db.set_setting(KEY_USER_AGENT, user_agent)?;
        self.db.set_setting(KEY_DOH, doh)
    }

    /// Forgets every cookie, stored and in memory.
    pub fn clear_cookies(&self) -> Result<()> {
        self.db.clear_cookies()?;
        self.http.clear_cookies()
    }

    /// Removes series that were only browsed: not in the library, never read,
    /// with no downloads, tracking or categories. Returns how many were removed.
    pub fn clean_database(&self) -> Result<u32> {
        let removed = self.db.remove_unused_manga()?;
        self.db.vacuum()?;
        log::info!("database clean-up removed {removed} series");
        Ok(removed)
    }
}
