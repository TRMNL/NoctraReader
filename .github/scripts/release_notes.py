#!/usr/bin/env python3
"""Print one version's section of CHANGELOG.md, for the GitHub release notes.

    release_notes.py 0.3.4            # prints the notes, exits 1 if there are none
    release_notes.py --check 0.3.4    # only checks that the section exists

Every release must have a "## X.Y.Z — date" section with at least one "- item": the app
shows it as "What's new" after updating, so a release without one is refused.
"""
import re
import sys
from pathlib import Path

CHANGELOG = Path(__file__).resolve().parents[2] / "CHANGELOG.md"


def section(text: str, version: str) -> str | None:
    lines = text.splitlines()
    heading = re.compile(r"^##\s+\[?v?" + re.escape(version) + r"\]?(\s|$)")
    for start, line in enumerate(lines):
        if heading.match(line):
            body = []
            for line in lines[start + 1 :]:
                if line.startswith("## "):
                    break
                # Join wrapped lines into their item: the in-app update dialog shows
                # the notes as plain text, where hard line breaks look broken.
                if line[:1].isspace() and line.strip() and body and body[-1].lstrip().startswith(("- ", "* ")):
                    body[-1] += " " + line.strip()
                else:
                    body.append(line)
            return "\n".join(body).strip()
    return None


def main() -> int:
    args = sys.argv[1:]
    check = "--check" in args
    args = [a for a in args if a != "--check"]
    if len(args) != 1:
        print(__doc__, file=sys.stderr)
        return 2
    version = args[0].strip().removeprefix("v")
    notes = section(CHANGELOG.read_text(encoding="utf-8"), version)
    if notes is None or not re.search(r"^\s*[-*] ", notes, re.M):
        print(
            f"::error file=CHANGELOG.md::CHANGELOG.md has no entry for {version}. "
            f"Add a '## {version} — YYYY-MM-DD' section with what's new or fixed; "
            "the app shows it after the update.",
            file=sys.stderr,
        )
        return 1
    if not check:
        print(notes)
    return 0


if __name__ == "__main__":
    sys.exit(main())
