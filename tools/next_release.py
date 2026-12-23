#!/usr/bin/env python3
"""Record the version about to be released and prepare the next one; never publish.

Run on the commit of main to release, before publishing it, and land the change. main
then lists the version before the Marketplace does. Edits gradle.properties, the README's
ZIP name, tools/integration/released-versions.txt and the next version's release notes,
and prints the commit to tag.
"""
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "tools" / "integration"))
from release_guard import VERSION, parse_record

RECORD = "tools/integration/released-versions.txt"
KEPT_SECTIONS = ("Known issues", "Tested with")


def key(version):
    return tuple(int(part) for part in version.split("."))


def following(version):
    """The next COUNT of the same month."""
    month, count = version.rsplit(".", 1)
    return f"{month}.{int(count) + 1}"


def next_notes(notes, version):
    """The first notes of the version after `version`: the sections that still apply."""
    sections = re.findall(r"^## ([^\n]+)\n(.*?)(?=^## |\Z)", notes, re.M | re.S)
    kept = [f"## {title}\n\n{body.strip()}\n" for title, body in sections if title in KEPT_SECTIONS]
    return "\n".join([f"Changes since {version}.\n", *kept])


def replace_once(text, old, new, where):
    if text.count(old) != 1:
        raise ValueError(f"{where} must contain {old!r} once.")
    return text.replace(old, new)


def prepare(root, upcoming=None):
    """Record pluginVersion and move the tree to `upcoming`; return both versions."""
    properties = (root / "gradle.properties").read_text()
    versions = re.findall(r"^pluginVersion = (\S+)$", properties, re.M)
    if len(versions) != 1 or not VERSION.fullmatch(versions[0]):
        raise ValueError("gradle.properties must have one pluginVersion = YEAR.MONTH.COUNT.")
    version = versions[0]
    upcoming = upcoming or following(version)
    if not VERSION.fullmatch(upcoming) or key(upcoming) <= key(version):
        raise ValueError(f"The next version must be a YEAR.MONTH.COUNT after {version}.")
    record = (root / RECORD).read_text()
    recorded = parse_record(record, RECORD)
    for used in (version, upcoming):
        if used in recorded:
            raise ValueError(f"{used} is already in {RECORD}.")
    notes = root / "docs/release-notes"
    if (notes / f"{upcoming}.md").exists():
        raise ValueError(f"docs/release-notes/{upcoming}.md already exists.")
    archive = "hgl-jetbrains-plugin-{}.zip"
    # Every check and read comes before the first write, so a refusal changes nothing.
    changes = {
        root / "gradle.properties": replace_once(
            properties, f"pluginVersion = {version}\n", f"pluginVersion = {upcoming}\n",
            "gradle.properties"),
        root / "README.md": replace_once(
            (root / "README.md").read_text(), archive.format(version), archive.format(upcoming),
            "README.md"),
        notes / f"{upcoming}.md": next_notes((notes / f"{version}.md").read_text(), version),
        root / RECORD: record.rstrip("\n") + f"\n{version}\n",
    }
    for path, text in changes.items():
        path.write_text(text)
    return version, upcoming


if __name__ == "__main__":
    try:
        if len(sys.argv) > 2:
            raise ValueError("Usage: next_release.py [NEXT_VERSION]")
        commit = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
        released, upcoming = prepare(ROOT, *sys.argv[1:])
        print(f"Recorded {released} and prepared {upcoming}. Land this on main, then "
              f"release {released} from {commit}.")
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        sys.exit(f"Release preparation failed: {error}")
