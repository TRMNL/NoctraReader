"""Checks the wiki pages in docs/wiki and writes them in the form GitHub's wiki wants.

Pages link to each other as `Page-Name.md`, so they work when read in the repository.
The wiki needs those links without `.md`.

    python3 .github/scripts/build_wiki.py            # only check links
    python3 .github/scripts/build_wiki.py out/       # check, then write the pages to out/
"""

import re
import sys
from pathlib import Path

SOURCE = Path(__file__).resolve().parents[2] / "docs" / "wiki"
LINK = re.compile(r"\]\((?!https?://)([^)#]*)(#[^)]*)?\)")


def anchors(text: str) -> set[str]:
    """The anchors GitHub makes from a page's headings."""
    text = re.sub(r"^```.*?^```", "", text, flags=re.M | re.S)
    titles = re.findall(r"^#+ (.+)$", text, flags=re.M)
    return {"#" + re.sub(r"[^\w\- ]", "", t.lower()).strip().replace(" ", "-") for t in titles}


def main() -> int:
    pages = {p.name: p.read_text(encoding="utf-8") for p in sorted(SOURCE.glob("*.md"))}
    problems = []
    for name, text in pages.items():
        for target, anchor in LINK.findall(text):
            page = target or name
            if page not in pages:
                problems.append(f"{name}: no page called {target}")
            elif anchor and anchor not in anchors(pages[page]):
                problems.append(f"{name}: {page} has no heading for {anchor}")
    if problems:
        print("\n".join(problems), file=sys.stderr)
        return 1
    if len(sys.argv) > 1:
        out = Path(sys.argv[1])
        for name, text in pages.items():
            text = LINK.sub(lambda m: f"]({m[1].removesuffix('.md')}{m[2] or ''})", text)
            (out / name).write_text(text, encoding="utf-8")
    print(f"{len(pages)} pages, links are fine")
    return 0


if __name__ == "__main__":
    sys.exit(main())
