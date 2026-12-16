//! Small ergonomic layer over `scraper`.

use crate::{PluginError, Result};
use scraper::{ElementRef, Html, Selector};

/// Parses a CSS selector. Selectors in plugins are constants, so a bad one is
/// reported as a parse error rather than a panic.
pub fn selector(css: &str) -> Result<Selector> {
    Selector::parse(css).map_err(|e| PluginError::parse(format!("selector `{css}`: {e}")))
}

pub trait DocumentExt {
    /// First element matching `css`.
    fn select_first(&self, css: &str) -> Result<Option<ElementRef<'_>>>;
    /// All elements matching `css`.
    fn select_all(&self, css: &str) -> Result<Vec<ElementRef<'_>>>;
    /// Trimmed text of the first match, if any and non-empty.
    fn text_of(&self, css: &str) -> Result<Option<String>>;
    /// Attribute of the first match.
    fn attr_of(&self, css: &str, attr: &str) -> Result<Option<String>>;
    /// `content` of `<meta property=… / name=…>`.
    fn meta(&self, key: &str) -> Option<String>;
}

impl DocumentExt for Html {
    fn select_first(&self, css: &str) -> Result<Option<ElementRef<'_>>> {
        Ok(self.select(&selector(css)?).next())
    }

    fn select_all(&self, css: &str) -> Result<Vec<ElementRef<'_>>> {
        Ok(self.select(&selector(css)?).collect())
    }

    fn text_of(&self, css: &str) -> Result<Option<String>> {
        Ok(self.select_first(css)?.map(|e| e.text_trimmed()).filter(|t| !t.is_empty()))
    }

    fn attr_of(&self, css: &str, attr: &str) -> Result<Option<String>> {
        Ok(self.select_first(css)?.and_then(|e| e.attr(attr).map(str::to_owned)))
    }

    fn meta(&self, key: &str) -> Option<String> {
        let css = format!(r#"meta[property="{key}"], meta[name="{key}"]"#);
        self.attr_of(&css, "content").ok().flatten().filter(|s| !s.is_empty())
    }
}

pub trait ElementExt<'a> {
    /// Text content with whitespace runs collapsed to single spaces.
    fn text_trimmed(&self) -> String;
    fn attr(&self, name: &str) -> Option<&'a str>;
    fn select_first(&self, css: &str) -> Result<Option<ElementRef<'a>>>;
    fn select_all(&self, css: &str) -> Result<Vec<ElementRef<'a>>>;
}

impl<'a> ElementExt<'a> for ElementRef<'a> {
    fn text_trimmed(&self) -> String {
        crate::text::collapse_whitespace(&self.text().collect::<String>())
    }

    fn attr(&self, name: &str) -> Option<&'a str> {
        self.value().attr(name)
    }

    fn select_first(&self, css: &str) -> Result<Option<ElementRef<'a>>> {
        Ok(self.select(&selector(css)?).next())
    }

    fn select_all(&self, css: &str) -> Result<Vec<ElementRef<'a>>> {
        Ok(self.select(&selector(css)?).collect())
    }
}
