"""Preparing the next version in a copy of the files it edits; no Git and no publication."""
from pathlib import Path
import shutil
import tempfile
import unittest

import next_release
from next_release import RECORD, ROOT, prepare
from release_guard import plugin_version, recorded_versions, reuse_problems
from test_readme_release import notes_tested_with

NOTES = """Changes since 2026.12.1.

## Editing

- A change.

## Known issues

- An issue.

## Tested with

- A compiler.
"""


class NextReleaseTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.write("gradle.properties", "# Identity.\npluginVersion = 2026.12.2\n\ncore = 1\n")
        self.write("README.md", "Install `build/distributions/hgl-jetbrains-plugin-2026.12.2.zip`.\n"
                                "Use compiler 2026.12.2 or later.\n")
        self.write("docs/release-notes/2026.12.2.md", NOTES)
        self.write(RECORD, "# Released.\n2026.12.1\n")

    def write(self, path, text):
        (self.root / path).parent.mkdir(parents=True, exist_ok=True)
        (self.root / path).write_text(text)

    def files(self):
        return {str(p.relative_to(self.root)): p.read_text()
                for p in self.root.rglob("*") if p.is_file()}

    def test_records_the_version_and_moves_to_the_next(self):
        self.assertEqual(prepare(self.root), ("2026.12.2", "2026.12.3"))
        files = self.files()
        self.assertEqual(files["gradle.properties"],
                         "# Identity.\npluginVersion = 2026.12.3\n\ncore = 1\n")
        self.assertEqual(files["README.md"],
                         "Install `build/distributions/hgl-jetbrains-plugin-2026.12.3.zip`.\n"
                         "Use compiler 2026.12.2 or later.\n")
        self.assertEqual(files[RECORD], "# Released.\n2026.12.1\n2026.12.2\n")
        self.assertEqual(files["docs/release-notes/2026.12.2.md"], NOTES)
        self.assertEqual(files["docs/release-notes/2026.12.3.md"],
                         "Changes since 2026.12.2.\n\n## Known issues\n\n- An issue.\n\n"
                         "## Tested with\n\n- A compiler.\n")

    def test_a_new_month_is_named(self):
        self.assertEqual(prepare(self.root, "2027.1.1"), ("2026.12.2", "2027.1.1"))
        self.assertIn("pluginVersion = 2027.1.1\n", self.files()["gradle.properties"])

    def test_counts_are_numbers(self):
        self.assertEqual(next_release.following("2026.12.9"), "2026.12.10")
        self.assertLess(next_release.key("2026.12.9"), next_release.key("2026.12.10"))

    def refused(self, message, upcoming=None):
        before = self.files()
        with self.assertRaisesRegex((ValueError, OSError), message):
            prepare(self.root, upcoming)
        self.assertEqual(self.files(), before)

    def test_a_refusal_changes_nothing(self):
        for upcoming in ("2026.12.2", "2026.12.1", "2026.11.9", "2026.13.1", "v2026.12.3"):
            with self.subTest(upcoming=upcoming):
                self.refused("YEAR.MONTH.COUNT after 2026.12.2", upcoming)

    def test_a_recorded_version_is_refused(self):
        self.write(RECORD, "2026.12.2\n")
        self.refused("2026.12.2 is already in")

    def test_existing_notes_are_kept(self):
        self.write("docs/release-notes/2026.12.3.md", "Mine.\n")
        self.refused("already exists")

    def test_a_readme_without_the_archive_is_refused(self):
        self.write("README.md", "Nothing.\n")
        self.refused("README.md must contain")

    def test_missing_notes_are_refused(self):
        (self.root / "docs/release-notes/2026.12.2.md").unlink()
        self.refused("2026.12.2.md")


class RepositoryNextReleaseTest(unittest.TestCase):
    """This repository's own files still have the form the script edits."""

    def test_this_repository_can_be_prepared(self):
        version = plugin_version()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for path in ("gradle.properties", "README.md", RECORD, f"docs/release-notes/{version}.md"):
                (root / path).parent.mkdir(parents=True, exist_ok=True)
                shutil.copy(ROOT / path, root / path)
            released, upcoming = prepare(root)
            self.assertEqual(released, version)
            recorded = recorded_versions(root / RECORD)
            self.assertIn(version, recorded)
            self.assertEqual(reuse_problems(upcoming, recorded, None), [])
            old, new = ((root / f"docs/release-notes/{v}.md").read_text() for v in (version, upcoming))
            self.assertEqual(notes_tested_with(new), notes_tested_with(old))


if __name__ == "__main__":
    unittest.main()
