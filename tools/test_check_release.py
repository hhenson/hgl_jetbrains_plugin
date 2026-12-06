"""Release guard checks using isolated repositories; no remote publication."""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

from check_release import check_release, git


class ReleaseCheckTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.previous = Path.cwd()
        os.chdir(self.directory.name)
        git("init", "-b", "main")
        git("config", "user.name", "Release test")
        git("config", "user.email", "release@example.invalid")
        Path("gradle.properties").write_text("pluginVersion = 2026.12.1\n")
        git("add", ".")
        git("commit", "-m", "fixture")
        self.revision = git("rev-parse", "HEAD")
        git("update-ref", "refs/remotes/origin/main", self.revision)
        git("tag", "2026.12.1")

    def tearDown(self):
        os.chdir(self.previous)
        self.directory.cleanup()

    def test_matching_release(self):
        self.assertEqual(self.revision, check_release("2026.12.1"))

    def test_annotated_tag(self):
        git("tag", "-f", "-a", "2026.12.1", "-m", "release")
        self.assertEqual(self.revision, check_release("2026.12.1"))

    def test_version_mismatch(self):
        with self.assertRaisesRegex(ValueError, "pluginVersion"):
            check_release("2026.12.2")

    def test_invalid_or_prerelease_tag(self):
        for tag in ("main", "v2026.12.1", "2026.12.1-beta", "26.12.1", "2026.00.1", "2026.13.1",
                    "2026.12.0", "0.0.0", "2026.12.1; echo injected"):
            with self.subTest(tag=tag), self.assertRaisesRegex(ValueError, "YEAR.MONTH.COUNT"):
                check_release(tag)

    def test_missing_tag_is_not_a_branch(self):
        git("tag", "-d", "2026.12.1")
        git("branch", "2026.12.1")
        with self.assertRaises(subprocess.CalledProcessError):
            check_release("2026.12.1")

    def test_wrong_checkout(self):
        git("commit", "--allow-empty", "-m", "later")
        with self.assertRaisesRegex(ValueError, "checkout"):
            check_release("2026.12.1")

    def test_unmerged_commit(self):
        git("checkout", "-b", "unmerged")
        git("commit", "--allow-empty", "-m", "unmerged")
        git("tag", "-f", "2026.12.1")
        with self.assertRaisesRegex(ValueError, "origin/main"):
            check_release("2026.12.1")


if __name__ == "__main__":
    unittest.main()
