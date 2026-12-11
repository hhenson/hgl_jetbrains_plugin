"""Keep the README's pins and ZIP name, and the release notes, in step with the repository."""
from pathlib import Path
import re
import subprocess
import unittest


ROOT = Path(__file__).resolve().parent.parent
README = (ROOT / "README.md").read_text()
VERSION = re.search(r"^pluginVersion\s*=\s*(\S+)\s*$",
                    (ROOT / "gradle.properties").read_text(), re.M).group(1)


def pinned(path):
    out = subprocess.check_output(["git", "ls-tree", "HEAD", path], cwd=ROOT, text=True)
    return out.split()[2]


class ReadmeReleaseTest(unittest.TestCase):
    def test_submodule_pins_are_listed(self):
        for name in ("hgl_spec", "hgl_core"):
            self.assertIn(f"| {name} | `{pinned(f'spec/{name}')}` |", README)

    def test_compiler_pin_is_listed(self):
        pin = (ROOT / "tools/test-compiler.pin").read_text().strip()
        self.assertRegex(pin, r"[0-9a-f]{40}")
        self.assertIn(f"`{pin}`", README)

    def test_install_zip_names_the_plugin_version(self):
        self.assertIn(f"build/distributions/hgl-jetbrains-plugin-{VERSION}.zip", README)

    def test_release_notes_exist_for_the_plugin_version(self):
        notes = ROOT / "docs/release-notes" / f"{VERSION}.md"
        self.assertTrue(notes.is_file(), f"missing {notes.relative_to(ROOT)}")
        text = notes.read_text()
        for pin in (pinned("spec/hgl_spec"), pinned("spec/hgl_core")):
            self.assertIn(pin[:7], text)
        self.assertIn(
            (ROOT / "tools/test-compiler.pin").read_text().strip()[:8], text)


if __name__ == "__main__":
    unittest.main()
