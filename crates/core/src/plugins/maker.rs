//! The plugin maker: turns a site address, and for sites without a known design the
//! name of one manga on the site, into a plugin, with no code and no selectors typed.
//!
//! A site built on a design that a template reads (Madara, MangaThemesia…) becomes a
//! copy of that template. Any other site is studied page by page: the maker finds its
//! search, the series cards that repeat on a results page, the chapter links on a
//! series page and the page images of a chapter, and writes a recipe for the `recipe`
//! template (NoctraReaderPlugins/RECIPES.md describes the format).
//!
//! Everything here is a plain function of a page's HTML, so it is tested without a
//! network; `PluginManager` does the fetching.

use scraper::{ElementRef, Html, Selector};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::collections::HashMap;

/// The template that runs recipes made here.
pub const RECIPE_TEMPLATE: &str = "recipe";

/// What the maker found on a site's home page.
#[derive(Debug, Clone, PartialEq)]
pub struct SiteFacts {
    pub base_url: String,
    pub name: String,
    pub lang: String,
    pub icon_url: Option<String>,
    /// The template that reads the site's design, and the design's name.
    pub theme: Option<(&'static str, &'static str)>,
}

/// Site designs Noctra's templates read, with marks only that design leaves in its
/// pages, most specific first. (template id, design name, marks: any one is enough)
const THEMES: &[(&str, &str, &[&str])] = &[
    (
        "madara",
        "Madara",
        &["/wp-content/themes/madara", "wp-manga-chapter", "manga_get_chapters", "c-tabs-item__content"],
    ),
    (
        "mangathemesia",
        "MangaThemesia",
        &["/wp-content/themes/mangareader", "/wp-content/themes/mangastream", "ts_reader.run", "mangathemesia"],
    ),
    ("zeistmanga", "ZeistManga", &["zeistmanga"]),
    ("keyoapp", "Keyoapp", &["keyoapp"]),
    ("wpcomics", "WPComics", &["/wp-content/themes/wpcomics", "wpcomics"]),
    ("mangabox", "MangaBox", &["panel-story-info", "list-truyen-item-wrap", "panel-content-genres"]),
];

/// Reads the site's name, language, icon and design from its home page.
pub fn site_facts(base_url: &str, html: &str) -> SiteFacts {
    let lower = html.to_ascii_lowercase();
    let theme =
        THEMES.iter().find(|(_, _, marks)| marks.iter().any(|m| lower.contains(m))).map(|(id, name, _)| (*id, *name));
    let doc = Html::parse_document(html);
    let meta = |css: &str, attr: &str| {
        first(&doc, css).and_then(|e| e.value().attr(attr)).map(clean).filter(|s| !s.is_empty())
    };
    let name = meta("meta[property='og:site_name']", "content")
        .or_else(|| {
            let title = first(&doc, "title").map(|t| clean(&t.text().collect::<String>()))?;
            // "Read manga online | Site" or "Site - Read manga online": the shorter part.
            let parts = [" - ", " – ", " — ", " : "].iter().fold(title, |t, sep| t.replace(sep, " | "));
            parts.split(" | ").map(str::trim).filter(|p| !p.is_empty()).min_by_key(|p| p.len()).map(str::to_owned)
        })
        .unwrap_or_else(|| host(base_url).to_owned());
    let lang = first(&doc, "html")
        .and_then(|h| h.value().attr("lang"))
        .map(|l| l.split(['-', '_']).next().unwrap_or("").to_ascii_lowercase())
        .filter(|l| l.len() == 2 || l.len() == 3)
        .unwrap_or_else(|| "en".into());
    let icon_url = meta("link[rel='apple-touch-icon']", "href")
        .or_else(|| meta("link[rel~='icon']", "href"))
        .map(|href| absolute(base_url, &href));
    SiteFacts { base_url: base_url.to_owned(), name, lang, icon_url, theme }
}

/// Turns what someone typed ("mysite.com", "https://mysite.com/manga/x") into the
/// site's address: scheme and host, no path.
pub fn site_address(input: &str) -> Option<String> {
    let input = input.trim();
    let with_scheme = if input.contains("://") { input.to_owned() } else { format!("https://{input}") };
    let url = url::Url::parse(&with_scheme).ok()?;
    if !matches!(url.scheme(), "http" | "https") || !url.host_str()?.contains('.') {
        return None;
    }
    Some(format!("{}://{}", url.scheme(), url.host_str()?))
}

/// An id for a plugin made for `base_url`: `made-` and the host, letters and digits only.
pub fn plugin_id(base_url: &str) -> String {
    let host = host(base_url).trim_start_matches("www.");
    let slug: String =
        host.chars().map(|c| if c.is_ascii_alphanumeric() { c.to_ascii_lowercase() } else { '-' }).collect();
    format!("made-{}", slug.trim_matches('-'))
}

// ---------------------------------------------------------------- search

/// Addresses to try for searching, `{query}` where the words go: the site's own search
/// box first, then the usual ones.
pub fn search_addresses(base_url: &str, home: &str) -> Vec<String> {
    let doc = Html::parse_document(home);
    let mut out = Vec::new();
    for form in select(&doc, "form") {
        if form.value().attr("method").is_some_and(|m| m.eq_ignore_ascii_case("post")) {
            continue;
        }
        let inputs: Vec<ElementRef> = form.select(&sel("input[name]")).collect();
        let Some(field) = inputs.iter().find(|i| {
            let name = i.value().attr("name").unwrap_or("").to_ascii_lowercase();
            i.value().attr("type").is_some_and(|t| t.eq_ignore_ascii_case("search"))
                || matches!(
                    name.as_str(),
                    "s" | "q" | "query" | "keyword" | "keywords" | "search" | "k" | "title" | "term"
                )
        }) else {
            continue;
        };
        let action = form.value().attr("action").filter(|a| !a.trim().is_empty() && !a.starts_with('#')).unwrap_or("/");
        let mut params = vec![format!("{}={{query}}", field.value().attr("name").unwrap_or("q"))];
        for hidden in inputs.iter().filter(|i| i.value().attr("type").is_some_and(|t| t.eq_ignore_ascii_case("hidden")))
        {
            if let (Some(n), Some(v)) = (hidden.value().attr("name"), hidden.value().attr("value")) {
                params.push(format!("{n}={v}"));
            }
        }
        let url = absolute(base_url, action);
        let joiner = if url.contains('?') { '&' } else { '?' };
        out.push(format!("{url}{joiner}{}", params.join("&")));
    }
    for path in
        ["/?s={query}", "/search?q={query}", "/search?keyword={query}", "/search?query={query}", "/search/{query}"]
    {
        out.push(absolute(base_url, path));
    }
    dedup(out)
}

/// A search address with a page number added, for recipes that list several pages.
pub fn with_page(address: &str) -> String {
    if address.contains("{page}") {
        return address.to_owned();
    }
    let joiner = if address.contains('?') { '&' } else { '?' };
    format!("{address}{joiner}page={{page}}")
}

/// Fills `{query}` (and `{page}` with 1).
pub fn fill(address: &str, query: &str) -> String {
    let words: String = query
        .bytes()
        .map(|b| match b {
            b' ' => "+".to_owned(),
            b if b.is_ascii_alphanumeric() || b"-_.~".contains(&b) => (b as char).to_string(),
            b => format!("%{b:02X}"),
        })
        .collect();
    address.replace("{query}", &words).replace("{page}", "1")
}

// ---------------------------------------------------------------- series lists

/// How a page lists series: the repeating card, and where its link and title are.
#[derive(Debug, Clone, PartialEq)]
pub struct ListShape {
    pub item: String,
    pub link: Option<String>,
    pub title: Option<String>,
}

/// Finds the series called `name` on a results page and works out the card that
/// repeats for every result. Returns the shape and the series' address.
pub fn learn_list(page_url: &str, html: &str, name: &str) -> Option<(ListShape, String)> {
    let doc = Html::parse_document(html);
    let wanted = normalize(name);
    if wanted.is_empty() {
        return None;
    }
    let link = select(&doc, "a[href]").into_iter().filter(|a| is_content_link(page_url, a)).find(|a| {
        let alt = a.select(&sel("img[alt]")).next().and_then(|i| i.value().attr("alt")).unwrap_or("");
        [normalize(&a.text().collect::<String>()), normalize(a.value().attr("title").unwrap_or("")), normalize(alt)]
            .iter()
            .any(|t| t.contains(&wanted))
    })?;
    let href = absolute(page_url, link.value().attr("href")?);

    // The card: the lowest box around the link that the page repeats, each holding a link.
    // The link itself is the card only when no box around it repeats.
    let mut card = None;
    for el in ancestors(link).chain(std::iter::once(link)) {
        if el.id() == link.id() && card.is_some() {
            break;
        }
        if matches!(el.value().name(), "body" | "html" | "main") {
            continue;
        }
        if el.id() != link.id() && ancestors(link).take_while(|a| a.id() != el.id()).count() >= 6 {
            continue;
        }
        let Some(css) = signature(el) else { continue };
        let Some(css) = with_context(&doc, el, &css) else { continue };
        let count = select(&doc, &css)
            .iter()
            .filter(|e| e.value().name() == "a" || e.select(&sel("a[href]")).next().is_some())
            .count();
        if count >= 2 {
            card = Some((el, css));
            break;
        }
        if card.is_none() && el.value().attr("class").is_some() && el.value().name() != "a" {
            // Only one result: the first classed box is the best guess.
            card = Some((el, css));
        }
    }
    let (card_el, item) = card?;
    let link_rule = (card_el.id() != link.id()).then(|| link_rule(card_el, link));
    // The title: the link's own text unless it's only a picture.
    let link_text = normalize(&link.text().collect::<String>());
    let title = if link_text.contains(&wanted) {
        None
    } else {
        card_el
            .descendants()
            .filter_map(ElementRef::wrap)
            .filter(|e| normalize(&e.text().collect::<String>()).contains(&wanted))
            .last()
            .and_then(|e| signature(e).or_else(|| Some(e.value().name().to_owned())))
    };
    let shape = ListShape { item, link: link_rule, title };
    Some((shape, href))
}

/// How many series a page lists with `shape`.
pub fn count_items(html: &str, shape: &ListShape) -> usize {
    let doc = Html::parse_document(html);
    let Ok(items) = Selector::parse(&shape.item) else { return 0 };
    doc.select(&items).filter(|e| e.value().name() == "a" || e.select(&sel("a[href]")).next().is_some()).count()
}

/// The first series address a page lists with `shape`, to tell two pages apart.
pub fn first_item(page_url: &str, html: &str, shape: &ListShape) -> Option<String> {
    let doc = Html::parse_document(html);
    let item = doc.select(&Selector::parse(&shape.item).ok()?).next()?;
    let link = match &shape.link {
        Some(rule) => item.select(&Selector::parse(rule).ok()?).next()?,
        None => item,
    };
    Some(absolute(page_url, link.value().attr("href")?))
}

/// Pages of the whole catalogue to try for "Popular": the site's own menu links first.
pub fn listing_addresses(base_url: &str, home: &str) -> Vec<String> {
    let doc = Html::parse_document(home);
    let mut out = Vec::new();
    for a in select(&doc, "nav a[href], header a[href], .menu a[href], ul.navbar-nav a[href]") {
        let text = normalize(&a.text().collect::<String>());
        let wanted = [
            "popular",
            "browse",
            "all manga",
            "manga list",
            "directory",
            "series",
            "comics",
            "manga",
            "latest",
            "library",
        ];
        if wanted.iter().any(|w| text == *w || text.starts_with(&format!("{w} "))) && is_content_link(base_url, &a) {
            out.push(absolute(base_url, a.value().attr("href").unwrap_or("/")));
        }
    }
    for path in ["/manga", "/series", "/comics", "/browse", "/manga-list", "/directory", "/popular", "/latest"] {
        out.push(absolute(base_url, path));
    }
    dedup(out)
}

/// The two usual ways to ask for page N of a listing.
pub fn paged(address: &str) -> [String; 2] {
    let trimmed = address.trim_end_matches('/');
    let (path, query) = trimmed.split_once('?').map_or((trimmed, None), |(p, q)| (p, Some(q)));
    let wp = match query {
        Some(q) => format!("{path}/page/{{page}}/?{q}"),
        None => format!("{path}/page/{{page}}/"),
    };
    [with_page(address), wp]
}

/// A link that only shows when there is a next page, if the page has one.
pub fn next_page_rule(html: &str) -> Option<String> {
    let doc = Html::parse_document(html);
    ["a[rel=next]", "a.next", "li.next a", ".pagination a.next", "a.next.page-numbers"]
        .into_iter()
        .find(|css| first(&doc, css).is_some())
        .map(str::to_owned)
}

// ---------------------------------------------------------------- chapters

/// Where a series page lists its chapters.
#[derive(Debug, Clone, PartialEq)]
pub struct ChapterShape {
    pub item: String,
    pub link: Option<String>,
    pub oldest_first: bool,
    /// Chapter addresses, as listed.
    pub chapters: Vec<String>,
}

/// Finds the chapter list on a series page: the biggest group of links that read as
/// chapters ("Chapter 12", "Ep. 3", "/chapter-12/") and sit in rows of the same kind.
pub fn learn_chapters(series_url: &str, html: &str) -> Option<ChapterShape> {
    let doc = Html::parse_document(html);
    let links: Vec<ElementRef> = select(&doc, "a[href]")
        .into_iter()
        .filter(|a| is_content_link(series_url, a) && looks_like_chapter(a))
        .filter(|a| absolute(series_url, a.value().attr("href").unwrap_or("")) != series_url)
        .collect();
    // Group the links by the row that holds them.
    let mut groups: HashMap<String, Vec<(ElementRef, ElementRef)>> = HashMap::new();
    for a in &links {
        let row = std::iter::once(*a)
            .chain(ancestors(*a))
            .take(4)
            .find(|e| matches!(e.value().name(), "li" | "tr" | "div" | "a") && siblings_alike(*e) >= 2)
            .unwrap_or(*a);
        let Some(css) = signature(row).and_then(|s| with_context(&doc, row, &s)) else { continue };
        groups.entry(css).or_default().push((row, *a));
    }
    let (item, rows) = groups.into_iter().max_by_key(|(css, rows)| (rows.len(), std::cmp::Reverse(css.len())))?;
    let (first_row, first_link) = rows[0];
    let link = (first_row.id() != first_link.id()).then(|| link_rule(first_row, first_link));
    let chapters: Vec<String> =
        dedup(rows.iter().filter_map(|(_, a)| a.value().attr("href")).map(|h| absolute(series_url, h)).collect());
    let numbers: Vec<f64> = rows.iter().filter_map(|(_, a)| chapter_number(&a.text().collect::<String>())).collect();
    let oldest_first = numbers.len() >= 2 && numbers.first() < numbers.last();
    Some(ChapterShape { item, link, oldest_first, chapters })
}

fn looks_like_chapter(a: &ElementRef) -> bool {
    let text = a.text().collect::<String>().to_lowercase();
    let href = a.value().attr("href").unwrap_or("").to_lowercase();
    let words = [
        "chapter",
        "chap ",
        "ch.",
        "ch ",
        "episode",
        "ep.",
        "capítulo",
        "capitulo",
        "chapitre",
        "bölüm",
        "глава",
        "話",
        "章",
    ];
    words.iter().any(|w| text.contains(w))
        || ["/chapter", "chapter-", "/ch-", "/ch/", "/episode", "/c/"].iter().any(|w| href.contains(w))
}

/// The first number in a chapter title: "Chapter 12.5" → 12.5.
fn chapter_number(title: &str) -> Option<f64> {
    let start = title.find(|c: char| c.is_ascii_digit())?;
    let num: String = title[start..].chars().take_while(|c| c.is_ascii_digit() || *c == '.').collect();
    num.trim_end_matches('.').parse().ok()
}

// ---------------------------------------------------------------- pages

/// Where a chapter page keeps its page images.
#[derive(Debug, Clone, PartialEq)]
pub enum PageShape {
    /// `<img>` tags matching this selector.
    Images(String),
    /// A list of addresses in a script, after this text.
    Script(String),
}

/// Finds the page images of a chapter: the biggest group of pictures in one box, or a
/// list of picture addresses in a script.
pub fn learn_pages(html: &str) -> Option<(PageShape, usize)> {
    let doc = Html::parse_document(html);
    let mut groups: HashMap<String, usize> = HashMap::new();
    for img in select(&doc, "img") {
        let src = ["data-src", "data-lazy-src", "data-original", "data-url", "src"]
            .iter()
            .find_map(|a| img.value().attr(a))
            .unwrap_or("")
            .to_lowercase();
        if src.is_empty() || src.starts_with("data:") || src.ends_with(".svg") || src.ends_with(".gif") {
            continue;
        }
        if ["logo", "avatar", "icon", "banner", "/ads", "emoji"].iter().any(|w| src.contains(w)) {
            continue;
        }
        let Some(boxed) = ancestors(img).find(|e| e.value().attr("id").is_some() || e.value().attr("class").is_some())
        else {
            continue;
        };
        if ancestors(img).any(|e| matches!(e.value().name(), "header" | "nav" | "footer" | "aside")) {
            continue;
        }
        if let Some(css) = signature(boxed) {
            *groups.entry(format!("{css} img")).or_default() += 1;
        }
    }
    let best = groups.into_iter().max_by_key(|(css, n)| (*n, std::cmp::Reverse(css.len())));
    if let Some((css, n)) = best.filter(|(_, n)| *n >= 2) {
        return Some((PageShape::Images(css), n));
    }
    script_pages(html).map(|(marker, n)| (PageShape::Script(marker), n))
}

/// A `[...]` list of at least two picture addresses in a script, and the text just
/// before it (`var images = `, `"images":`), which the recipe engine looks for.
fn script_pages(html: &str) -> Option<(String, usize)> {
    let lower = html.to_ascii_lowercase();
    let mut from = 0;
    while let Some(open) = lower[from..].find('[').map(|i| i + from) {
        from = open + 1;
        let Some(close) = lower[open..].find(']').map(|i| i + open) else { break };
        let list = &lower[open..close];
        let pictures = list.matches(".jpg").count()
            + list.matches(".jpeg").count()
            + list.matches(".png").count()
            + list.matches(".webp").count();
        if pictures < 2 {
            continue;
        }
        // Walk back over `= `, `: ` and quotes to the name before the list.
        let before = &html[..open];
        let trimmed = before.trim_end();
        let trimmed = trimmed.strip_suffix(['=', ':']).unwrap_or(trimmed).trim_end();
        let name_start = trimmed
            .char_indices()
            .rev()
            .find(|(_, c)| !(c.is_alphanumeric() || matches!(c, '_' | '$' | '"' | '\'')))
            .map_or(0, |(i, c)| i + c.len_utf8());
        if name_start >= trimmed.len() {
            continue;
        }
        // Start at "var"/"let"/"const" when the name follows one, for a marker that is rarely repeated.
        let marker = &html[name_start..open];
        return Some((marker.to_owned(), pictures));
    }
    None
}

// ---------------------------------------------------------------- the recipe

/// Everything the maker learnt, written as a recipe for the `recipe` template.
pub struct Learnt<'a> {
    pub facts: &'a SiteFacts,
    pub popular: String,
    pub search: String,
    pub list: &'a ListShape,
    pub next_page: Option<String>,
    pub chapters: &'a ChapterShape,
    pub pages: &'a PageShape,
}

pub fn recipe(l: &Learnt) -> Value {
    let mut list = json!({ "item": l.list.item });
    if let Some(link) = &l.list.link {
        list["link"] = json!(link);
    }
    if let Some(title) = &l.list.title {
        list["title"] = json!(title);
    }
    if let Some(next) = &l.next_page {
        list["next_page"] = json!(next);
    }
    let mut chapters = json!({ "item": l.chapters.item });
    if let Some(link) = &l.chapters.link {
        chapters["link"] = json!(link);
    }
    if l.chapters.oldest_first {
        chapters["oldest_first"] = json!(true);
    }
    let pages = match l.pages {
        PageShape::Images(css) => json!({ "image": css }),
        PageShape::Script(marker) => json!({ "script": marker }),
    };
    json!({
        "id": plugin_id(&l.facts.base_url),
        "name": l.facts.name,
        "version": "1.0.0",
        "description": format!("Made in Noctra for {}", host(&l.facts.base_url)),
        "lang": l.facts.lang,
        "base_url": l.facts.base_url,
        "popular": relative(&l.facts.base_url, &l.popular),
        "search": relative(&l.facts.base_url, &l.search),
        "list": list,
        "chapters": chapters,
        "pages": pages,
    })
}

/// A plugin made in the app, as a file people can share: which template runs it and
/// the site settings it gets.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct PluginFile {
    pub noctra_plugin: u32,
    pub template: String,
    pub site: noctra_plugin_api::SiteConfig,
}

impl PluginFile {
    pub fn new(template: &str, site: noctra_plugin_api::SiteConfig) -> Self {
        Self { noctra_plugin: 1, template: template.to_owned(), site }
    }

    pub fn parse(text: &str) -> Result<Self, String> {
        let file: Self =
            serde_json::from_str(text.trim()).map_err(|_| "This isn't a Noctra plugin file.".to_owned())?;
        if file.noctra_plugin != 1 {
            return Err("This plugin file is from a newer Noctra. Update the app first.".into());
        }
        if site_address(&file.site.base_url).is_none() || !file.site.id.starts_with("made-") {
            return Err("This plugin file is damaged.".into());
        }
        Ok(file)
    }
}

// ---------------------------------------------------------------- helpers

fn sel(css: &str) -> Selector {
    Selector::parse(css).expect("built-in selector")
}

fn select<'a>(doc: &'a Html, css: &str) -> Vec<ElementRef<'a>> {
    Selector::parse(css).map(|s| doc.select(&s).collect()).unwrap_or_default()
}

fn first<'a>(doc: &'a Html, css: &str) -> Option<ElementRef<'a>> {
    Selector::parse(css).ok().and_then(|s| doc.select(&s).next())
}

fn ancestors(el: ElementRef<'_>) -> impl Iterator<Item = ElementRef<'_>> {
    el.ancestors().filter_map(ElementRef::wrap)
}

/// `tag.class1.class2` for an element, from its tag and its stable-looking classes.
/// `None` for a bare `div` or `span`, which says nothing.
fn signature(el: ElementRef) -> Option<String> {
    let tag = el.value().name();
    let classes: Vec<&str> = el.value().classes().filter(|c| is_stable_class(c)).take(2).collect();
    if classes.is_empty() {
        return (!matches!(tag, "div" | "span" | "p")).then(|| tag.to_owned());
    }
    Some(format!("{tag}.{}", classes.join(".")))
}

/// Classes made by tools for one build (`css-1x2y3z`, `sc-abc123`, `jsx-123`) or for one
/// state (`active`) change between pages: leave them out of selectors.
fn is_stable_class(c: &str) -> bool {
    let digits = c.chars().filter(char::is_ascii_digit).count();
    !(c.starts_with("css-") || c.starts_with("sc-") || c.starts_with("jsx-") || digits > 3)
        && !matches!(c, "active" | "selected" | "show" | "hidden" | "current" | "odd" | "even" | "first" | "last")
        && !c.contains(':')
        && !c.contains('[')
        && c.chars().all(|ch| ch.is_ascii_alphanumeric() || ch == '-' || ch == '_')
}

/// Narrows `css` with the nearest box around `el` that has an id (`#chapterlist li`)
/// or else a class, when the page uses `css` elsewhere too.
fn with_context(doc: &Html, el: ElementRef, css: &str) -> Option<String> {
    Selector::parse(css).ok()?;
    if css.contains('.') && select(doc, css).len() <= 1 {
        return Some(css.to_owned());
    }
    for parent in ancestors(el).take(6) {
        if let Some(id) = parent.value().attr("id").filter(|id| is_stable_class(id) && !id.is_empty()) {
            let narrowed = format!("#{id} {css}");
            if Selector::parse(&narrowed).is_ok() {
                return Some(narrowed);
            }
        }
        if let Some(sig) = signature(parent).filter(|s| s.contains('.')) {
            let narrowed = format!("{sig} {css}");
            if Selector::parse(&narrowed).is_ok() {
                return Some(narrowed);
            }
        }
    }
    css.contains('.').then(|| css.to_owned())
}

/// How many of `el`'s siblings (itself included) share its tag and classes.
fn siblings_alike(el: ElementRef) -> usize {
    let Some(parent) = el.parent() else { return 1 };
    let key = (el.value().name(), el.value().attr("class"));
    parent
        .children()
        .filter_map(ElementRef::wrap)
        .filter(|s| (s.value().name(), s.value().attr("class")) == key)
        .count()
}

/// A selector for `link` inside `card`: its own classes, or just `a`.
fn link_rule(card: ElementRef, link: ElementRef) -> String {
    if let Some(sig) = signature(link).filter(|s| s.contains('.')) {
        return sig;
    }
    // The first link in the card is the one, unless another comes before it.
    let first_link = card.select(&sel("a[href]")).next();
    if first_link.is_some_and(|f| f.id() == link.id()) {
        return "a".into();
    }
    match ancestors(link).take_while(|a| a.id() != card.id()).find_map(signature) {
        Some(parent) => format!("{parent} a"),
        None => "a".into(),
    }
}

/// A link to a page on the site itself, not to its menu, an account or another site.
fn is_content_link(page_url: &str, a: &ElementRef) -> bool {
    let Some(href) = a.value().attr("href") else { return false };
    if href.starts_with('#') || href.starts_with("javascript:") || href.starts_with("mailto:") {
        return false;
    }
    let url = absolute(page_url, href);
    host(&url).trim_start_matches("www.") == host(page_url).trim_start_matches("www.")
}

fn absolute(base: &str, href: &str) -> String {
    match url::Url::parse(base).and_then(|b| b.join(href.trim())) {
        Ok(u) => u.to_string(),
        Err(_) => href.to_owned(),
    }
}

/// An address on the site without its scheme and host, as recipes keep them.
fn relative(base_url: &str, address: &str) -> String {
    let prefix = base_url.trim_end_matches('/');
    let stripped = address.strip_prefix(prefix).unwrap_or(address);
    // `{query}` and `{page}` were percent-encoded by the URL parser.
    let stripped = stripped.replace("%7Bquery%7D", "{query}").replace("%7Bpage%7D", "{page}");
    if stripped.is_empty() { "/".into() } else { stripped }
}

fn host(url: &str) -> &str {
    let rest = url.split("://").nth(1).unwrap_or(url);
    rest.split(['/', '?', '#', ':']).next().unwrap_or("")
}

fn clean(s: &str) -> String {
    s.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Lowercase letters and digits with single spaces, for comparing titles.
fn normalize(s: &str) -> String {
    let mapped: String = s.chars().map(|c| if c.is_alphanumeric() { c.to_ascii_lowercase() } else { ' ' }).collect();
    mapped.split_whitespace().collect::<Vec<_>>().join(" ")
}

fn dedup(items: Vec<String>) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    for item in items {
        if !out.contains(&item) {
            out.push(item);
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    const HOME: &str = r#"<html lang="en-GB"><head>
        <title>Moonlit Comics - Read manga online</title>
        <link rel="icon" href="/favicon.png">
      </head><body>
        <header><nav><a href="/">Home</a><a href="/series">Series</a></nav>
          <form action="/find"><input type="text" name="keyword"><input type="hidden" name="type" value="manga"></form>
        </header>
      </body></html>"#;

    const RESULTS: &str = r#"<html><body><header><a href="/"><img src="/logo.png"></a></header>
        <div class="grid">
          <div class="card"><a class="cover" href="/series/blue-moon"><img src="/c/1.jpg" alt="Blue Moon"></a>
            <a href="/genre/action">Action</a><h3 class="name">Blue Moon</h3></div>
          <div class="card"><a class="cover" href="/series/red-sun"><img src="/c/2.jpg" alt="Red Sun"></a>
            <a href="/genre/drama">Drama</a><h3 class="name">Red Sun</h3></div>
        </div><a rel="next" href="?page=2">Next</a></body></html>"#;

    const SERIES: &str = r#"<html><body><h1>Blue Moon</h1>
        <a href="/series/blue-moon/chapter-1">Read first</a>
        <ul id="chapters">
          <li class="row"><a href="/series/blue-moon/chapter-3">Chapter 3</a><span>2 days ago</span></li>
          <li class="row"><a href="/series/blue-moon/chapter-2">Chapter 2</a><span>1 week ago</span></li>
          <li class="row"><a href="/series/blue-moon/chapter-1">Chapter 1</a><span>1 month ago</span></li>
        </ul>
        <div class="sidebar"><a href="/series/red-sun/chapter-9">Red Sun Chapter 9</a></div></body></html>"#;

    const CHAPTER: &str = r#"<html><body><header><img src="/logo.png"></header>
        <div class="reader"><img data-src="/p/1.webp"><img data-src="/p/2.webp"><img data-src="/p/3.webp"></div>
        <div class="related"><img src="/c/7.jpg"></div></body></html>"#;

    #[test]
    fn reads_the_home_page() {
        let facts = site_facts("https://moonlit.example", HOME);
        assert_eq!(facts.name, "Moonlit Comics");
        assert_eq!(facts.lang, "en");
        assert_eq!(facts.icon_url.as_deref(), Some("https://moonlit.example/favicon.png"));
        assert_eq!(facts.theme, None);
        let madara = site_facts("https://x.example", r#"<link href="/wp-content/themes/madara/style.css">"#);
        assert_eq!(madara.theme, Some(("madara", "Madara")));
        let themesia = site_facts("https://x.example", r#"<script>ts_reader.run({"images":[]})</script>"#);
        assert_eq!(themesia.theme.map(|t| t.0), Some("mangathemesia"));
    }

    #[test]
    fn addresses() {
        assert_eq!(site_address("moonlit.example/series/x").as_deref(), Some("https://moonlit.example"));
        assert_eq!(site_address("http://moonlit.example").as_deref(), Some("http://moonlit.example"));
        assert_eq!(site_address("not a site"), None);
        assert_eq!(plugin_id("https://www.moon-lit.example"), "made-moon-lit-example");
        let search = search_addresses("https://moonlit.example", HOME);
        assert_eq!(search[0], "https://moonlit.example/find?keyword={query}&type=manga");
        assert_eq!(fill(&search[0], "blue moon"), "https://moonlit.example/find?keyword=blue+moon&type=manga");
        assert_eq!(with_page("/find?keyword={query}"), "/find?keyword={query}&page={page}");
        assert_eq!(paged("https://m.example/series")[1], "https://m.example/series/page/{page}/");
        assert_eq!(listing_addresses("https://moonlit.example", HOME)[0], "https://moonlit.example/series");
    }

    #[test]
    fn learns_the_series_cards() {
        let (shape, href) = learn_list("https://moonlit.example/find?keyword=blue", RESULTS, "blue moon").unwrap();
        assert_eq!(href, "https://moonlit.example/series/blue-moon");
        assert_eq!(shape.item, "div.grid div.card");
        assert_eq!(shape.link.as_deref(), Some("a.cover"));
        assert_eq!(shape.title.as_deref(), Some("h3.name"), "the link is only a picture");
        assert_eq!(count_items(RESULTS, &shape), 2);
        assert_eq!(first_item("https://moonlit.example/", RESULTS, &shape).as_deref(), Some(href.as_str()));
        assert_eq!(next_page_rule(RESULTS).as_deref(), Some("a[rel=next]"));
        assert!(learn_list("https://moonlit.example/", RESULTS, "Green Star").is_none());
    }

    #[test]
    fn learns_the_chapter_list() {
        let shape = learn_chapters("https://moonlit.example/series/blue-moon", SERIES).unwrap();
        assert_eq!(shape.item, "#chapters li.row");
        assert_eq!(shape.link.as_deref(), Some("a"));
        assert!(!shape.oldest_first);
        assert_eq!(shape.chapters.len(), 3);
        assert_eq!(shape.chapters[0], "https://moonlit.example/series/blue-moon/chapter-3");
    }

    #[test]
    fn learns_the_pages() {
        assert_eq!(learn_pages(CHAPTER), Some((PageShape::Images("div.reader img".into()), 3)));
        let script = r#"<script>var images = ["https://cdn.x/1.jpg", "https://cdn.x/2.jpg"];</script>"#;
        assert_eq!(learn_pages(script), Some((PageShape::Script("images = ".into()), 2)));
    }

    #[test]
    fn writes_a_recipe_the_engine_reads() {
        let facts = site_facts("https://moonlit.example", HOME);
        let (list, _) = learn_list("https://moonlit.example/find", RESULTS, "Blue Moon").unwrap();
        let chapters = learn_chapters("https://moonlit.example/series/blue-moon", SERIES).unwrap();
        let (pages, _) = learn_pages(CHAPTER).unwrap();
        let recipe = recipe(&Learnt {
            facts: &facts,
            popular: "https://moonlit.example/series?page={page}".into(),
            search: "https://moonlit.example/find?keyword={query}&page={page}".into(),
            list: &list,
            next_page: Some("a[rel=next]".into()),
            chapters: &chapters,
            pages: &pages,
        });
        assert_eq!(recipe["id"], "made-moonlit-example");
        assert_eq!(recipe["popular"], "/series?page={page}");
        assert_eq!(recipe["search"], "/find?keyword={query}&page={page}");
        assert_eq!(recipe["list"]["link"], "a.cover");
        assert_eq!(recipe["pages"]["image"], "div.reader img");
    }

    #[test]
    fn plugin_files() {
        let site = noctra_plugin_api::SiteConfig {
            id: "made-moonlit-example".into(),
            name: "Moonlit".into(),
            base_url: "https://moonlit.example".into(),
            lang: "en".into(),
            ..Default::default()
        };
        let text = serde_json::to_string(&PluginFile::new("recipe", site.clone())).unwrap();
        assert_eq!(PluginFile::parse(&text).unwrap().site, site);
        assert!(PluginFile::parse("hello").is_err());
        assert!(PluginFile::parse(&text.replace("made-", "")).is_err());
    }
}
