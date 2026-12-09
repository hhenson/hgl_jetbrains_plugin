package io.github.hhenson.hgl

import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.ParsingTestCase
import io.github.hhenson.hgl.parser.HglParserDefinition
import java.io.File

/** Verifies complete modules, declaration fragments and core sources at the pins in SOURCES.md. */
class HglExamplesParsingTest : ParsingTestCase("parser", "hgl", HglParserDefinition()) {

    override fun getTestDataPath(): String = "src/test/testData"

    fun testPinnedCorpusDiagnostics() {
        val failures = ArrayList<String>()
        var count = 0
        var expected = 0
        for (directory in listOf("spec", "core")) {
            val root = File(testDataPath, "parser/$directory")
            val files = root.walkTopDown().filter { it.isFile && it.extension == "hgl" }.sortedBy { it.path }.toList()
            assertTrue("no .hgl files under $root; run tools/refresh_test_data.sh", files.isNotEmpty())
            for (file in files) {
                count++
                val text = file.readText()
                expected += expectedParseErrorLines(text).size
                failures += corpusFailures("$directory/${file.name}", text)
            }
        }
        assertTrue(
            "${failures.size} parse failure(s) in $count HGL fixtures:\n" + failures.joinToString("\n"),
            failures.isEmpty(),
        )
        // Core's GEN-14 rejections; a refresh that drops them leaves this check stale.
        assertTrue("no expect-error(parse, ...) lines in the corpus", expected > 0)
    }

    /** TST-12/13: a parse rejection fails without an error on its line, and no other line may have one. */
    fun testExpectedParseErrorsAreMatchedByLine() {
        val rejected = """
            module m
            const fn f() -> i64 {
                # expect-error(parse, "syntax.expected_token")
                return Box <i64>(value: 1).value
            }
        """.trimIndent()
        assertEquals(setOf(4), expectedParseErrorLines(rejected))
        assertEmpty(corpusFailures("rejected.hgl", rejected))

        val accepted = rejected.replace("Box <i64>", "Box<i64>")
        assertEquals(listOf("accepted.hgl:4: expected a parse error, none reported\n    return Box<i64>(value: 1).value"),
            corpusFailures("accepted.hgl", accepted))

        val elsewhere = "$rejected\nconst fn g( -> i64 => 1"
        val failures = corpusFailures("elsewhere.hgl", elsewhere)
        assertTrue(failures.toString(), failures.isNotEmpty() && failures.all { it.startsWith("elsewhere.hgl:6: ") })

        // Another category's annotation expects nothing of the parser.
        val typed = corpusFailures("typed.hgl", rejected.replace("expect-error(parse, ", "expect-error(type, "))
        assertTrue(typed.toString(), typed.isNotEmpty() && typed.all { it.startsWith("typed.hgl:4: ") })
    }

    fun testExpectedParseErrorAnnotationTargets() {
        val text = """
            module m
            # expect-error(parse, "a")
            # expect-error(type, "b")

            # expect-error(parse, "c")
            /** Documented. */
            fn f() -> i64 => 1
            # expect-error( parse , "d")
            /**
             * Two lines.
             */
            fn g() -> i64 => 1
        """.trimIndent()
        assertEquals(setOf(4, 7, 12), expectedParseErrorLines(text))
    }

    private fun corpusFailures(name: String, text: String): List<String> {
        val psi = createPsiFile(name, text)
        val lines = text.lines()
        val expected = expectedParseErrorLines(text)
        val reported = HashSet<Int>()
        val failures = ArrayList<String>()
        for (error in PsiTreeUtil.collectElementsOfType(psi, PsiErrorElement::class.java)) {
            val line = StringUtil.offsetToLineNumber(text, error.textOffset) + 1
            reported += line
            if (line !in expected) {
                failures += "$name:$line: ${error.errorDescription}\n    ${lines.getOrNull(line - 1)?.trim() ?: ""}"
            }
        }
        for (line in (expected - reported).sorted()) {
            failures += "$name:$line: expected a parse error, none reported\n    ${lines[line - 1].trim()}"
        }
        return failures
    }

    private companion object {
        val ANNOTATION = Regex("""^[ \t]*#[ \t]*expect-error\(""")
        val PARSE_ANNOTATION = Regex("""^[ \t]*#[ \t]*expect-error\([ \t]*parse[ \t]*,""")
        val DOC_START = Regex("""^[ \t]*/\*\*""")

        /** The 1-based lines that `# expect-error(parse, ...)` annotations apply to (TST-12). */
        fun expectedParseErrorLines(text: String): Set<Int> {
            val lines = text.lines()
            val targets = HashSet<Int>()
            for ((index, line) in lines.withIndex()) {
                if (!PARSE_ANNOTATION.containsMatchIn(line)) continue
                var target = index + 1
                while (target < lines.size && ANNOTATION.containsMatchIn(lines[target])) target++
                // Before a documentation comment, the annotation applies to its declaration's line.
                if (target < lines.size && DOC_START.containsMatchIn(lines[target])) {
                    while (target < lines.size && !lines[target].contains("*/")) target++
                    target++
                }
                if (target < lines.size) targets += target + 1
            }
            return targets
        }
    }
}
