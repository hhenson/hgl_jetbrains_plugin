from pathlib import Path
import tempfile
import unittest

from refresh_test_data import declaration, fenced_hgl_blocks, is_fragment, source_catalogue, spec_documents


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

    def test_declaration_matches_contextual_fragments(self):
        for line in (
            "dispatch worth(what: atomic<Instrument>, spot: f64) -> f64",
            "export mesh price(id: str) -> result<f64, error>",
            "export feed ticks() -> Tick",
            "export subscribe latest<T>(key: str) -> T",
            "request place{timeout: duration = 5s}(order: atomic<Order>) -> response<atomic<Order>, Ack>",
            "channel wire(send: i64) -> i64",
            "export publish audit(event: Event)",
            "publish recent(prices: rolling_window<f64, 3>)",
            "export adaptor fix serves ticks {}",
            "export native adaptor socket{host: str} serves wire",
        ):
            self.assertIsNotNone(declaration.match(line), line)

    def test_publish_fences_are_fragments_in_language_chapters_and_core_services_only(self):
        core_docs = Path("hgl_core/spec")
        first = "export publish recent(prices: rolling_window<f64, 3>)"
        self.assertTrue(is_fragment(core_docs / "services.md", first, core_docs))
        self.assertTrue(is_fragment(Path("hgl_spec/spec/language/services-and-adaptors.md"), first, core_docs))
        # Other core chapters list signatures without bodies; their fragments are not complete declarations.
        impl = "impl fn map(f: i64) -> i64"
        self.assertFalse(is_fragment(core_docs / "collection-operations.md", "export publish audit(event: Event)", core_docs))
        self.assertFalse(is_fragment(core_docs / "diagnostics.md", "impl const fn bump(x: i64)", core_docs))
        self.assertFalse(is_fragment(core_docs / "diagnostics.md", impl, core_docs))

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

    def test_source_catalogue_reads_only_the_source_rejection_table(self):
        chapter = (
            "## Diagnostic catalog\n"
            "\n"
            "| Category | Code | Condition / primary location |\n"
            "| --- | --- | --- |\n"
            "| parse | `string.unclosed` | String reaches a line break |\n"
            "| function-kind | `call.role` | Call of the wrong kind |\n"
            "| type | `type.mismatch` | Proposed: a mismatch |\n"
            "\n"
            "| Execution code | Required condition |\n"
            "| --- | --- |\n"
            "| `value.missing_key` | A key is absent |\n"
        )

        self.assertEqual(
            source_catalogue(chapter),
            [("parse", "string.unclosed"), ("function-kind", "call.role"), ("type", "type.mismatch")],
        )


if __name__ == "__main__":
    unittest.main()
