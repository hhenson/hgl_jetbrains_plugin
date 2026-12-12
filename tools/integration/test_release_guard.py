"""The forge gate's released-version guard.

The forge recipe runs tools/integration/test_*.py, and its checkout does not
carry the GitHub release tags. Released versions are therefore read from the
record in the tree, tools/integration/released-versions.txt, and checked
against the JetBrains Marketplace's published versions.
"""
from pathlib import Path
import tempfile
import unittest

import release_guard


class ReleasedVersionsTest(unittest.TestCase):
    """The guard against preparing a version that is already released."""

    RELEASED = {"2026.12.1": "1" * 40, "2026.11.3": "2" * 40}

    def test_unreleased_version_passes(self):
        self.assertEqual(release_guard.reuse_problems("2026.12.2", self.RELEASED, "3" * 40), [])
        self.assertEqual(release_guard.reuse_problems("2027.1.1", {}, "3" * 40), [])

    def test_released_version_fails_and_names_the_latest_release(self):
        found = release_guard.reuse_problems("2026.12.1", self.RELEASED, "3" * 40)
        self.assertEqual(len(found), 1)
        self.assertIn("already released", found[0])
        self.assertTrue(found[0].endswith("COUNT after 2026.12.1"), found[0])

    def test_the_release_commit_itself_passes(self):
        self.assertEqual(release_guard.reuse_problems("2026.12.1", self.RELEASED, "1" * 40), [])

    def test_recorded_version_without_a_commit_always_fails(self):
        found = release_guard.reuse_problems("2026.12.1", {"2026.12.1": None}, "1" * 40)
        self.assertEqual(len(found), 1)
        self.assertIn("already released", found[0])

    def test_record_lists_versions_with_comments_and_blank_lines(self):
        with tempfile.TemporaryDirectory() as directory:
            record = Path(directory) / "released-versions.txt"
            record.write_text("# released\n\n2026.12.1\n2026.12.2  # latest\n")
            self.assertEqual(release_guard.recorded_versions(record),
                             {"2026.12.1": None, "2026.12.2": None})

    def test_record_rejects_a_malformed_version(self):
        with tempfile.TemporaryDirectory() as directory:
            record = Path(directory) / "released-versions.txt"
            record.write_text("2026.13.1\n")
            with self.assertRaisesRegex(ValueError, "YEAR.MONTH.COUNT"):
                release_guard.recorded_versions(record)

    def test_record_must_list_every_release_tag_off_head(self):
        tags = {"2026.12.1": "1" * 40, "2026.12.2": "2" * 40, "2026.12.3": "3" * 40}
        recorded = {"2026.12.1": None, "2026.12.2": None}
        # A tag at HEAD is the release being prepared, not an omission.
        self.assertEqual(release_guard.missing_from_record(tags, recorded, "3" * 40), [])
        # Once HEAD moves past it, the tag must be recorded.
        self.assertEqual(release_guard.missing_from_record(tags, recorded, "9" * 40),
                         ["2026.12.3"])

    def test_published_versions_missing_from_the_record_are_named(self):
        published = {"2026.12.1", "2026.12.2", "2026.12.3"}
        self.assertEqual(release_guard.unrecorded_published(
            published, {"2026.12.1": None, "2026.12.2": None}), ["2026.12.3"])
        self.assertEqual(release_guard.unrecorded_published(
            published, {"2026.12.1": None, "2026.12.2": None, "2026.12.3": None}), [])

    def test_marketplace_inventory_reads_every_page(self):
        pages = [
            [{"id": 1, "version": "2026.12.4"}, {"id": 2, "version": "2026.12.3"}],
            [{"id": 3, "version": "2026.12.2"}, {"id": 4, "version": "2026.12.1"}],
            [{"id": 5, "version": "0.18.2"}],
        ]

        def fetch(path, timeout):
            if path.startswith("/searchPlugins"):
                return {"plugins": [{"id": 36177, "xmlId": "io.github.hhenson.hgl"}]}
            return pages[int(path.rsplit("page=", 1)[1]) - 1]

        published = release_guard.marketplace_versions(
            "io.github.hhenson.hgl", page_size=2, fetch=fetch)
        # The short third page ends the walk; 0.18.2 is not a YEAR.MONTH.COUNT release.
        self.assertEqual(published, {"2026.12.1", "2026.12.2", "2026.12.3", "2026.12.4"})
        recorded = {"2026.12.4": None, "2026.12.3": None, "2026.12.2": None}
        self.assertEqual(release_guard.unrecorded_published(published, recorded), ["2026.12.1"])

    def test_marketplace_inventory_fails_closed_on_a_failed_page(self):
        def fetch(path, timeout):
            if path.startswith("/searchPlugins"):
                return {"plugins": [{"id": 36177, "xmlId": "io.github.hhenson.hgl"}]}
            if path.endswith("page=2"):
                raise OSError("connection reset")
            return [{"id": 1, "version": "2026.12.4"}]

        with self.assertRaisesRegex(RuntimeError, "unavailable"):
            release_guard.marketplace_versions("io.github.hhenson.hgl", page_size=1, fetch=fetch)


class RepositoryReleaseTest(unittest.TestCase):
    """This checkout's pluginVersion against the recorded releases."""

    def test_plugin_version_is_not_already_released(self):
        recorded = release_guard.recorded_versions()
        self.assertTrue(recorded, f"{release_guard.RECORD} records no released versions")
        self.assertEqual(
            release_guard.reuse_problems(release_guard.plugin_version(),
                                         release_guard.released_versions(),
                                         release_guard.head()), [])

    def test_record_lists_every_published_version(self):
        published = release_guard.marketplace_versions()
        self.assertTrue(published, "the Marketplace publishes no released plugin versions")
        self.assertEqual(
            release_guard.unrecorded_published(published, release_guard.recorded_versions()), [],
            "add the published releases to tools/integration/released-versions.txt")


if __name__ == "__main__":
    unittest.main()
