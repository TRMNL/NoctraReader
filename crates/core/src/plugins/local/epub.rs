//! EPUB books made of pictures (comics and manga sold as EPUB).
//!
//! An EPUB is a ZIP archive. Its package file (`*.opf`, found through
//! `META-INF/container.xml`) lists the book's sections in reading order (the
//! spine); each section is an XHTML page that shows one or more pictures. The
//! pages of the book are those pictures, in spine order. Text-only books have
//! no pictures and so no pages.

use super::{hidden, is_image};
use crate::error::{CoreError, Result};
use percent_encoding::percent_decode_str;
use std::collections::{HashMap, HashSet};
use std::io::{Read, Seek};

/// Largest package or section file read; real ones are a few kilobytes.
const MAX_TEXT_BYTES: u64 = 4 * 1024 * 1024;

#[derive(Debug, Default)]
pub(super) struct Epub {
    /// Picture entries in reading order.
    pub pages: Vec<String>,
    pub title: Option<String>,
    pub authors: Vec<String>,
    pub description: Option<String>,
    pub subjects: Vec<String>,
}

/// Whether a ZIP archive is an EPUB, going by its `mimetype` entry.
pub(super) fn is_epub<R: Read + Seek>(zip: &mut zip::ZipArchive<R>) -> bool {
    read_text(zip, "mimetype").is_ok_and(|m| m.trim() == "application/epub+zip")
}

pub(super) fn read<R: Read + Seek>(zip: &mut zip::ZipArchive<R>, name: &str) -> Result<Epub> {
    let package =
        package_path(zip).ok_or_else(|| CoreError::Source { reason: format!("{name} has no book contents") })?;
    let opf = read_text(zip, &package)?;
    let doc = roxmltree::Document::parse(&opf)
        .map_err(|e| CoreError::Source { reason: format!("{name} has a damaged contents list: {e}") })?;
    let base = parent(&package);

    struct Item {
        href: String,
        media: String,
    }
    let mut items = HashMap::new();
    for node in doc.descendants().filter(|n| n.has_tag_name("item")) {
        if let (Some(id), Some(href)) = (node.attribute("id"), node.attribute("href")) {
            let Some(href) = resolve(base, href) else { continue };
            items.insert(id, Item { href, media: node.attribute("media-type").unwrap_or("").to_ascii_lowercase() });
        }
    }

    let entries: HashSet<String> = zip.file_names().filter_map(|n| n.ok().map(|n| n.into_owned())).collect();
    let mut pages = Vec::new();
    let mut seen = HashSet::new();
    let mut add = |entry: String, pages: &mut Vec<String>| {
        if entries.contains(&entry) && !entry.split('/').any(hidden) && seen.insert(entry.clone()) {
            pages.push(entry);
        }
    };
    let spine = doc.descendants().filter(|n| n.has_tag_name("itemref")).filter_map(|n| n.attribute("idref"));
    for item in spine.filter_map(|id| items.get(id)) {
        if item.media.starts_with("image/") || is_image(&item.href) {
            add(item.href.clone(), &mut pages);
        } else if item.media.contains("html") || item.media.contains("svg") || item.media.is_empty() {
            let Ok(section) = read_text(zip, &item.href) else { continue };
            for target in picture_refs(&section) {
                if let Some(entry) = resolve(parent(&item.href), &target).filter(|e| is_image(e)) {
                    add(entry, &mut pages);
                }
            }
        }
    }

    let text = |tag: &str| -> Vec<String> {
        doc.descendants()
            .filter(|n| {
                n.tag_name().name() == tag && n.tag_name().namespace().is_some_and(|ns| ns.contains("purl.org/dc"))
            })
            .filter_map(|n| n.text())
            .map(|t| t.trim().to_owned())
            .filter(|t| !t.is_empty())
            .collect()
    };
    Ok(Epub {
        pages,
        title: text("title").into_iter().next(),
        authors: text("creator"),
        description: text("description").into_iter().next().map(|d| strip_tags(&d)).filter(|d| !d.is_empty()),
        subjects: text("subject"),
    })
}

/// The package file's path, from `META-INF/container.xml` or else the first `.opf` entry.
fn package_path<R: Read + Seek>(zip: &mut zip::ZipArchive<R>) -> Option<String> {
    let from_container = read_text(zip, "META-INF/container.xml").ok().and_then(|xml| {
        let doc = roxmltree::Document::parse(&xml).ok()?;
        let path = doc.descendants().find(|n| n.has_tag_name("rootfile"))?.attribute("full-path")?.to_owned();
        Some(path.trim_start_matches('/').to_owned())
    });
    from_container
        .or_else(|| zip.file_names().filter_map(|n| n.ok()).find(|n| n.ends_with(".opf")).map(|n| n.into_owned()))
}

fn read_text<R: Read + Seek>(zip: &mut zip::ZipArchive<R>, entry: &str) -> Result<String> {
    let file = zip.by_name(entry).map_err(|e| CoreError::not_found(format!("{entry}: {e}")))?;
    let mut bytes = Vec::new();
    file.take(MAX_TEXT_BYTES).read_to_end(&mut bytes)?;
    let text = String::from_utf8_lossy(&bytes);
    Ok(text.trim_start_matches('\u{feff}').to_owned())
}

/// Every address a section points at that may be a picture, in document order:
/// `src` and `href` attributes (`<img>`, SVG `<image>`) and CSS `url(…)`.
/// A plain scan rather than an XML parse, because XHTML pages often use HTML
/// entities such as `&nbsp;` that XML parsers reject.
fn picture_refs(html: &str) -> Vec<String> {
    let lower = html.to_ascii_lowercase();
    let mut found: Vec<(usize, String)> = Vec::new();
    for attr in ["src", "href"] {
        let needle = format!("{attr}=");
        let mut from = 0;
        while let Some(at) = lower[from..].find(&needle).map(|i| i + from) {
            from = at + needle.len();
            let before = lower[..at].chars().next_back();
            if !before.is_some_and(|c| c.is_whitespace() || c == ':') {
                continue;
            }
            let rest = &html[from..];
            let Some(quote) = rest.chars().next().filter(|c| *c == '"' || *c == '\'') else { continue };
            if let Some(end) = rest[1..].find(quote) {
                found.push((at, unescape(&rest[1..1 + end])));
            }
        }
    }
    let mut from = 0;
    while let Some(at) = lower[from..].find("url(").map(|i| i + from) {
        from = at + 4;
        if let Some(end) = html[from..].find(')') {
            let target = html[from..from + end].trim().trim_matches(|c| c == '"' || c == '\'');
            found.push((at, unescape(target)));
        }
    }
    found.sort_by_key(|(at, _)| *at);
    found.into_iter().map(|(_, target)| target).collect()
}

fn unescape(s: &str) -> String {
    s.replace("&amp;", "&").replace("&apos;", "'").replace("&quot;", "\"")
}

/// The archive entry `href` points to from a file in `dir`, or `None` for an
/// address outside the book (a web link, inline data, a path above the root).
fn resolve(dir: &str, href: &str) -> Option<String> {
    let href = href.split(['#', '?']).next()?.trim();
    if href.is_empty() || href.contains("://") || href.starts_with("data:") || href.starts_with("mailto:") {
        return None;
    }
    let href = percent_decode_str(href).decode_utf8().ok()?;
    let (start, href) = match href.strip_prefix('/') {
        Some(rooted) => ("", rooted.to_owned()),
        None => (dir, href.into_owned()),
    };
    let mut parts: Vec<&str> = start.split('/').filter(|p| !p.is_empty()).collect();
    for part in href.split('/') {
        match part {
            "" | "." => {}
            ".." => {
                parts.pop()?;
            }
            part => parts.push(part),
        }
    }
    (!parts.is_empty()).then(|| parts.join("/"))
}

fn parent(path: &str) -> &str {
    path.rsplit_once('/').map_or("", |(dir, _)| dir)
}

/// Book descriptions are often HTML; keep the words.
fn strip_tags(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut rest = s;
    while let Some(open) = rest.find('<') {
        out.push_str(&rest[..open]);
        let Some(close) = rest[open..].find('>') else { break };
        let tag = rest[open + 1..open + close].trim_start_matches('/').to_ascii_lowercase();
        let name: String = tag.chars().take_while(char::is_ascii_alphanumeric).collect();
        if ["p", "br", "div", "li", "h1", "h2", "h3", "h4", "h5", "h6"].contains(&name.as_str()) {
            out.push(' ');
        }
        rest = &rest[open + close + 1..];
    }
    if !rest.contains('<') {
        out.push_str(rest);
    }
    let text = unescape(&out).replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ");
    text.split_whitespace().collect::<Vec<_>>().join(" ")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finds_pictures_in_sections() {
        let html = r#"<?xml version="1.0"?><html><head><link href="../css/a.css" rel="stylesheet"/></head>
            <body>&nbsp;<div style="background-image: url('../img/bg.png')"></div>
            <svg><image width="1" xlink:href="../img/p%201.jpg"/></svg><img alt="x" src="p2.jpg"/></body></html>"#;
        assert_eq!(picture_refs(html), ["../css/a.css", "../img/bg.png", "../img/p%201.jpg", "p2.jpg"]);
    }

    #[test]
    fn resolves_addresses() {
        assert_eq!(resolve("OEBPS/text", "../img/p%201.jpg#x").as_deref(), Some("OEBPS/img/p 1.jpg"));
        assert_eq!(resolve("OEBPS", "/cover.jpg").as_deref(), Some("cover.jpg"));
        assert_eq!(resolve("", "../../etc/passwd"), None);
        assert_eq!(resolve("a", "https://example.com/x.png"), None);
    }

    #[test]
    fn plain_descriptions() {
        assert_eq!(strip_tags("<p>One &amp; <b>two</b></p>\n<p>three</p>"), "One & two three");
    }
}
