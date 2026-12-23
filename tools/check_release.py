#!/usr/bin/env python3
"""Reject releases with a mismatched version, checkout or source branch, or that main does not record."""
from pathlib import Path
import re
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent / "integration"))
from release_guard import parse_record

MAIN = "refs/remotes/origin/main"
RECORD = "tools/integration/released-versions.txt"


def git(*args):
    return subprocess.check_output(["git", *args], text=True, stderr=subprocess.PIPE).strip()


def check_release(tag):
    if not re.fullmatch(r"[1-9][0-9]{3}\.([1-9]|1[0-2])\.[1-9][0-9]*", tag):
        raise ValueError("Release tag must be YEAR.MONTH.COUNT (stable versions only).")
    versions = re.findall(r"^pluginVersion\s*=\s*(\S+)\s*$", Path("gradle.properties").read_text(), re.M)
    if versions != [tag]:
        raise ValueError("Release tag must match pluginVersion in gradle.properties.")
    revision = git("rev-parse", "--verify", f"refs/tags/{tag}^{{commit}}")
    if revision != git("rev-parse", "HEAD"):
        raise ValueError("The checkout does not match the release tag.")
    try:
        git("merge-base", "--is-ancestor", revision, MAIN)
    except subprocess.CalledProcessError as error:
        raise ValueError("The tagged commit must be on origin/main.") from error
    # The tagged commit prepares this version; a later commit of main records it.
    if tag not in parse_record(git("show", f"{MAIN}:{RECORD}"), RECORD):
        raise ValueError(f"origin/main does not list {tag} in {RECORD}. Land the change of "
                         "tools/next_release.py, then run this workflow again.")
    return revision


if __name__ == "__main__":
    try:
        if len(sys.argv) != 2:
            raise ValueError("Usage: check_release.py YEAR.MONTH.COUNT")
        print(f"Validated {sys.argv[1]} at {check_release(sys.argv[1])}")
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        sys.exit(f"Release check failed: {error}")
