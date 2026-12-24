package io.github.hhenson.hgl

import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.ParsingTestCase
import io.github.hhenson.hgl.parser.HglLiteralValues
import io.github.hhenson.hgl.parser.HglParserDefinition
import io.github.hhenson.hgl.psi.HglTypes

/** The rejections the compiler makes from the source text alone, as parse errors (HglSourceChecks). */
class HglSourceChecksTest : ParsingTestCase("", "hgl", HglParserDefinition()) {

    override fun getTestDataPath(): String = "src/test/testData"

    /** The 1-based lines with a parse error, and each error's message. */
    private fun errors(text: String): List<Pair<Int, String>> {
        val psi = createPsiFile("checks.hgl", text)
        return PsiTreeUtil.collectElementsOfType(psi, PsiErrorElement::class.java)
            .map { StringUtil.offsetToLineNumber(text, it.textOffset) + 1 to it.errorDescription }
            .sortedBy { it.first }
    }

    private fun errorLines(text: String): List<Int> = errors(text).map { it.first }

    /** A module of one constant per line, from line 2. */
    private fun constants(vararg values: String): String =
        "module m\n" + values.withIndex().joinToString("\n") { (i, value) -> "const C$i: T = $value" }

    private fun assertAccepted(vararg values: String) {
        assertEquals(values.joinToString(), emptyList<Pair<Int, String>>(), errors(constants(*values)))
    }

    /** Each value is rejected, with one error on its own line naming the rule. */
    private fun assertRejected(rule: String, vararg values: String) {
        val found = errors(constants(*values))
        assertEquals(found.toString(), values.indices.map { it + 2 }, found.map { it.first })
        for ((_, message) in found) assertTrue(message, message.contains(rule))
    }

    fun testStringEscapes() {
        assertAccepted("\"a\\\"b\\\\c\\n\\r\\t\"", "\"\\u{41}\\u{0}\\u{10FFFF}\\u{000041}\"", "\"caf\u00e9\"", "\"\"")
        assertRejected("LEX-2", "\"a\\qb\"", "\"\\x41\"", "\"it\\'s\"", "\"\\0\"", "\"\\u41\"", "\"\\u{}\"", "\"\\u{12\"")
        assertRejected("LEX-24", "\"\\u{D800}\"", "\"\\u{110000}\"", "\"\\u{0000041}\"")
    }

    fun testUnclosedStrings() {
        assertRejected("LEX-2", "\"no closing quote", "\"a\\", "\"a\\\"")
        // LEX-15: the string ends before the line break, whichever, and the next line is read.
        for (lineBreak in listOf("\n", "\r", "\r\n")) {
            val text = "module m${lineBreak}const A: T = \"a\\${lineBreak}const B: T = 1"
            val psi = createPsiFile("break.hgl", text)
            val found = PsiTreeUtil.collectElementsOfType(psi, PsiErrorElement::class.java).map { it.textOffset }
            assertEquals(listOf(text.indexOf('"')), found)
        }
    }

    fun testTextBlocks() {
        assertEquals(emptyList<Int>(), errorLines("module m\nconst A: T = \"\"\"\n    one \"two\" \"\"three\"\" \\u{41}\n\n      three\n    \"\"\""))
        assertEquals(emptyList<Int>(), errorLines("module m\r\nconst A: T = \"\"\"\r\n    one\r\n    \"\"\""))
        // On one line, text before the closing delimiter, a line short of its indentation, a `\` before a break.
        assertRejected("LEX-25", "\"\"\"text\"\"\"")
        assertEquals(listOf(2), errorLines("module m\nconst A: T = \"\"\"\n    one\n    two\"\"\"\nconst B: T = 1"))
        assertEquals(listOf(2), errorLines("module m\nconst A: T = \"\"\"\n  one\n    \"\"\"\nconst B: T = 1"))
        assertEquals(listOf(2), errorLines("module m\nconst A: T = \"\"\"\n    one\\\n    \"\"\"\nconst B: T = 1"))
    }

    /** LEX-25: an escaped `\"""` is text in a text block; the block closes at the next `"""`. */
    fun testEscapedTripleQuoteInATextBlock() {
        val block = "module m\nconst A: T = \"\"\"\n    say \\\"\"\" and \\\\\n    \"\"\"\nconst B: T = 1"
        assertEquals(emptyList<Int>(), errorLines(block))
        val psi = createPsiFile("block.hgl", block)
        val strings = PsiTreeUtil.collectElementsOfType(psi, com.intellij.psi.PsiElement::class.java)
            .filter { it.node.elementType == HglTypes.STRING_LITERAL }
        assertEquals(listOf(block.substring(block.indexOf("\"\"\""), block.indexOf("\nconst B"))), strings.map { it.text })
        // Nothing but the escaped quotes closes it: the block runs to the end of the file.
        val unclosed = errors("module m\nconst A: T = \"\"\"\n    say \\\"\"\"\nconst B: T = 1")
        assertEquals(unclosed.toString(), listOf(2), unclosed.map { it.first })
        assertTrue(unclosed.single().second.contains("LEX-25"))
    }

    /** LEX-2: a block comment the file ends inside, at the top level, is a parse error at its opening. */
    fun testUnclosedBlockCommentAtTheEndOfTheFile() {
        for (comment in listOf("/* never closed", "/* never closed\nstill open\n", "/**", "/*", "/*/", "/** doc *", "/* a **")) {
            val text = "module m\nconst A: T = 1\n\n$comment"
            val found = errors(text)
            assertTrue("$comment: $found", found.any { it.first == 4 && it.second.contains("LEX-2") })
            val offsets = PsiTreeUtil.collectElementsOfType(createPsiFile("comment.hgl", text), PsiErrorElement::class.java)
                .filter { it.errorDescription.contains("LEX-2") }.map { it.textOffset }
            assertEquals(comment, listOf(text.indexOf(comment)), offsets)
        }
        // Errors for what follows a documentation comment keep their own places before the unclosed comment:
        // no line break stands between them, so the end of the file reports them (SDOC-1, LEX-26).
        for (after in listOf("module m\n/** doc */\n/* note\n*/ /* never closed", "module m\n/** doc */\n\\\n/* never closed")) {
            val lines = errors(after).map { it.first }
            assertEquals(after + ": " + lines, listOf(3, 4), lines)
        }
        // Inside a construct that it leaves open it is reported at its opening, once, besides the missing closer
        // (LEX-2). The closer's error does not take the comment's place: it stands at or before the opening.
        for (text in listOf(
            "module m\nfn f() {\n    /* never closed\n    still open",
            "module m\nfn f() {\n    /* never closed",
            "module m\nfn f() {\n    let x = (1 +\n    /** never closed\n    still open",
            "module m\nconst A: T = /* never closed\n    still open",
            "module m\nconst A: T = f(1, /* never closed",
            "module m\nuse a::{b, /* never closed\n",
        )) {
            val psi = createPsiFile("inside.hgl", text)
            val found = PsiTreeUtil.collectElementsOfType(psi, PsiErrorElement::class.java)
            val comment = found.filter { it.errorDescription.contains("LEX-2") }
            val opening = text.indexOf("/*")
            assertEquals(text, listOf(opening), comment.map { it.textOffset })
            assertEquals(text, StringUtil.offsetToLineNumber(text, opening) + 1, StringUtil.offsetToLineNumber(text, comment.single().textOffset) + 1)
            val closer = found.filter { !it.errorDescription.contains("LEX-2") }
            assertTrue("$text: $found", closer.isNotEmpty() && closer.all { it.textOffset <= opening })
        }
        // Closed comments, including the shortest, are not errors, and a comment before the end is closed.
        for (comment in listOf("/**/", "/* a */", "/***/", "/* a **/", "/* */ # x")) {
            val found = errors("module m\nconst A: T = 1\n\n$comment")
            assertEquals("$comment: $found", emptyList<Pair<Int, String>>(), found.filter { it.second.contains("LEX-2") })
        }
        assertEquals(emptyList<Int>(), errorLines("module m\n/* a */\nconst A: T = 1\n/* b */\n"))
        // The comments after an unclosed text block are its text, an open one too.
        val block = errors("module m\nconst A: T = \"\"\"\n    alpha\n/* never closed")
        assertEquals(block.toString(), listOf(2), block.map { it.first })
    }

    /** LEX-25: a block the file ends inside runs to the end of the file, as one string; its lines are not read. */
    fun testUnclosedTextBlockRunsToTheEndOfTheFile() {
        val text = "module m\nconst A: T = \"\"\"\n    alpha (\n    fn {\nconst B: T = 1"
        val found = errors(text)
        assertEquals(found.toString(), listOf(2), found.map { it.first })
        assertTrue(found.single().second.contains("LEX-25"))
        val psi = createPsiFile("block.hgl", text)
        val block = PsiTreeUtil.collectElementsOfType(psi, com.intellij.psi.PsiElement::class.java)
            .single { it.node.elementType == HglTypes.STRING_LITERAL }
        assertEquals(text.substring(text.indexOf("\"\"\"")), block.text)
        // The lexer still reads an empty string and an unclosed one (HglQuoteHandler).
        val lexer = io.github.hhenson.hgl.lexer.HglLexerAdapter()
        lexer.start(text)
        val strings = ArrayList<String>()
        while (lexer.tokenType != null) {
            if (lexer.tokenType == HglTypes.STRING_LITERAL) strings += lexer.tokenText
            lexer.advance()
        }
        assertEquals(listOf("\"\"", "\""), strings)
    }

    /** The whitespace and comments after an unclosed text block are its text: no comment in it documents anything. */
    fun testUnclosedTextBlockTakesTheCommentsAtTheEnd() {
        for (end in listOf("\n/** doc */", "\n/** doc */\n# comment\n", "\n/** one */\n/** two */\n  ")) {
            val text = "module m\nconst A: T = \"\"\"\n    alpha" + end
            val found = errors(text)
            assertEquals(found.toString(), listOf(2), found.map { it.first })
            assertTrue(found.single().second.contains("LEX-25"))
            val psi = createPsiFile("block.hgl", text)
            val block = PsiTreeUtil.collectElementsOfType(psi, com.intellij.psi.PsiElement::class.java)
                .single { it.node.elementType == HglTypes.STRING_LITERAL }
            assertEquals(text.substring(text.indexOf("\"\"\"")), block.text)
        }
    }

    fun testIntegerRange() {
        assertAccepted("9223372036854775807", "0x7FFF_FFFF_FFFF_FFFF", "0b1", "-9223372036854775808", "- 9223372036854775808",
            "-0x8000_0000_0000_0000", "-0b1000000000000000000000000000000000000000000000000000000000000000", "-(9223372036854775807)")
        assertRejected("LEX-7", "9223372036854775808", "-9223372036854775809", "99999999999999999999")
        assertRejected("LEX-23", "0xFFFF_FFFF_FFFF_FFFF", "0x1_0000_0000_0000_0000")
        // 2^63 is an integer only as the minus's own operand.
        assertRejected("LEX-7", "0x8000_0000_0000_0000", "-(9223372036854775808)", "1 - 9223372036854775808",
            "-9223372036854775808.abs()", "[9223372036854775808]")
        // A configured minus is a call of the operator, and 2^63 its operand (constant.rs, symbols.rs).
        assertAccepted("-{mode: 1} 9223372036854775807")
        assertRejected("LEX-7", "-{mode: 1} 9223372036854775808")
        val enumeration = "module m\nenum Side {\n    lowest = -9223372036854775808,\n    highest = 9223372036854775808\n}"
        assertEquals(listOf(4), errorLines(enumeration))
    }

    fun testFloatRange() {
        assertAccepted("1e308", "1.7976931348623157e308", "1e-400", "4.9e-324", "1_000.5e3_0")
        assertRejected("LEX-20", "1e400", "1.7976931348623159e308", "2.5e308", "1_0e30_8")
    }

    fun testDurations() {
        assertAccepted("1d2h3m4s5ms6us", "1h30m", "1.5s", "0.5ms", "1.50s", "1_000ms", "106751991d")
        assertRejected("LEX-13", "1m1h", "1.5h30m", "1_000m1_000h", "1h1h", "1ms1s", "0.5us", "0.0000001s", "106751992d")
    }

    fun testTenors() {
        assertAccepted("1Y6M", "2W1D", "2B", "768614336404564650Y")
        assertRejected("LEX-28", "768614336404564651Y", "99999999999999999999D")
    }

    fun testDateTimeFields() {
        assertAccepted("@2024-02-29", "@2000-02-29", "@0001-01-01", "@2026-04-30", "@23:59:59.999999", "@00:00",
            "@2026-09-03T09:30+23:59", "@2026-09-03T09:30-23", "@2026-09-03T09:30Z", "@09:30[Europe/London]",
            "@2026-09-03T09:30[Europe/London]", "@2026-09-03T09:30:15.123456[Europe/London]", "@2026-09-03T09:30[0]")
        assertRejected("LEX-11", "@2026-02-29", "@1900-02-29", "@0000-01-01", "@2026-13-01", "@2026-00-10", "@2026-09-00",
            "@2026-04-31", "@24:00", "@09:60", "@2026-06-30T23:59:60Z")
        assertRejected("LEX-19", "@2026-09-03T09:30+24:00", "@2026-09-03T09:30-24", "@2026-09-03T09:30+01:60",
            "@2026-09-03T09:30+25:00[Europe/London]")
    }

    /** LEX-19: a written offset gives the UTC instant, whose year is 1 to 9999. Without one there is no such check. */
    fun testInstantRange() {
        assertAccepted("@0001-01-01T01:00+01", "@0001-01-01T00:00Z", "@0001-01-01T00:00-23:59",
            "@9999-12-31T22:59:59.999999-01", "@9999-12-31T23:59:59.999999Z", "@9999-12-31T23:59+23:59",
            "@0001-01-01T00:00[Europe/London]", "@9999-12-31T23:59[America/New_York]", "@0001-01-01T00:00")
        assertRejected("LEX-19", "@0001-01-01T00:59:59.999999+01", "@9999-12-31T23:00-01[UTC]", "@9999-12-31T23:00-01",
            "@0001-01-01T00:00+00:01[Europe/London]", "@0001-01-01T23:58+23:59")
    }

    fun testZoneNames() {
        assertAccepted("@[Europe/London]", "@[Etc/GMT+1]", "@[a.b/c-d/e_f]", "@[" + "a".repeat(255) + "]")
        assertRejected("LEX-12", "@[]", "@[/Europe]", "@[Europe/]", "@[Europe//London]", "@[.]", "@[Europe/../London]",
            "@[Europe/./London]", "@[" + "a".repeat(256) + "]", "@09:30[Europe//London]",
            "@2026-09-03T09:30[]", "@2026-09-03T09:30[Europe//London]")
    }

    /** The checks read the value only; a malformed literal is the lexer's error and is not reported twice. */
    fun testMalformedLiteralsAreReportedOnce() {
        for (value in listOf("@2026-09-03t09:30Z", "0x", "1e5m", "1hh")) {
            assertEquals(value, listOf(2), errorLines(constants(value)))
        }
        assertNull(HglLiteralValues.problem(HglTypes.TEMPORAL_LITERAL, "@2026-13"))
    }

    fun testDocumentationAttachesToDeclarations() {
        val text = """
            /** The module. */
            module m

            /** A function. */

            fn f() -> i64 => 1

            /** A structure. */
            struct S {
                /** A field. */
                value: i64
            }

            /** An enumeration. */
            enum E {
                /** First. */
                first,
                /** Second. */ second
            }

            errors {
                /** A code. */
                "m.code"
            }

            /** A native type. */
            native type N {
                /** A property. */
                size: i64
            }

            /** A constant. */
            const C: i64 = 1

            /** A test. */
            test t {
                /** A helper. */
                const fn one() -> i64 => 1
                assert one() == 1
            }
        """.trimIndent()
        assertEquals(emptyList<Pair<Int, String>>(), errors(text))
    }

    /** SDOC-1: the error is on the first source after a comment that documents nothing. */
    fun testUnattachedDocumentation() {
        val text = """
            module m
            fn f() -> i64 {
                /** Before a statement. */
                let first = 1
                return first
                /** Before the brace. */
            }
            struct S {
                /** Then a comment. */
                # An ordinary comment.
                value: i64
            }
            struct T {
                /** Twice. */
                /** The field's. */
                value: i64
            }
            /** Before an import. */
            use other::{x}
            /** At the end. */
        """.trimIndent()
        val found = errors(text)
        assertEquals(found.toString(), listOf(4, 7, 10, 15, 19, 20), found.map { it.first })
        assertTrue(found.all { it.second.contains("SDOC-1") })
        assertTrue(found[3].second, found[3].second.contains("repeated"))
        // The error stands at the comment that follows the documentation comment.
        val psi = createPsiFile("doc.hgl", text)
        val offsets = PsiTreeUtil.collectElementsOfType(psi, PsiErrorElement::class.java).map { it.textOffset }.sorted()
        assertTrue(offsets.contains(text.indexOf("# An ordinary comment.")))
        assertTrue(offsets.contains(text.indexOf("/** The field's. */")))
    }

    /** SDOC-1: a line continuation is not whitespace between a documentation comment and its declaration. */
    fun testLineContinuationDetachesDocumentation() {
        for (text in listOf("module m\n/** doc */\n\\\nfn f() => 1", "module m\n/** doc */ \\\nfn f() => 1")) {
            val found = errors(text)
            assertEquals(found.toString(), 1, found.size)
            assertTrue(found.single().second, found.single().second.contains("line continuation"))
            val psi = createPsiFile("doc.hgl", text)
            val error = PsiTreeUtil.findChildOfType(psi, PsiErrorElement::class.java)!!
            assertEquals(text.indexOf('\\'), error.textOffset)
            val function = PsiTreeUtil.findChildOfType(psi, io.github.hhenson.hgl.psi.HglFunctionDecl::class.java)!!
            assertNull(io.github.hhenson.hgl.documentation.HglDocumentation.attached(function))
        }
        // A continuation elsewhere leaves the comment attached.
        assertEquals(emptyList<Int>(), errorLines("module m\nconst A: i64 = 1 + \\\n    2\n/** doc */\nfn f() => 1"))
    }

    /**
     * The error for a comment after a documentation comment stands at that comment, outside the
     * declaration or statement that follows it on the same line.
     */
    fun testCommentAfterDocumentationOnTheDeclarationsLine() {
        for ((text, comment) in listOf(
            "module m\n/** First. */ /** Second. */ const C: i64 = 1" to "/** Second. */",
            "module m\n/** First. */\n/**\n * Second.\n */ fn f() -> i64 => 1" to "/**\n * Second.",
            "module m\nfn f() {\n    /** First. */\n    /*\n     * Note.\n     */ let x = 1\n}" to "/*\n     * Note.",
            "module m\nenum E { /** First. */ /** Second. */ a }" to "/** Second. */",
            "/** First. */ /** Second. */ module m" to "/** Second. */",
        )) {
            val psi = createPsiFile("doc.hgl", text)
            val error = PsiTreeUtil.collectElementsOfType(psi, PsiErrorElement::class.java).single()
            assertTrue(error.errorDescription, error.errorDescription.contains("SDOC-1"))
            assertEquals(text, text.indexOf(comment), error.textOffset)
            // Directly before the comment, beside it in the tree, not inside what follows it.
            val next = PsiTreeUtil.nextLeaf(error)!!
            assertTrue(text, next is com.intellij.psi.PsiComment)
            assertSame(text, next.parent, error.parent)
        }
    }

    /** A documented declaration keeps its comment when the one before it is rejected. */
    fun testRepeatedDocumentationKeepsTheLast() {
        val text = "module m\nstruct T {\n    /** Twice. */\n    /** The field's. */\n    value: i64\n}"
        val psi = createPsiFile("doc.hgl", text)
        val member = PsiTreeUtil.findChildOfType(psi, io.github.hhenson.hgl.psi.HglStructMember::class.java)!!
        assertEquals("The field's.", io.github.hhenson.hgl.documentation.HglDocumentation.attached(member))
    }

    /** LEX-21: a documentation comment that documents nothing still separates the statements around it. */
    fun testUnattachedDocumentationIsStillALineBreak() {
        val text = "module m\nfn f() {\n    first() /** one\n    line */ second()\n}"
        assertEquals(listOf(4), errorLines(text))
        val psi = createPsiFile("break.hgl", text)
        val statements = PsiTreeUtil.findChildrenOfType(psi, io.github.hhenson.hgl.psi.HglExpressionStmt::class.java)
        assertEquals(listOf("first()", "second()"), statements.map { it.text })
    }

    /**
     * These errors leave a declaration's form whole, so they bypass Grammar-Kit's frames
     * (ScopeFramesTest): every one is made by the two report helpers.
     */
    fun testSourceChecksReportThroughTheirHelpers() {
        val source = java.io.File("src/main/java/io/github/hhenson/hgl/parser/HglSourceChecks.java").readText()
        val calls = Regex("""\.error(Before)?\(""").findAll(source).map { it.range.first }.toList()
        val at = source.indexOf("private static void reportAt(PsiBuilder b, String message)")
        val before = source.indexOf("private static void reportBefore(PsiBuilder b, int back, String message)")
        val late = source.indexOf("private static void reportBefore(PsiBuilder b, PsiBuilder.Marker at, int back, String message)")
        assertTrue(at >= 0 && before >= 0 && late >= 0)
        assertEquals(listOf(source.indexOf(".error(message)", at), source.indexOf(".error(message)", before),
            source.indexOf(".errorBefore(message", late)), calls)
    }
}
