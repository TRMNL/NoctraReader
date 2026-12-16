//! Text helpers that most scrapers need.

/// Collapses whitespace runs to single spaces and trims.
pub fn collapse_whitespace(s: &str) -> String {
    s.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Resolves `href` against `base` (`https://site.com`). Handles absolute,
/// protocol-relative and root-relative links.
pub fn absolute_url(base: &str, href: &str) -> String {
    let href = href.trim();
    if href.starts_with("http://") || href.starts_with("https://") {
        href.to_owned()
    } else if let Some(rest) = href.strip_prefix("//") {
        format!("https://{rest}")
    } else if href.starts_with('/') {
        format!("{}{href}", base.trim_end_matches('/'))
    } else {
        format!("{}/{href}", base.trim_end_matches('/'))
    }
}

/// Extracts the chapter number from labels such as `Chapter 129 - Loyalty`,
/// `Ch. 12.5` or a URL ending in `/chapter/8`.
pub fn parse_chapter_number(label: &str) -> Option<f64> {
    let lower = label.to_ascii_lowercase();
    let start = ["chapter", "ch."].iter().filter_map(|k| lower.rfind(k).map(|i| i + k.len())).max().unwrap_or(0);
    let tail = &lower[start..];
    let begin = tail.find(|c: char| c.is_ascii_digit())?;
    let digits: String = tail[begin..].chars().take_while(|c| c.is_ascii_digit() || *c == '.').collect();
    digits.trim_end_matches('.').parse().ok()
}

/// Converts relative dates (`2 days ago`, `Just now`, `last week`) to Unix
/// seconds, relative to `now`.
pub fn parse_relative_date(label: &str, now: i64) -> Option<i64> {
    const MIN: i64 = 60;
    const HOUR: i64 = 60 * MIN;
    const DAY: i64 = 24 * HOUR;
    let s = label.trim().to_ascii_lowercase();
    if s.is_empty() {
        return None;
    }
    if s.contains("just now") || s == "now" || s.contains("today") {
        return Some(now);
    }
    if s.contains("yesterday") {
        return Some(now - DAY);
    }
    let mut words = s.split_whitespace();
    let first = words.next()?;
    let amount: i64 = match first {
        "a" | "an" | "last" | "one" => 1,
        n => n.parse().ok()?,
    };
    let unit = words.next()?;
    let seconds = match unit.trim_end_matches('s') {
        "second" | "sec" => 1,
        "minute" | "min" => MIN,
        "hour" | "hr" => HOUR,
        "day" => DAY,
        "week" => 7 * DAY,
        "month" => 30 * DAY,
        "year" => 365 * DAY,
        _ => return None,
    };
    Some(now - amount * seconds)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn urls() {
        let b = "https://site.com/";
        assert_eq!(absolute_url(b, "/comics/x"), "https://site.com/comics/x");
        assert_eq!(absolute_url(b, "//cdn.site.com/a.webp"), "https://cdn.site.com/a.webp");
        assert_eq!(absolute_url(b, "https://o.com/y"), "https://o.com/y");
        assert_eq!(absolute_url(b, "comics/x"), "https://site.com/comics/x");
    }

    #[test]
    fn chapter_numbers() {
        assert_eq!(parse_chapter_number("Chapter 129 - Loyalty"), Some(129.0));
        assert_eq!(parse_chapter_number("Ch. 12.5"), Some(12.5));
        assert_eq!(parse_chapter_number("/comics/x-1/chapter/8"), Some(8.0));
        assert_eq!(parse_chapter_number("Prologue"), None);
    }

    #[test]
    fn relative_dates() {
        let now = 1_000_000;
        assert_eq!(parse_relative_date("Just now", now), Some(now));
        assert_eq!(parse_relative_date("2 days ago", now), Some(now - 2 * 86_400));
        assert_eq!(parse_relative_date("last week", now), Some(now - 7 * 86_400));
        assert_eq!(parse_relative_date("12 hours ago", now), Some(now - 12 * 3_600));
        assert_eq!(parse_relative_date("an hour ago", now), Some(now - 3_600));
        assert_eq!(parse_relative_date("whenever", now), None);
    }
}
