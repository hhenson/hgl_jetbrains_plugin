"""Reject a pluginVersion that names an already released version.

Release tags are published on GitHub, and a checkout such as the forge gate
may not carry them. tools/integration/released-versions.txt records the
released versions in the tree; a tag, where this checkout has one, also
supplies its commit so the release commit itself still passes.
"""
from pathlib import Path
import re
import subprocess


ROOT = Path(__file__).resolve().parents[2]
RECORD = Path(__file__).resolve().parent / "released-versions.txt"
VERSION = re.compile(r"[1-9][0-9]{3}\.([1-9]|1[0-2])\.[1-9][0-9]*")


def plugin_version():
    text = (ROOT / "gradle.properties").read_text()
    return re.search(r"^pluginVersion\s*=\s*(\S+)\s*$", text, re.M).group(1)


def recorded_versions(record=RECORD):
    """{version: None} of the released versions recorded in the tree."""
    versions = {}
    for number, line in enumerate(Path(record).read_text().splitlines(), 1):
        entry = line.partition("#")[0].strip()
        if entry:
            if not VERSION.fullmatch(entry):
                raise ValueError(f"{record}:{number}: {entry!r} is not YEAR.MONTH.COUNT")
            versions[entry] = None
    return versions


def tag_versions():
    """{tag: commit} of the YEAR.MONTH.COUNT tags in this checkout."""
    out = subprocess.check_output(
        ["git", "tag", "--list", "--format=%(refname:strip=2) %(*objectname) %(objectname)"],
        cwd=ROOT, text=True)
    tags = {}
    for line in out.splitlines():
        name, *shas = line.split()
        if VERSION.fullmatch(name):
            tags[name] = shas[0]  # the peeled commit of an annotated tag, else the commit
    return tags


def released_versions(record=RECORD):
    """{version: commit or None} of the released versions.

    The record covers releases whose tags this checkout lacks. A tag's commit
    lets the release commit itself pass the guard; without one the version is
    released wherever it is prepared.
    """
    released = recorded_versions(record)
    released.update(tag_versions())
    return released


def head():
    return subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()


def missing_from_record(tags, recorded, head):
    """Release versions tagged at a commit other than `head` that the record omits.

    A checkout that has the published tags checks the record against them, so a
    release published since the record was last updated is caught before the
    next one is prepared. A tag at `head` is the release being prepared here.
    """
    return sorted(tag for tag, commit in tags.items() if tag not in recorded and commit != head)


def latest_release(released, version):
    month = version.rsplit(".", 1)[0]
    counts = [int(t.rsplit(".", 1)[1]) for t in released if t.rsplit(".", 1)[0] == month]
    return f"{month}.{max(counts)}" if counts else month


def reuse_problems(version, released, head):
    """Why `version` cannot be prepared: it is released at a commit other than `head`."""
    if version not in released:
        return []
    commit = released[version]
    if commit == head:
        return []
    where = f" at {commit[:8]}" if commit else ""
    return [f"pluginVersion {version} is already released{where}; "
            f"use the next COUNT after {latest_release(released, version)}"]
