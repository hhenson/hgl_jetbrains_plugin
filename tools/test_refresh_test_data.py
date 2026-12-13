from pathlib import Path
import tempfile
import unittest

from refresh_test_data import declaration, fenced_hgl_blocks, spec_documents


class RefreshTestDataTest(unittest.TestCase):
    def test_indented_declaration_fence_is_dedented(self):
        source = (
            "  Accepted declaration fragments:\n"
            "\n"
            "  ```hgl\n"
            "  operator bump<T>(var value: T, by: T)\n"
            "  impl const fn bump(var value: i64, by: i64) { value = value + by }\n"
            "  ```\n"
        )
        expected = (
            "operator bump<T>(var value: T, by: T)\n"
            "impl const fn bump(var value: i64, by: i64) { value = value + by }\n"
        )

        blocks = list(fenced_hgl_blocks(source))

        self.assertEqual(blocks, [expected])
        self.assertIsNotNone(declaration.match(blocks[0]))

    def test_spec_documents_skips_explanations(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "spec/language").mkdir(parents=True)
            (root / "explanations").mkdir()
            chapter = root / "spec/language/expressions.md"
            chapter.write_text("# Expressions\n")
            (root / "explanations/services.md").write_text("# Design note\n")
            (root / "README.md").write_text("# Readme\n")

            self.assertEqual(spec_documents(root), [chapter])


if __name__ == "__main__":
    unittest.main()
