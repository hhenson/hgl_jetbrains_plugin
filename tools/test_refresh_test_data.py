import unittest

from refresh_test_data import declaration, fenced_hgl_blocks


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


if __name__ == "__main__":
    unittest.main()
