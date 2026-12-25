"""Builds the website: the home page in site/, plus the guides and update log.

The guides are the wiki pages in docs/wiki and the update log is CHANGELOG.md, so
neither has a second copy to keep up to date.

    pip install markdown-it-py==4.4.0
    python3 .github/scripts/build_site.py _site/NoctraReader
    python3 -m http.server -d _site     # then open http://localhost:8000/NoctraReader/
"""

import datetime
import html
import json
import re
import shutil
import struct
import sys
from pathlib import Path

from markdown_it import MarkdownIt

ROOT = Path(__file__).resolve().parents[2]
SITE = ROOT / "site"
WIKI = ROOT / "docs" / "wiki"
IMAGES = ROOT / "docs" / "images"

SLUG = "TRMNL/NoctraReader"
REPO = f"https://github.com/{SLUG}"
ORIGIN = "https://trmnl.github.io"
BASE = "/NoctraReader/"
URL = ORIGIN + BASE

# The content="..." value of the HTML tag Google Search Console gives you.
GOOGLE_VERIFICATION = ""

# Search results show these. Other guides use their first paragraph.
DESCRIPTIONS = {
    "Downloads.md": "Download manga chapters in Noctra to read offline, have new ones download by "
    "themselves, and find the files on your phone.",
    "Fixing-problems.md": "What to do in NoctraReader when Cloudflare keeps asking, pages don't "
    "load, a source stops working or notifications don't come.",
    "Home.md": "How to install NoctraReader, add manga sources, download chapters, track on "
    "MyAnimeList and AniList, back up your library and fix problems.",
    "Privacy.md": "What leaves your phone when you use NoctraReader, what's in a crash report, "
    "and how the app lock and incognito mode work.",
    "Reader.md": "Reading modes, tap zones, zoom, page bookmarks and the night filter in the "
    "NoctraReader manga reader.",
    "Sync-between-devices.md": "Keep the same manga library and reading progress on your phone "
    "and tablet over Wi-Fi or a hotspot, with no account.",
}

RAW_IMAGES = f"https://raw.githubusercontent.com/{SLUG}/main/docs/images/"
md = MarkdownIt("commonmark", {"html": True}).enable("table")


def image_size(path: Path) -> tuple[int, int]:
    data = path.read_bytes()
    if data.startswith(b"\x89PNG"):
        return struct.unpack(">II", data[16:24])
    at = 2  # JPEG: walk the segments to the frame header
    while at < len(data):
        marker, length = data[at + 1], int.from_bytes(data[at + 2 : at + 4], "big")
        if 0xC0 <= marker <= 0xCF and marker not in (0xC4, 0xC8, 0xCC):
            height, width = struct.unpack(">HH", data[at + 5 : at + 9])
            return width, height
        at += 2 + length
    raise ValueError(f"no size in {path}")


def shot(name: str, alt: str, loading: str = "lazy", extra: str = "") -> str:
    width, height = image_size(IMAGES / "screenshots" / name)
    return (
        f'<img src="{BASE}images/screenshots/{name}" width="{width}" height="{height}" '
        f'alt="{html.escape(alt)}" loading="{loading}"{extra}>'
    )


def slug(name: str) -> str:
    return name.removesuffix(".md").lower()


def guide_path(name: str) -> str:
    return "guides/" if name == "Home.md" else f"guides/{slug(name)}/"


def plain(fragment: str) -> str:
    return " ".join(html.unescape(re.sub(r"<[^>]+>", "", fragment)).split())


def shorten(text: str, limit: int = 158) -> str:
    """Whole sentences up to the limit, or a cut at a word if the first is too long."""
    if len(text) <= limit:
        return text
    end = max(text.rfind(mark, 0, limit) for mark in (". ", "? "))
    if end > 50:
        return text[: end + 1]
    return text[:limit].rsplit(" ", 1)[0].rstrip(",;:") + "..."


def render(text: str) -> str:
    """Markdown to HTML, with GitHub's heading anchors and links that work on the site."""

    def link(match: re.Match) -> str:
        return f'href="{BASE}{guide_path(match[1])}{match[2] or ""}"'

    def heading(match: re.Match) -> str:
        anchor = re.sub(r"[^\w\- ]", "", plain(match[2]).lower()).strip().replace(" ", "-")
        return f'<h{match[1]} id="{anchor}">{match[2]}</h{match[1]}>'

    def picture(match: re.Match) -> str:
        tag = match[0]
        name = re.search(r'screenshots/([^"]+)"', tag)[1]
        alt = html.unescape(re.search(r'alt="([^"]*)"', tag)[1])
        width = re.search(r'width="(\d+)"', tag)[1]
        return shot(name, alt, extra=f' class="shot" style="width:{width}px"')

    out = md.render(text)
    out = re.sub(r'href="(?!https?:)([^"#]+\.md)(#[^"]*)?"', link, out)
    out = re.sub(r"<h([2-6])>(.*?)</h\1>", heading, out)
    out = re.sub(rf'<img src="{re.escape(RAW_IMAGES)}screenshots/[^>]*>', picture, out)
    return out.replace("<table>", '<div class="tbl"><table>').replace("</table>", "</table></div>")


def layout(path: str, title: str, description: str, body: str, head: str = "") -> str:
    nav = "".join(
        f'<a href="{BASE}{to}"{" aria-current=page" if path == to else ""}>{label}</a>'
        for to, label in (("guides/", "Guides"), ("whats-new/", "What's new"))
    )
    verify = (
        f'<meta name="google-site-verification" content="{GOOGLE_VERIFICATION}">\n'
        if GOOGLE_VERIFICATION and path == ""
        else ""
    )
    title, description = html.escape(title), html.escape(description)
    return f"""<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>{title}</title>
<meta name="description" content="{description}">
{verify}<link rel="canonical" href="{URL}{path}">
<meta property="og:type" content="website">
<meta property="og:site_name" content="NoctraReader">
<meta property="og:title" content="{title}">
<meta property="og:description" content="{description}">
<meta property="og:url" content="{URL}{path}">
<meta property="og:image" content="{URL}share.jpg">
<meta name="twitter:card" content="summary_large_image">
<meta name="theme-color" content="#040111">
<link rel="icon" type="image/png" href="{BASE}images/icon-512.png">
<link rel="apple-touch-icon" href="{BASE}images/icon-512.png">
<link rel="stylesheet" href="{BASE}style.css">
{head}</head>
<body>
<a class="skip" href="#main">Skip to the page</a>
<header class="top"><div class="in">
<a class="brand" href="{BASE}"><img src="{BASE}moon.webp" width="36" height="36" alt="">Noctra</a>
<nav aria-label="Site">{nav}<a href="{REPO}">GitHub</a></nav>
</div></header>
<main id="main">
{body}
</main>
<footer class="foot"><div class="in">
<p>Noctra doesn't host any manga. Everything you read comes from the sources you install.</p>
<ul>
<li><a href="{REPO}/releases">All releases</a></li>
<li><a href="{REPO}Plugins">Sources</a></li>
<li><a href="https://github.com/TRMNL/Noctra-Themes">Themes</a></li>
<li><a href="{REPO}/issues">Report a problem</a></li>
</ul>
</div></footer>
</body>
</html>
"""


def home() -> str:
    body = (SITE / "home.html").read_text(encoding="utf-8")
    body = re.sub(r"\{shot:([^}]+)\}", lambda m: shot(*m[1].split("|")), body)
    body = body.replace("{base}", BASE).replace("{repo}", REPO).replace("{slug}", SLUG)
    description = (
        "NoctraReader is a free manga reader app for Android. Read manga, manhwa and webtoons "
        "offline, use Mihon extension lists, and track on MyAnimeList and AniList."
    )
    data = {
        "@context": "https://schema.org",
        "@graph": [
            {
                "@type": "WebSite",
                "name": "NoctraReader",
                "alternateName": ["Noctra", "Noctra Reader"],
                "url": URL,
            },
            {
                "@type": "MobileApplication",
                "name": "NoctraReader",
                "alternateName": "Noctra",
                "url": URL,
                "description": description,
                "operatingSystem": "Android 8.0 or newer",
                "applicationCategory": "EntertainmentApplication",
                "image": f"{URL}images/icon-512.png",
                "screenshot": f"{URL}images/screenshots/app-library.png",
                "downloadUrl": f"{REPO}/releases/latest",
                "sameAs": REPO,
                "offers": {"@type": "Offer", "price": "0", "priceCurrency": "USD"},
            },
        ],
    }
    head = f'<script type="application/ld+json">{json.dumps(data)}</script>\n'
    return layout("", "NoctraReader: free manga reader for Android", description, body, head)


def sidebar(path: str) -> tuple[str, list[tuple[str, str]]]:
    """The guide menu from _Sidebar.md, and its pages in order."""
    text = (WIKI / "_Sidebar.md").read_text(encoding="utf-8")
    pages = [(guide_path(n), t) for t, n in re.findall(r"\[([^]]+)\]\(([^)]+\.md)\)", text)]
    menu = render(text).replace("<strong>", "").replace("</strong>", "")
    menu = menu.replace(">Home</a>", ">All guides</a>")
    menu = menu.replace(f'href="{BASE}{path}"', f'href="{BASE}{path}" aria-current="page"')
    return menu, pages


def guide(name: str) -> tuple[str, str]:
    path = guide_path(name)
    text = (WIKI / name).read_text(encoding="utf-8")
    body = render(text)
    heading = plain(re.search(r"<h1>(.*?)</h1>", body)[1])
    paragraphs = [plain(p) for p in re.findall(r"<p>(.*?)</p>", body, flags=re.S)]
    description = DESCRIPTIONS.get(name) or shorten(next(p for p in paragraphs if len(p) > 40))
    title = f"{heading} | NoctraReader guide"
    if name == "Home.md":
        body = body.replace("<h1>Noctra wiki</h1>", "<h1>Noctra guides</h1>")
        title = "Guides and help | NoctraReader"
    menu, pages = sidebar(path)
    at = [p for p, _ in pages].index(path)
    if 0 < at < len(pages) - 1:
        to, label = pages[at + 1]
        body += f'<p class="next">Next: <a href="{BASE}{to}">{label}</a></p>'
    # Open on wide screens, where the summary is hidden. The script folds it on phones.
    page = (
        '<div class="band doc"><div class="in guide"><details class="side" open><summary>All guides</summary>'
        f'<nav aria-label="Guides">{menu}</nav></details>'
        '<script>if(matchMedia("(max-width:860px)").matches)'
        'document.querySelector(".side").open=false</script>'
        f'<article class="text">{body}</article></div></div>'
    )
    return path, layout(path, title, description, page)


def whats_new() -> str:
    text = (ROOT / "CHANGELOG.md").read_text(encoding="utf-8")
    releases = re.split(r"^(?=## )", text, flags=re.M)[1:]
    log = "".join(r for r in releases if not r.startswith("## Unreleased"))

    def day(match: re.Match) -> str:
        date = datetime.date.fromisoformat(match[2])
        return f"{match[1]}, {date.day} {date:%B %Y}"

    log = re.sub(r"^(## [\d.]+) — ([\d-]{10})", day, log, flags=re.M)
    body = (
        '<div class="band doc"><div class="in"><article class="text"><h1>What\'s new in Noctra</h1>'
        f"<p>Every version and what changed in it, newest first.</p>{render(log)}</article></div></div>"
    )
    # "New", "Improved" and "Fixed" repeat in every release, so they can't be anchors.
    body = re.sub(r"<h3 id=[^>]*>", "<h3>", body)
    description = "The NoctraReader update log: what's new, improved and fixed in every version."
    return layout("whats-new/", "What's new | NoctraReader", description, body)


def main() -> int:
    if len(sys.argv) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    out = Path(sys.argv[1])
    pages = {"": home(), "whats-new/": whats_new()}
    for source in sorted(WIKI.glob("*.md")):
        if not source.name.startswith("_"):
            path, page = guide(source.name)
            pages[path] = page

    if out.exists():
        shutil.rmtree(out)
    shutil.copytree(SITE, out, ignore=shutil.ignore_patterns("home.html"))
    shutil.copytree(IMAGES / "screenshots", out / "images" / "screenshots")
    shutil.copy(IMAGES / "icon-512.png", out / "images")
    for path, page in pages.items():
        (out / path).mkdir(parents=True, exist_ok=True)
        (out / path / "index.html").write_text(page, encoding="utf-8")
    missing = (
        '<div class="band doc"><div class="in text"><h1>There\'s no page here</h1>'
        f'<p>Try the <a href="{BASE}guides/">guides</a> or go to the '
        f'<a href="{BASE}">home page</a>.</p></div></div>'
    )
    page = layout("404.html", "Page not found | NoctraReader", "Page not found.", missing)
    page = re.sub(r'<link rel="canonical"[^>]*>', '<meta name="robots" content="noindex">', page)
    (out / "404.html").write_text(page, encoding="utf-8")
    urls = "".join(f"  <url><loc>{URL}{path}</loc></url>\n" for path in sorted(pages))
    (out / "sitemap.xml").write_text(
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        f'<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n{urls}</urlset>\n',
        encoding="utf-8",
    )

    problems = []
    for file in out.rglob("*.html"):
        text = file.read_text(encoding="utf-8")
        for target, anchor in re.findall(rf'(?:href|src)="{BASE}([^"#]*)(#[^"]*)?"', text):
            found = out / target / "index.html" if target.endswith("/") or not target else out / target
            if not found.is_file():
                problems.append(f"{file.relative_to(out)}: nothing at {target}")
            elif anchor and f'id="{anchor[1:]}"' not in found.read_text(encoding="utf-8"):
                problems.append(f"{file.relative_to(out)}: {target} has no {anchor}")
    if problems:
        print("\n".join(problems), file=sys.stderr)
        return 1
    print(f"{len(pages)} pages, links are fine")
    return 0


if __name__ == "__main__":
    sys.exit(main())
