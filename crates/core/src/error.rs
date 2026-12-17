use noctra_plugin_api::PluginError;

pub type Result<T, E = CoreError> = std::result::Result<T, E>;

/// Every error the core reports to the app. Variants map to distinct UI states.
#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum CoreError {
    #[error("Network error: {reason}")]
    Network { reason: String },

    /// The site showed an anti-bot page. The app should open `url` in a WebView
    /// so the user can pass it, then hand the cookies back with `set_cookies`.
    #[error("Verification required at {url}")]
    Challenge { url: String },

    #[error("Source error: {reason}")]
    Source { reason: String },

    #[error("Plugin error: {reason}")]
    Plugin { reason: String },

    #[error("Not found: {what}")]
    NotFound { what: String },

    #[error("Database error: {reason}")]
    Database { reason: String },

    #[error("Tracker error: {reason}")]
    Tracker { reason: String },

    #[error("Not signed in to {service}")]
    NotAuthenticated { service: String },

    #[error("Image error: {reason}")]
    Image { reason: String },

    #[error("Storage error: {reason}")]
    Io { reason: String },

    #[error("Theme error: {reason}")]
    Theme { reason: String },

    #[error("Backup error: {reason}")]
    Backup { reason: String },

    /// Input the user can fix, such as an empty or duplicate name.
    #[error("{reason}")]
    Invalid { reason: String },
}

impl CoreError {
    pub fn not_found(what: impl Into<String>) -> Self {
        Self::NotFound { what: what.into() }
    }
    pub fn plugin(message: impl Into<String>) -> Self {
        Self::Plugin { reason: message.into() }
    }
    pub fn invalid(message: impl Into<String>) -> Self {
        Self::Invalid { reason: message.into() }
    }
    pub fn tracker(message: impl Into<String>) -> Self {
        Self::Tracker { reason: message.into() }
    }
}

impl From<rusqlite::Error> for CoreError {
    fn from(e: rusqlite::Error) -> Self {
        match e {
            rusqlite::Error::QueryReturnedNoRows => Self::not_found("record"),
            e => Self::Database { reason: e.to_string() },
        }
    }
}

impl From<reqwest::Error> for CoreError {
    fn from(e: reqwest::Error) -> Self {
        Self::Network { reason: e.to_string() }
    }
}

impl From<std::io::Error> for CoreError {
    fn from(e: std::io::Error) -> Self {
        Self::Io { reason: e.to_string() }
    }
}

impl From<serde_json::Error> for CoreError {
    fn from(e: serde_json::Error) -> Self {
        Self::Source { reason: format!("invalid data: {e}") }
    }
}

impl From<image::ImageError> for CoreError {
    fn from(e: image::ImageError) -> Self {
        Self::Image { reason: e.to_string() }
    }
}

impl From<noctra_imgproc::Error> for CoreError {
    fn from(e: noctra_imgproc::Error) -> Self {
        Self::Image { reason: e.to_string() }
    }
}

impl From<PluginError> for CoreError {
    fn from(e: PluginError) -> Self {
        match e {
            PluginError::Challenge { url } => Self::Challenge { url },
            PluginError::Http { status: None, message } => Self::Network { reason: message },
            other => Self::Source { reason: other.to_string() },
        }
    }
}

impl From<tokio::task::JoinError> for CoreError {
    fn from(e: tokio::task::JoinError) -> Self {
        Self::Io { reason: format!("background task failed: {e}") }
    }
}
