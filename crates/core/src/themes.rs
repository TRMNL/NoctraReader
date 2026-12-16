//! Themes: small JSON files of colors, shared through repositories that work
//! like plugin repositories (a static `index.json` plus the files it lists).
//!
//! The core validates and stores theme files; the app turns them into colors.
//! The format is documented in the themes repository's README; keep the two
//! in step when adding a field.

use crate::error::{CoreError, Result};
use serde::Deserialize;
use std::collections::BTreeMap;

/// Color roles a theme may set. `primary` and `background` are required;
/// the app derives the rest from them when missing.
pub const COLOR_ROLES: &[&str] = &[
    "primary",
    "on_primary",
    "primary_container",
    "on_primary_container",
    "secondary",
    "on_secondary",
    "secondary_container",
    "on_secondary_container",
    "tertiary",
    "on_tertiary",
    "background",
    "on_background",
    "surface",
    "on_surface",
    "surface_variant",
    "on_surface_variant",
    "surface_container_lowest",
    "surface_container_low",
    "surface_container",
    "surface_container_high",
    "surface_container_highest",
    "outline",
    "outline_variant",
    "error",
    "on_error",
];

const REQUIRED_ROLES: &[&str] = &["primary", "background"];

/// Which variant of each screen a theme uses.
#[derive(Debug, Clone, Default, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ThemeLayout {
    /// "classic" (plain grid) or "spotlight" (a big continue-reading card with cover art).
    #[serde(default)]
    pub library: Option<String>,
    /// "classic" (small cover beside the title) or "banner" (full-width cover art).
    #[serde(default)]
    pub details: Option<String>,
}

/// A theme file, e.g. `themes/ember.json` in a theme repository.
#[derive(Debug, Clone, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ThemeFile {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub author: String,
    pub version: String,
    #[serde(default)]
    pub description: String,
    /// Corner radius of cards and covers, in dp.
    #[serde(default)]
    pub corner_radius: Option<u32>,
    /// Screen layout: `{"library": "classic"|"spotlight", "details": "classic"|"banner"}`.
    /// Leaving it out (or a key of it) means "classic", the app's standard look.
    #[serde(default)]
    pub layout: Option<ThemeLayout>,
    #[serde(default)]
    pub dark: Option<BTreeMap<String, String>>,
    #[serde(default)]
    pub light: Option<BTreeMap<String, String>>,
}

/// A repository's `index.json`.
#[derive(Debug, Clone, Deserialize)]
pub struct ThemeIndex {
    pub name: String,
    #[serde(default)]
    pub themes: Vec<ThemeIndexEntry>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct ThemeIndexEntry {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub author: String,
    #[serde(default)]
    pub description: String,
    pub version: String,
    /// Path of the theme file, relative to the index.
    pub file: String,
    pub sha256: String,
    #[serde(default)]
    pub preview: Vec<String>,
}

impl ThemeFile {
    /// Parses and checks a theme file. Errors name the problem so theme
    /// authors can fix it.
    pub fn parse(json: &str) -> Result<Self> {
        let theme: ThemeFile =
            serde_json::from_str(json).map_err(|e| invalid(format!("not a valid theme file: {e}")))?;
        theme.validate()?;
        Ok(theme)
    }

    fn validate(&self) -> Result<()> {
        let id_ok = !self.id.is_empty()
            && self.id.len() <= 40
            && self.id.chars().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '-');
        if !id_ok {
            return Err(invalid(format!("id '{}' must be 1-40 lowercase letters, digits or dashes", self.id)));
        }
        if self.name.trim().is_empty() || self.name.chars().count() > 40 {
            return Err(invalid("name must be 1-40 characters"));
        }
        semver::Version::parse(&self.version)
            .map_err(|_| invalid(format!("version '{}' is not semantic (e.g. 1.0.0)", self.version)))?;
        if self.corner_radius.is_some_and(|r| r > 32) {
            return Err(invalid("corner_radius must be 0-32"));
        }
        if let Some(layout) = &self.layout {
            for (key, value, allowed) in [
                ("library", &layout.library, ["classic", "spotlight"]),
                ("details", &layout.details, ["classic", "banner"]),
            ] {
                if let Some(v) = value.as_deref().filter(|v| !allowed.contains(v)) {
                    return Err(invalid(format!(
                        "layout.{key} '{v}' must be \"{}\" or \"{}\"",
                        allowed[0], allowed[1]
                    )));
                }
            }
        }
        if self.dark.is_none() && self.light.is_none() {
            return Err(invalid("a theme needs a \"dark\" or a \"light\" palette (or both)"));
        }
        for (mode, palette) in [("dark", &self.dark), ("light", &self.light)] {
            let Some(palette) = palette else { continue };
            for role in REQUIRED_ROLES {
                if !palette.contains_key(*role) {
                    return Err(invalid(format!("the {mode} palette needs \"{role}\"")));
                }
            }
            for (role, color) in palette {
                if !COLOR_ROLES.contains(&role.as_str()) {
                    return Err(invalid(format!("unknown color \"{role}\" in the {mode} palette")));
                }
                if !is_hex_color(color) {
                    return Err(invalid(format!("{mode}.{role} is '{color}', expected #RRGGBB or #AARRGGBB")));
                }
            }
        }
        Ok(())
    }

    /// Swatch colors for listings: accent, background, surface.
    pub fn preview(&self) -> Vec<String> {
        let Some(p) = self.dark.as_ref().or(self.light.as_ref()) else { return Vec::new() };
        ["primary", "background", "surface_container"].iter().filter_map(|r| p.get(*r).cloned()).collect()
    }
}

pub fn is_hex_color(s: &str) -> bool {
    let Some(hex) = s.strip_prefix('#') else { return false };
    (hex.len() == 6 || hex.len() == 8) && hex.chars().all(|c| c.is_ascii_hexdigit())
}

fn invalid(reason: impl Into<String>) -> CoreError {
    CoreError::Theme { reason: reason.into() }
}

#[cfg(test)]
mod tests {
    use super::*;

    const MINIMAL: &str = r##"{ "id": "dusk", "name": "Dusk", "version": "1.0.0",
        "dark": { "primary": "#FF8800", "background": "#101010" } }"##;

    #[test]
    fn minimal_theme_parses() {
        let t = ThemeFile::parse(MINIMAL).unwrap();
        assert_eq!(t.id, "dusk");
        assert_eq!(t.preview(), vec!["#FF8800", "#101010"]);
    }

    #[test]
    fn layout_is_optional_and_checked() {
        let json = MINIMAL
            .replace("\"version\"", "\"layout\": {\"library\": \"spotlight\", \"details\": \"banner\"}, \"version\"");
        let t = ThemeFile::parse(&json).unwrap();
        assert_eq!(t.layout.unwrap().details.as_deref(), Some("banner"));
        assert!(ThemeFile::parse(MINIMAL).unwrap().layout.is_none());
    }

    #[test]
    fn mistakes_are_explained() {
        let cases = [
            (MINIMAL.replace("\"dusk\"", "\"Dusk Theme\""), "id"),
            (MINIMAL.replace("1.0.0", "one"), "version"),
            (MINIMAL.replace("#FF8800", "orange"), "dark.primary"),
            (MINIMAL.replace("\"primary\"", "\"primry\""), "needs \"primary\""),
            (
                MINIMAL.replace("\"background\": \"#101010\"", "\"background\": \"#101010\", \"accent\": \"#FFFFFF\""),
                "unknown color",
            ),
            (MINIMAL.replace("\"version\"", "\"colour\": 1, \"version\""), "unknown field"),
            (MINIMAL.replace("\"version\"", "\"layout\": {\"library\": \"hero\"}, \"version\""), "layout.library"),
        ];
        for (json, expected) in cases {
            let err = ThemeFile::parse(&json).unwrap_err().to_string();
            assert!(err.contains(expected), "{err} should mention {expected}");
        }
    }

    /// The themes bundled with the app must pass the same checks as downloaded ones.
    #[test]
    fn bundled_themes_are_valid() {
        let dir = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../android/app/src/main/assets/themes");
        let mut count = 0;
        for entry in std::fs::read_dir(&dir).expect("bundled themes folder") {
            let path = entry.unwrap().path();
            let json = std::fs::read_to_string(&path).unwrap();
            let theme = ThemeFile::parse(&json).unwrap_or_else(|e| panic!("{}: {e}", path.display()));
            assert_eq!(path.file_stem().unwrap(), theme.id.as_str(), "file name matches the id");
            count += 1;
        }
        assert!(count >= 2);
    }
}
