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
        val unreported = HashMap<String, Int>()
        val tolerated = HashMap<String, Int>()
        var count = 0
        var expected = 0
        for (directory in listOf("spec", "core")) {
            val root = File(testDataPath, "parser/$directory")
            val files = root.walkTopDown().filter { it.isFile && it.extension == "hgl" }.sortedBy { it.path }.toList()
            assertTrue("no .hgl files under $root; run tools/refresh_test_data.sh", files.isNotEmpty())
            for (file in files) {
                count++
                val text = file.readText()
                val name = "$directory/${file.name}"
                expected += expectedParseErrorLines(text).size
                failures += corpusFailures(name, text, unreported, tolerated)
            }
        }
        assertTrue(
            "${failures.size} parse failure(s) in $count HGL fixtures:\n" + failures.joinToString("\n"),
            failures.isEmpty(),
        )
        // Core's GEN-14 rejections; a refresh that drops them leaves this check stale.
        assertTrue("no expect-error(parse, ...) lines in the corpus", expected > 0)
        // A code is listed only while a corpus case needs it; a code the editor now reports comes off the list.
        val stale = COMPILER_OWNED_PARSE_CODES.keys.filter { unreported[it] == null }
        assertTrue("codes in COMPILER_OWNED_PARSE_CODES that every corpus case reports: $stale", stale.isEmpty())
        val unused = PENDING_FIXTURE_LINES.flatMap { (name, sources) -> sources.map { name to it } }
            .filter { tolerated[it.first + "\u0000" + it.second] == null }
        assertTrue("PENDING_FIXTURE_LINES that tolerate no error: $unused", unused.isEmpty())
    }

    /** A code of a compiler-owned rejection the editor does not make is not required of it; nothing else is. */
    fun testCompilerOwnedParseCodesAreNamedAndExplained() {
        for ((code, reason) in COMPILER_OWNED_PARSE_CODES) {
            assertTrue("$code has no reason", reason.isNotBlank())
        }
        // The shared codes of syntax rejections stay enforced for every case.
        assertFalse(COMPILER_OWNED_PARSE_CODES.containsKey("syntax.expected_token"))
        assertFalse(COMPILER_OWNED_PARSE_CODES.containsKey("syntax.unexpected_character"))
        val owned = """
            module m
            # expect-error(parse, "number.integer_range")
            const A: i64 = 99999999999999999999
            # expect-error(parse, "syntax.expected_token")
            const fn g( -> i64 => 1
        """.trimIndent()
        assertEmpty(corpusFailures("owned.hgl", owned))
        val missing = owned.replace("const fn g( -> i64 => 1", "const fn g() -> i64 => 1")
        assertEquals(listOf("owned.hgl:5: expected a parse error, none reported\n    const fn g() -> i64 => 1"),
            corpusFailures("owned.hgl", missing))
    }

    /** Several annotations on one line: the line is waived only where all its codes are the compiler's. */
    fun testAnnotationsOnOneLineKeepEveryCode() {
        val text = """
            module m
            # expect-error(parse, "syntax.expected_token")
            # expect-error(parse, "number.integer_range")
            const A: i64 = 1
        """.trimIndent()
        assertEquals(mapOf(4 to listOf("syntax.expected_token", "number.integer_range")), expectedParseCodes(text))
        assertEquals(listOf("owned.hgl:4: expected a parse error, none reported\n    const A: i64 = 1"),
            corpusFailures("owned.hgl", text))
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

    private fun corpusFailures(
        name: String, text: String,
        unreported: MutableMap<String, Int> = HashMap(), tolerated: MutableMap<String, Int> = HashMap(),
    ): List<String> {
        val psi = createPsiFile(name, text)
        val lines = text.lines()
        val codes = expectedParseCodes(text)
        val expected = codes.keys
        val reported = HashSet<Int>()
        val failures = ArrayList<String>()
        for (error in PsiTreeUtil.collectElementsOfType(psi, PsiErrorElement::class.java)) {
            val line = StringUtil.offsetToLineNumber(text, error.textOffset) + 1
            reported += line
            val source = lines.getOrNull(line - 1)?.trim() ?: ""
            if (line !in expected) {
                if (PENDING_FIXTURE_LINES[name]?.contains(source) == true) {
                    tolerated.merge(name + "\u0000" + source, 1, Int::plus)
                    continue
                }
                failures += "$name:$line: ${error.errorDescription}\n    $source"
            }
        }
        for (line in (expected - reported).sorted()) {
            // A line is waived only where every code its annotations name is the compiler's.
            val lineCodes = codes.getValue(line)
            if (lineCodes.all { it in COMPILER_OWNED_PARSE_CODES }) {
                lineCodes.forEach { unreported.merge(it, 1, Int::plus) }
                continue
            }
            failures += "$name:$line: expected a parse error, none reported\n    ${lines[line - 1].trim()}"
        }
        return failures
    }

    private companion object {
        val ANNOTATION = Regex("""^[ \t]*#[ \t]*expect-error\(""")
        val PARSE_ANNOTATION = Regex("""^[ \t]*#[ \t]*expect-error\([ \t]*parse[ \t]*,[ \t]*"([^"]*)"""")
        val DOC_START = Regex("""^[ \t]*/\*\*""")

        /**
         * The parse codes (LEX, FN and other rules' `syntax.*`, `string.*`, `number.*` ... rejections) that
         * the compiler reports and the editor leaves to its save-time diagnostics (docs/design.md,
         * "Parse rejections left to the compiler"). A literal's value, an escape, a string's end and the
         * placing of a documentation comment are checked there. The `syntax.*` codes are not listed: the
         * editor makes those rejections, and each case of them is enforced.
         */
        val COMPILER_OWNED_PARSE_CODES: Map<String, String> = mapOf(
            "date_time.invalid_field" to "LEX-11, LEX-19: a calendar day, hour, minute or offset field out of range; the lexer takes the shape, the compiler the value",
            "date_time.invalid_zone" to "LEX-12: a zone name whose components are not valid; the lexer takes zone characters, the compiler checks the name",
            "doc.repeated" to "SDOC-1: a second documentation comment before one declaration; attachment is the compiler's",
            "doc.unattached" to "SDOC-1: a documentation comment that documents nothing; attachment is the compiler's",
            "duration.invalid" to "LEX-13, LEX-18: duration units out of order, repeated or with an early fraction; the lexer takes the shape of the run",
            "number.float_range" to "LEX-7, LEX-20: a float literal that rounds to infinity; the value is the compiler's",
            "number.integer_range" to "LEX-7, LEX-23: an integer literal outside the i64 range; the value is the compiler's",
            "string.malformed_text_block" to "LEX-25: a `\"\"\"` that no line break follows; the lexer reads the block",
            "string.unclosed" to "LEX-2, LEX-15, LEX-25: a string with no closing quote on its line, or a text block with none before the end of the file; the lexer reads one string and the compiler rejects it",
            "string.unknown_escape" to "LEX-2: a backslash escape the language does not define; escapes are checked with the string's value",
        )

        /**
         * Fixture lines whose errors the pinned Core text causes, by fixture and source line. Each must
         * tolerate an error, or the test fails and the entry comes out.
         */
        val PENDING_FIXTURE_LINES: Map<String, Set<String>> = mapOf(
            // hgl_core spec/mapping.md lists the `impl fn map` candidates whole, with the bodies of the
            // T?-parameter candidates elided in prose; the compiler's own corpus lists the block as pending.
            "core/spec_mapping-0.hgl" to setOf("&& !each arg in arg_keys(As) { As[arg] in {Ps[arg], list<Ps[arg], N>} }"),
            // The lexer reads a `"""` that nothing closes as an empty string and an unclosed one (LEX-25),
            // so typing a block does not turn the rest of the file into a string (HglQuoteHandler). The
            // lines the compiler reads as the block's text are then read as source.
            "core/tests_conformance_language_rejected_unclosed_text_block.hgl" to setOf("alpha", "beta"),
        )

        /** The 1-based lines that `# expect-error(parse, ...)` annotations apply to (TST-12). */
        fun expectedParseErrorLines(text: String): Set<Int> = expectedParseCodes(text).keys

        /** Those lines with the codes their annotations name; a line can have several. */
        fun expectedParseCodes(text: String): Map<Int, List<String>> {
            val lines = text.lines()
            val targets = HashMap<Int, List<String>>()
            for ((index, line) in lines.withIndex()) {
                val code = PARSE_ANNOTATION.find(line)?.groupValues?.get(1) ?: continue
                var target = index + 1
                while (target < lines.size && ANNOTATION.containsMatchIn(lines[target])) target++
                // Before a documentation comment, the annotation applies to its declaration's line.
                if (target < lines.size && DOC_START.containsMatchIn(lines[target])) {
                    while (target < lines.size && !lines[target].contains("*/")) target++
                    target++
                }
                if (target < lines.size) targets.merge(target + 1, listOf(code)) { old, new -> old + new }
            }
            return targets
        }
    }
}
