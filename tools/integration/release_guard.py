"""Reject a pluginVersion that names an already released version.

Release tags are published on GitHub, and a checkout such as the forge gate
may not carry them. tools/integration/released-versions.txt records the
released versions in the tree, each from just before its publication
(tools/next_release.py); a tag, where this checkout has one, also
supplies its commit so the release commit itself still passes.

The plugin is published to the JetBrains Marketplace, whose public API lists
the released versions. The forge gate checks the record against that list, so
an omission is caught where no release tags are available.
"""
from pathlib import Path
import json
import re
import subprocess
import urllib.parse
import urllib.request


ROOT = Path(__file__).resolve().parents[2]
RECORD = Path(__file__).resolve().parent / "released-versions.txt"
MARKETPLACE = "https://plugins.jetbrains.com/api"
VERSION = re.compile(r"[1-9][0-9]{3}\.([1-9]|1[0-2])\.[1-9][0-9]*")


def plugin_property(name):
    text = (ROOT / "gradle.properties").read_text()
    return re.search(rf"^{name}\s*=\s*(\S+)\s*$", text, re.M).group(1)


def plugin_version():
    return plugin_property("pluginVersion")


def parse_record(text, name=RECORD):
    """{version: None} of the versions a record's text lists."""
    versions = {}
    for number, line in enumerate(text.splitlines(), 1):
        entry = line.partition("#")[0].strip()
        if entry:
            if not VERSION.fullmatch(entry):
                raise ValueError(f"{name}:{number}: {entry!r} is not YEAR.MONTH.COUNT")
            versions[entry] = None
    return versions


def recorded_versions(record=RECORD):
    """{version: None} of the released versions recorded in the tree."""
    return parse_record(Path(record).read_text(), record)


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


def marketplace_versions(group=None, timeout=20, page_size=100, fetch=None):
    """The YEAR.MONTH.COUNT versions the JetBrains Marketplace publishes.

    The updates endpoint is paginated (pages start at 1, and a short or empty
    page ends the walk). Every page is read so a version on a later page is
    not missed; a failed page raises rather than returning a partial list.
    """
    group = plugin_property("pluginGroup") if group is None else group
    fetch = _marketplace if fetch is None else fetch
    try:
        search = fetch(f"/searchPlugins?search={urllib.parse.quote(group)}&max=10", timeout)
        if not isinstance(search, dict):
            raise ValueError("the Marketplace search response is not an object")
        plugin = next((p for p in search.get("plugins", []) if p.get("xmlId") == group), None)
        if plugin is None:
            raise LookupError(f"the Marketplace lists no plugin {group}")
        versions = set()
        seen = set()
        page = 1
        while True:
            updates = fetch(f"/plugins/{plugin['id']}/updates?size={page_size}&page={page}", timeout)
            if not isinstance(updates, list):
                raise ValueError(f"the Marketplace updates page {page} is not a list")
            if not updates:
                break
            identities = {update.get("id") for update in updates}
            if identities <= seen:
                raise ValueError(f"the Marketplace returned page {page} again")
            seen |= identities
            versions.update(update.get("version", "") for update in updates
                            if VERSION.fullmatch(update.get("version", "")))
            if len(updates) < page_size:
                break
            page += 1
        return versions
    except (OSError, ValueError) as error:
        raise RuntimeError(f"the Marketplace release inventory is unavailable: {error}") from error


def _marketplace(path, timeout):
    request = urllib.request.Request(MARKETPLACE + path,
                                     headers={"User-Agent": "hgl-jetbrains-plugin-release-guard"})
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return json.load(response)


def unrecorded_published(published, recorded):
    """Published versions the record omits."""
    return sorted(set(published) - set(recorded))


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
