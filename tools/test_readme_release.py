"""Keep the README's pins table, the release notes' "Tested with" entries and the
pinned compiler in step with gradle.properties, spec/ and tools/test-compiler.pin.

The compiler release and hgraph SDK version come from the pinned compiler's
Cargo.toml and HGRAPH_TAG, read with `git show` from a compiler clone that holds
the pin: $HGL_TEST_COMPILER_DIR, else build/test-compiler (tools/build_test_compiler.sh).
Without such a clone those two checks are skipped, unless HGL_REQUIRE_PINNED_COMPILER
is set, as CI does after building the pinned compiler; the rest need no network.

pluginVersion must not name a released version: a YEAR.MONTH.COUNT tag on a commit other
than HEAD. CI fetches the tags; without any, the check is skipped unless
HGL_REQUIRE_RELEASE_TAGS is set.
"""
import os
from pathlib import Path
import re
import subprocess
import unittest


ROOT = Path(__file__).resolve().parent.parent
SHA = r"[0-9a-f]{40}"


def read(path):
    return (ROOT / path).read_text()


def plugin_version():
    return re.search(r"^pluginVersion\s*=\s*(\S+)\s*$", read("gradle.properties"), re.M).group(1)


def submodule_pin(name):
    out = subprocess.check_output(["git", "ls-tree", "HEAD", f"spec/{name}"], cwd=ROOT, text=True)
    return out.split()[2]


def compiler_pin():
    return read("tools/test-compiler.pin").strip()


def readme_pins(readme):
    """The README's pins table as {label: value}."""
    rows = re.findall(r"^\| (.+?) \| (.+?) \|$", readme, re.M)
    return {label: value for label, value in rows if label not in ("Pin", "---")}


def readme_compiler(readme):
    """(sha, release, sdk) from the README's compiler and SDK rows."""
    pins = readme_pins(readme)
    row = next(v for k, v in pins.items() if k.startswith("hgl-compiler"))
    sha, release = re.fullmatch(rf"`({SHA})`, release (\S+)", row).groups()
    sdk = next(v for k, v in pins.items() if k.startswith("hgraph SDK"))
    return sha, release, sdk


def notes_tested_with(notes):
    """The entries of the notes' "Tested with" section."""
    section = re.search(r"^## Tested with\n(.*?)(?=^## |\Z)", notes, re.M | re.S).group(1)
    return [line[2:] for line in section.splitlines() if line.startswith("- ")]


def notes_compiler(notes):
    """(short sha, release, sdk) from the notes' compiler entry."""
    entry = next(e for e in notes_tested_with(notes) if e.startswith("hgl-compiler "))
    return re.match(r"hgl-compiler (\S+) \(`([0-9a-f]+)`\) with hgraph SDK (\S+?),? ", entry
                    ).group(2, 1, 3)


def notes_spec_core(notes):
    entry = next(e for e in notes_tested_with(notes) if e.startswith("hgl_spec "))
    return re.fullmatch(r"hgl_spec `([0-9a-f]+)` and hgl_core `([0-9a-f]+)`\.", entry).groups()


def problems(readme, notes, version, spec, core, pin, release=None, sdk=None):
    """Every way the README and notes disagree with the pins; empty when current."""
    found = []
    pins = readme_pins(readme)
    for label, value in (("hgl_spec", spec), ("hgl_core", core)):
        if pins.get(label) != f"`{value}`":
            found.append(f"README {label} pin is {pins.get(label)}, not {value}")
    r_sha, r_release, r_sdk = readme_compiler(readme)
    n_sha, n_release, n_sdk = notes_compiler(notes)
    n_spec, n_core = notes_spec_core(notes)
    if r_sha != pin:
        found.append(f"README compiler pin is {r_sha}, not {pin}")
    if not pin.startswith(n_sha) or len(n_sha) < 7:
        found.append(f"notes compiler pin is {n_sha}, not {pin[:8]}")
    if not spec.startswith(n_spec) or len(n_spec) < 7:
        found.append(f"notes hgl_spec pin is {n_spec}, not {spec[:7]}")
    if not core.startswith(n_core) or len(n_core) < 7:
        found.append(f"notes hgl_core pin is {n_core}, not {core[:7]}")
    if (r_release, r_sdk) != (n_release, n_sdk):
        found.append(f"README has compiler {r_release} and SDK {r_sdk}; "
                     f"notes have {n_release} and {n_sdk}")
    if release is not None and r_release != release:
        found.append(f"README compiler release is {r_release}, not {release}")
    if sdk is not None and r_sdk != sdk:
        found.append(f"README hgraph SDK is {r_sdk}, not {sdk}")
    if f"build/distributions/hgl-jetbrains-plugin-{version}.zip" not in readme:
        found.append(f"README install ZIP does not name {version}")
    return found


def released_versions():
    """{tag: commit} of the YEAR.MONTH.COUNT tags in this checkout."""
    out = subprocess.check_output(
        ["git", "tag", "--list", "--format=%(refname:strip=2) %(*objectname) %(objectname)"],
        cwd=ROOT, text=True)
    tags = {}
    for line in out.splitlines():
        name, *shas = line.split()
        if re.fullmatch(r"[1-9][0-9]{3}\.([1-9]|1[0-2])\.[1-9][0-9]*", name):
            tags[name] = shas[0]  # the peeled commit of an annotated tag, else the commit
    return tags


def latest_release(released, version):
    month = version.rsplit(".", 1)[0]
    counts = [int(t.rsplit(".", 1)[1]) for t in released if t.rsplit(".", 1)[0] == month]
    return f"{month}.{max(counts)}" if counts else month


def reuse_problems(version, released, head):
    """Why `version` cannot be prepared: it is a tag on a commit other than `head`."""
    if released.get(version, head) != head:
        return [f"pluginVersion {version} is already released at {released[version][:8]}; "
                f"use the next COUNT after {latest_release(released, version)}"]
    return []


def pinned_compiler_facts(pin):
    """(release, sdk) of the compiler at `pin`, or None without a clone that holds it."""
    for clone in (os.environ.get("HGL_TEST_COMPILER_DIR"), ROOT / "build/test-compiler"):
        if not clone:
            continue
        try:
            show = lambda path: subprocess.check_output(
                ["git", "-C", str(clone), "show", f"{pin}:{path}"], text=True,
                stderr=subprocess.DEVNULL)
            release = re.search(r'^\[workspace\.package\]\n(?:.*\n)*?version = "([^"]+)"',
                                show("Cargo.toml"), re.M).group(1)
            return release, show("HGRAPH_TAG").strip()
        except (subprocess.CalledProcessError, OSError):
            continue
    return None


CURRENT = dict(version="2026.12.1", spec="a" * 40, core="b" * 40, pin="c" * 40)
README = f"""Install `build/distributions/hgl-jetbrains-plugin-2026.12.1.zip`.

| Pin | Revision |
| --- | --- |
| hgl_spec | `{"a" * 40}` |
| hgl_core | `{"b" * 40}` |
| hgl-compiler (`tools/test-compiler.pin`) | `{"c" * 40}`, release 2026.12.2 |
| hgraph SDK (the compiler's `HGRAPH_TAG`) | 0.9.35 |
"""
NOTES = f"""## Editing

- Mentions hgl_spec `{"d" * 7}` in passing.

## Tested with

- hgl-compiler 2026.12.2 (`{"c" * 8}`) with hgraph SDK 0.9.35, built by a script.
- hgl_spec `{"a" * 7}` and hgl_core `{"b" * 7}`.
- CLion and RustRover.
"""


class DriftGuardTest(unittest.TestCase):
    """The guard itself: it accepts current metadata and rejects each stale value."""

    def check(self, readme=README, notes=NOTES, **override):
        return problems(readme, notes, **{**CURRENT, "release": "2026.12.2", "sdk": "0.9.35",
                                          **override})

    def test_current_metadata_passes(self):
        self.assertEqual(self.check(), [])

    def test_stale_values_fail(self):
        stale = {
            "README spec": (README.replace("a" * 40, "e" * 40), NOTES),
            "README core": (README.replace("b" * 40, "e" * 40), NOTES),
            "README compiler sha": (README.replace("c" * 40, "e" * 40), NOTES),
            "README compiler release": (README.replace("release 2026.12.2", "release 2026.12.1"), NOTES),
            "README sdk": (README.replace("| 0.9.35 |", "| 0.9.34 |"), NOTES),
            "README zip": (README.replace("2026.12.1.zip", "0.10.0.zip"), NOTES),
            "notes compiler sha": (README, NOTES.replace("c" * 8, "e" * 8)),
            "notes compiler release": (README, NOTES.replace("compiler 2026.12.2", "compiler 2026.12.1")),
            "notes sdk": (README, NOTES.replace("SDK 0.9.35", "SDK 0.9.34")),
            "notes spec": (README, NOTES.replace("hgl_spec `" + "a" * 7, "hgl_spec `" + "e" * 7)),
            "notes core": (README, NOTES.replace("hgl_core `" + "b" * 7, "hgl_core `" + "e" * 7)),
        }
        for name, (readme, notes) in stale.items():
            with self.subTest(name):
                self.assertNotEqual(self.check(readme, notes), [])

    def test_pin_elsewhere_in_notes_does_not_mask_a_stale_entry(self):
        notes = NOTES.replace("hgl_spec `" + "a" * 7, "hgl_spec `" + "e" * 7)
        notes = notes.replace("## Editing\n", f"## Editing\n\nSpec `{'a' * 7}`.\n")
        self.assertNotEqual(self.check(notes=notes), [])

    def test_pinned_compiler_facts_fail_a_stale_release_or_sdk(self):
        self.assertNotEqual(self.check(release="2026.12.3"), [])
        self.assertNotEqual(self.check(sdk="0.9.36"), [])


class ReleaseReuseTest(unittest.TestCase):
    """The guard against preparing a version that is already released."""

    RELEASED = {"2026.12.1": "1" * 40, "2026.11.3": "2" * 40}

    def test_unreleased_version_passes(self):
        self.assertEqual(reuse_problems("2026.12.2", self.RELEASED, "3" * 40), [])
        self.assertEqual(reuse_problems("2027.1.1", {}, "3" * 40), [])

    def test_released_version_fails_and_names_the_latest_release(self):
        found = reuse_problems("2026.12.1", self.RELEASED, "3" * 40)
        self.assertEqual(len(found), 1)
        self.assertIn("already released", found[0])
        self.assertTrue(found[0].endswith("COUNT after 2026.12.1"), found[0])

    def test_the_release_commit_itself_passes(self):
        self.assertEqual(reuse_problems("2026.12.1", self.RELEASED, "1" * 40), [])


class ReadmeReleaseTest(unittest.TestCase):
    """The repository's own README and notes."""

    def test_readme_and_notes_match_the_pins(self):
        version = plugin_version()
        notes = ROOT / "docs/release-notes" / f"{version}.md"
        self.assertTrue(notes.is_file(), f"missing {notes.relative_to(ROOT)}")
        pin = compiler_pin()
        self.assertRegex(pin, SHA)
        facts = pinned_compiler_facts(pin)
        release, sdk = facts if facts else (None, None)
        self.assertEqual(
            problems(read("README.md"), notes.read_text(), version,
                     submodule_pin("hgl_spec"), submodule_pin("hgl_core"), pin, release, sdk), [])

    def test_plugin_version_is_not_already_released(self):
        released = released_versions()
        if not released:
            message = "no release tags in this checkout; run git fetch --tags"
            if os.environ.get("HGL_REQUIRE_RELEASE_TAGS"):
                self.fail(message)
            self.skipTest(message)
        head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
        self.assertEqual(reuse_problems(plugin_version(), released, head), [])

    def test_compiler_release_and_sdk_were_checked_against_the_pinned_compiler(self):
        if pinned_compiler_facts(compiler_pin()) is None:
            message = "no compiler clone holding the pin; set HGL_TEST_COMPILER_DIR"
            if os.environ.get("HGL_REQUIRE_PINNED_COMPILER"):
                self.fail(message)
            self.skipTest(message)


if __name__ == "__main__":
    unittest.main()
