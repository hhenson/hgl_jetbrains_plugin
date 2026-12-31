package io.github.hhenson.hgl

import com.intellij.lexer.DelegateLexer
import com.intellij.lexer.Lexer
import com.intellij.psi.tree.IElementType
import com.intellij.testFramework.LexerTestCase
import io.github.hhenson.hgl.lexer.HglLexerAdapter
import io.github.hhenson.hgl.psi.HglTypes
import java.io.File

/**
 * Token dumps for the lexically interesting corners (src/test/testData/lexer)
 * and a restart check over every example module, which is what the editor's
 * incremental highlighter relies on.
 */
class HglLexerTest : LexerTestCase() {

    override fun createLexer(): Lexer = HglLexerAdapter()

    override fun getDirPath(): String = "src/test/testData/lexer"

    fun testLiterals() = doGoldenTest("literals")

    fun testLiteralBoundaries() = doGoldenTest("literalBoundaries")

    fun testNativeForms() = doGoldenTest("nativeForms")

    fun testComments() = doGoldenTest("comments")

    fun testPunctuation() = doGoldenTest("punctuation")

    /** TST-12: `# expect-error(category, "code")` is its own token; any other `#` line stays a comment. */
    fun testExpectErrorAnnotations() = doGoldenTest("expectError")

    fun testExpectErrorTakesSpacesAndTabsAroundItsParts() {
        for (text in listOf(
            "# expect-error(type, \"type.mismatch\")",
            "#\texpect-error(\ttype\t,\t\"type.mismatch\"\t)\t",
            "#expect-error(type,\"type.mismatch\")   ",
            "# expect-error(type, \"a \\\" b\")",
        )) {
            assertTokenRanges("$text\nx", listOf(
                Triple(HglTypes.EXPECT_ERROR, 0, text.length),
                Triple(HglTypes.NEWLINE, text.length, text.length + 1),
                Triple(HglTypes.IDENTIFIER, text.length + 1, text.length + 2),
            ))
        }
    }

    fun testOtherHashLinesStayComments() {
        for (text in listOf(
            "# expect-error",
            "# expect-error(type)",
            "# expect-error(, \"type.mismatch\")",
            "# expect-error(type, \"type.mismatch)",
            "# expect-error(type, \"type.mismatch\"",
            "# expect-error(type, \"type.mismatch\") trailing",
            "# expect-error (type, \"type.mismatch\")",
            "# see expect-error(type, \"type.mismatch\")",
        )) {
            assertTokenRanges(text, listOf(Triple(HglTypes.LINE_COMMENT, 0, text.length)))
        }
    }

    fun testRestartContextsAcrossEveryExample() {
        val roots = listOf("spec", "core").map { File("src/test/testData/parser/$it") }
        val files = roots.flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension == "hgl" }.toList() }
        assertTrue("no example modules found", files.isNotEmpty())
        val seen = mutableSetOf<RestartContext>()
        for (file in files.sorted()) checkRestarts(file.path, file.readText(), seen)
    }

    fun testRestartSkipsRepeatedContextsButChecksEachFileBoundary() {
        val offsets = mutableListOf<Int>()
        val recording = object : DelegateLexer(createLexer()) {
            override fun start(buffer: CharSequence, startOffset: Int, endOffset: Int, initialState: Int) {
                offsets.add(startOffset)
                super.start(buffer, startOffset, endOffset, initialState)
            }
        }
        val seen = mutableSetOf<RestartContext>()
        checkRestarts("first", "a b c", seen, recording)
        assertEquals(listOf(0, 1, 4), offsets)
        offsets.clear()
        checkRestarts("second", "d e+f", seen, recording)
        assertEquals(listOf(0, 2, 3, 4), offsets)
    }

    fun testRestartDetectsAFaultBeyond4096() {
        val text = " ".repeat(4093) + "offset late+tail"
        val late = text.indexOf("late")
        val broken = object : DelegateLexer(createLexer()) {
            override fun start(buffer: CharSequence, startOffset: Int, endOffset: Int, initialState: Int) {
                super.start(buffer, startOffset, endOffset, initialState)
                if (startOffset == late) advance()
            }
        }
        val error = org.junit.Assert.assertThrows(AssertionError::class.java) {
            checkRestarts("sample", text, mutableSetOf(), broken)
        }
        assertTrue(error.message.orEmpty().contains("sample:$late"))
    }

    private data class Token(val type: IElementType?, val start: Int, val end: Int, val state: Int)
    private data class RestartContext(val state: Int, val type: IElementType?, val nextType: IElementType?)

    private fun Lexer.token() = Token(tokenType, tokenStart, tokenEnd, state)

    private fun checkRestarts(
        path: String,
        text: String,
        seen: MutableSet<RestartContext>,
        restarted: Lexer = createLexer(),
    ) {
        val reference = createLexer()
        reference.start(text)
        var token = reference.token()
        while (token.type != null) {
            reference.advance()
            val next = reference.token()
            val firstOccurrence = seen.add(RestartContext(token.state, token.type, next.type))
            if (firstOccurrence || token.start == 0 || next.type == null) {
                val where = "$path:${token.start}"
                restarted.start(text, token.start, text.length, token.state)
                assertEquals(where, token, restarted.token())
                restarted.advance()
                assertEquals(where, next, restarted.token())
            }
            token = next
        }
        assertEquals(path, text.length, token.start)
    }

    /** LEX-9/10: changes to the pinned reserved words must change the editor. */
    fun testReservedWordsMatchPinnedSpec() {
        val text = File("spec/hgl_spec/spec/language/source-text.md").readText()
        val words = text.substringAfter("Hard reserved words:").substringAfter("```text")
            .substringBefore("```").trim().split(Regex("\\s+"))
        for (word in words) {
            val lexer = createLexer()
            lexer.start(word)
            assertTrue(word, io.github.hhenson.hgl.psi.HglTokenSets.KEYWORDS.contains(lexer.tokenType))
            assertEquals(word.length, lexer.tokenEnd)
        }
        for (word in listOf("const", "native", "type", "case", "default", "application", "without", "integration_test",
            "timeout", "rolling", "strip_null", "errors", "expect", "dispatch", "mesh", "with", "key")) {
            val lexer = createLexer()
            lexer.start(word)
            assertEquals(word, io.github.hhenson.hgl.psi.HglTypes.IDENTIFIER, lexer.tokenType)
        }
    }

    fun testTenorUnitsAndDurationUnits() {
        for (text in listOf("1Y6M", "1W3D", "2B", "3M", "3m", "10us")) {
            val lexer = createLexer()
            lexer.start(text)
            assertEquals(text, io.github.hhenson.hgl.psi.HglTypes.TEMPORAL_LITERAL, lexer.tokenType)
            assertEquals(text.length, lexer.tokenEnd)
        }
        for (text in listOf("2.5Y", "1B1D", "1D1W", "1M2M", "1h2D")) {
            val lexer = createLexer()
            lexer.start(text)
            assertEquals(text, com.intellij.psi.TokenType.BAD_CHARACTER, lexer.tokenType)
            assertEquals(text.length, lexer.tokenEnd)
        }
    }

    /**
     * LEX-15: a line feed, a carriage return, or a CRLF pair ends an ordinary string in plain and
     * escaped content. The string token stops before the break, and the break is one token.
     */
    fun testOrdinaryStringStopsAtEveryLineBreakForm() {
        for (lineBreak in listOf("\n", "\r", "\r\n")) {
            val end = lineBreak.length
            // plain content: `"abc` is 0..4
            assertTokenRanges(
                "\"abc${lineBreak}x",
                listOf(
                    Triple(HglTypes.STRING_LITERAL, 0, 4),
                    Triple(HglTypes.NEWLINE, 4, 4 + end),
                    Triple(HglTypes.IDENTIFIER, 4 + end, 5 + end),
                ),
            )
            // escaped quote: `"a\"b` is 0..5
            assertTokenRanges(
                "\"a\\\"b${lineBreak}x",
                listOf(
                    Triple(HglTypes.STRING_LITERAL, 0, 5),
                    Triple(HglTypes.NEWLINE, 5, 5 + end),
                    Triple(HglTypes.IDENTIFIER, 5 + end, 6 + end),
                ),
            )
            // escaped backslash: `"a\\` is 0..4
            assertTokenRanges(
                "\"a\\\\${lineBreak}x",
                listOf(
                    Triple(HglTypes.STRING_LITERAL, 0, 4),
                    Triple(HglTypes.NEWLINE, 4, 4 + end),
                    Triple(HglTypes.IDENTIFIER, 4 + end, 5 + end),
                ),
            )
            // trailing backslash: the unclosed string keeps the `\` ([0,3)), so the break is a
            // NEWLINE token and not a line continuation (LEX-26 does not apply inside a string)
            assertTokenRanges(
                "\"a\\${lineBreak}x",
                listOf(
                    Triple(HglTypes.STRING_LITERAL, 0, 3),
                    Triple(HglTypes.NEWLINE, 3, 3 + end),
                    Triple(HglTypes.IDENTIFIER, 3 + end, 4 + end),
                ),
            )
        }
    }

    /** LEX-25: an escape inside a text block is skipped whole, so `\"""` is text and does not close it. */
    fun testEscapedTripleQuoteInsideATextBlockIsText() {
        // `"""\n \""" x\n"""` is one token, 0..15.
        assertTokenRanges("\"\"\"\n \\\"\"\" x\n\"\"\"", listOf(Triple(HglTypes.STRING_LITERAL, 0, 15)))
        // An escaped backslash does not escape the quote after it: `\\"""` closes the block.
        assertTokenRanges("\"\"\"\n \\\\\"\"\" x", listOf(
            Triple(HglTypes.STRING_LITERAL, 0, 10),
            Triple(com.intellij.psi.TokenType.WHITE_SPACE, 10, 11),
            Triple(HglTypes.IDENTIFIER, 11, 12),
        ))
        // A quote before an escape, and two quotes before one, are text too: `"\""` and `""\""`.
        assertTokenRanges("\"\"\"\n \"\\\"\"\" x\n\"\"\"", listOf(Triple(HglTypes.STRING_LITERAL, 0, 16)))
        assertTokenRanges("\"\"\"\n \"\"\\\"\"\" x\n\"\"\"", listOf(Triple(HglTypes.STRING_LITERAL, 0, 17)))
        // Only an escaped quote follows: nothing closes the block, which the lexer reads as an empty
        // string and an unclosed one (HglQuoteHandler).
        assertTokenRanges("\"\"\"\n \\\"\"\"", listOf(
            Triple(HglTypes.STRING_LITERAL, 0, 2),
            Triple(HglTypes.STRING_LITERAL, 2, 3),
            Triple(HglTypes.NEWLINE, 3, 4),
            Triple(com.intellij.psi.TokenType.WHITE_SPACE, 4, 5),
            Triple(com.intellij.psi.TokenType.BAD_CHARACTER, 5, 6),
            Triple(HglTypes.STRING_LITERAL, 6, 8),
            Triple(HglTypes.STRING_LITERAL, 8, 9),
        ))
    }

    /**
     * LEX-18: a malformed `@[` attempt seeks its `]` only on its own physical line, and a zone
     * annotation never spans a break, for a line feed, a carriage return and a CRLF pair.
     */
    fun testZoneAttemptStopsAtEveryLineBreakForm() {
        val bad = com.intellij.psi.TokenType.BAD_CHARACTER
        for (lineBreak in listOf("\n", "\r", "\r\n")) {
            val end = lineBreak.length
            // standalone attempt: `@[UTC` is 0..5 and the `]` after the break is punctuation
            assertTokenRanges(
                "@[UTC${lineBreak}]",
                listOf(
                    Triple(bad, 0, 5),
                    Triple(HglTypes.NEWLINE, 5, 5 + end),
                    Triple(HglTypes.RBRACKET, 5 + end, 6 + end),
                ),
            )
            // time then bracket: `@09:30` is 0..6 and `[` indexes
            assertTokenRanges(
                "@09:30[UTC${lineBreak}]",
                listOf(
                    Triple(HglTypes.TEMPORAL_LITERAL, 0, 6),
                    Triple(HglTypes.LBRACKET, 6, 7),
                    Triple(HglTypes.IDENTIFIER, 7, 10),
                    Triple(HglTypes.NEWLINE, 10, 10 + end),
                    Triple(HglTypes.RBRACKET, 10 + end, 11 + end),
                ),
            )
            // standalone attempt, invalid character then more text: the attempt stops at `*`
            // (0..5), so the rest of the line is not swallowed even without a same-line `]`
            assertTokenRanges(
                "@[UTC*abc${lineBreak}]",
                listOf(
                    Triple(bad, 0, 5),
                    Triple(HglTypes.STAR, 5, 6),
                    Triple(HglTypes.IDENTIFIER, 6, 9),
                    Triple(HglTypes.NEWLINE, 9, 9 + end),
                    Triple(HglTypes.RBRACKET, 9 + end, 10 + end),
                ),
            )
            // time then bracket with an invalid character and no same-line close: `@09:30` is
            // 0..6, `[` indexes and the rest of the line lexes as ordinary tokens
            assertTokenRanges(
                "@09:30[UTC*abc${lineBreak}]",
                listOf(
                    Triple(HglTypes.TEMPORAL_LITERAL, 0, 6),
                    Triple(HglTypes.LBRACKET, 6, 7),
                    Triple(HglTypes.IDENTIFIER, 7, 10),
                    Triple(HglTypes.STAR, 10, 11),
                    Triple(HglTypes.IDENTIFIER, 11, 14),
                    Triple(HglTypes.NEWLINE, 14, 14 + end),
                    Triple(HglTypes.RBRACKET, 14 + end, 15 + end),
                ),
            )
        }
    }

    /** LEX-11/12: a zone directly after a date and time, with or without an offset, is part of the literal. */
    fun testZonedDatetimeTakesItsZoneWithoutAnOffset() {
        for (text in listOf(
            "@2026-09-03T09:30[Europe/London]", "@2026-09-03T09:30:15[Europe/London]",
            "@2026-09-03T09:30:15.123456[Europe/London]", "@2026-09-03T09:30[0]", "@2026-09-03T09:30[]",
            "@2026-09-03T09:30+01:00[Europe/London]", "@09:30[Europe/London]",
        )) {
            assertTokenRanges(text, listOf(Triple(HglTypes.TEMPORAL_LITERAL, 0, text.length)))
            // As a dictionary's key, the colon after the zone is the pair's, with and without a space after it.
            for (gap in listOf("", " ")) {
                val end = text.length + 1
                val space = if (gap.isEmpty()) emptyList()
                    else listOf(Triple(com.intellij.psi.TokenType.WHITE_SPACE, end + 1, end + 2))
                val value = end + 1 + gap.length
                assertTokenRanges("[$text:${gap}1]", listOf(
                    Triple(HglTypes.LBRACKET, 0, 1),
                    Triple(HglTypes.TEMPORAL_LITERAL, 1, end),
                    Triple(HglTypes.COLON, end, end + 1),
                ) + space + listOf(
                    Triple(HglTypes.INT_LITERAL, value, value + 1),
                    Triple(HglTypes.RBRACKET, value + 1, value + 2),
                ))
            }
        }
        // A date takes no zone, and a space ends the literal: both brackets are an index's.
        assertTokenRanges("@2026-09-03[Europe/London]", listOf(
            Triple(HglTypes.TEMPORAL_LITERAL, 0, 11),
            Triple(HglTypes.LBRACKET, 11, 12),
            Triple(HglTypes.IDENTIFIER, 12, 18),
            Triple(HglTypes.SLASH, 18, 19),
            Triple(HglTypes.IDENTIFIER, 19, 25),
            Triple(HglTypes.RBRACKET, 25, 26),
        ))
        assertTokenRanges("@2026-09-03T09:30 [0]", listOf(
            Triple(HglTypes.TEMPORAL_LITERAL, 0, 17),
            Triple(com.intellij.psi.TokenType.WHITE_SPACE, 17, 18),
            Triple(HglTypes.LBRACKET, 18, 19),
            Triple(HglTypes.INT_LITERAL, 19, 20),
            Triple(HglTypes.RBRACKET, 20, 21),
        ))
    }

    private fun assertTokenRanges(text: String, expected: List<Triple<IElementType, Int, Int>>) {
        val lexer = createLexer()
        lexer.start(text)
        val actual = mutableListOf<Triple<IElementType, Int, Int>>()
        while (true) {
            val type = lexer.tokenType ?: break
            actual += Triple(type, lexer.tokenStart, lexer.tokenEnd)
            lexer.advance()
        }
        assertEquals(text.replace("\r", "\\r").replace("\n", "\\n"), expected, actual)
    }

    private fun doGoldenTest(name: String) {
        val source = File(dirPath, "$name.hgl")
        val expected = File(dirPath, "$name.txt")
        val actual = printTokens(source.readText(), 0, createLexer())
        if (!expected.exists()) {
            expected.writeText(actual)
            fail("golden file ${expected.path} did not exist; it was written, re-run the test")
        }
        assertSameLinesWithFile(expected.path, actual)
    }
}
