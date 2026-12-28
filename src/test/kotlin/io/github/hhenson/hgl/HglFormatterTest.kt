package io.github.hhenson.hgl

import com.intellij.lang.ASTNode
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.TokenType
import com.intellij.testFramework.ParsingTestCase
import io.github.hhenson.hgl.formatting.HglFormatter
import io.github.hhenson.hgl.parser.HglParserDefinition
import io.github.hhenson.hgl.psi.HglTokenSets
import io.github.hhenson.hgl.psi.HglTypes
import java.io.File

/** SDOC-5 layout: Reformat Code changes whitespace only and keeps the parse. */
class HglFormatterTest : ParsingTestCase("parser", "hgl", HglParserDefinition()) {

    override fun getTestDataPath(): String = "src/test/testData"

    /** Over the pinned corpus the tree is unchanged and a second pass changes nothing. */
    fun testCorpusKeepsTreeAndIsIdempotent() {
        val failures = ArrayList<String>()
        var count = 0
        var changed = 0
        for (directory in listOf("spec", "core", "golden")) {
            val root = File(testDataPath, "parser/$directory")
            for (file in root.walkTopDown().filter { it.isFile && it.extension == "hgl" }.sortedBy { it.path }) {
                count++
                val text = file.readText()
                val once = format(text)
                if (once != text) changed++
                val name = "$directory/${file.name}"
                if (shape(text) != shape(once)) failures += "$name: the tree changed\n${firstDifference(shape(text), shape(once))}"
                val twice = format(once)
                if (twice != once) failures += "$name: a second pass changed the text\n${firstDifference(once, twice)}"
            }
        }
        assertTrue("no corpus files; run tools/refresh_test_data.sh", count > 0)
        assertTrue(
            "${failures.size} of $count files ($changed reformatted):\n" + failures.joinToString("\n"),
            failures.isEmpty(),
        )
    }

    fun testDispatchAndMeshSeparateDefinitionsAndIndentKeysAndBodies() = check(
        """
        |module prices
        |dispatch worth(what: atomic<Instrument>) -> f64
        |impl fn worth(what: atomic<Share>) -> f64 {
        |return what.spot
        |}
        |export dispatch label(what: atomic<Instrument>) -> str {
        |return what.id
        |}
        |mesh price(id: str) -> result<f64, error>
        |impl fn price(id: str) -> result<f64, error> => ok(1.0)
        |export mesh quote(what: atomic<Instrument> with key {
        |type,
        |.desk.id,
        |}) -> result<str, error> {
        |return ok(what.id)
        |}
        """,
        """
        |module prices
        |dispatch worth(what: atomic<Instrument>) -> f64
        |
        |impl fn worth(what: atomic<Share>) -> f64 {
        |    return what.spot
        |}
        |
        |export dispatch label(what: atomic<Instrument>) -> str {
        |    return what.id
        |}
        |
        |mesh price(id: str) -> result<f64, error>
        |
        |impl fn price(id: str) -> result<f64, error> => ok(1.0)
        |
        |export mesh quote(what: atomic<Instrument> with key {
        |    type,
        |    .desk.id,
        |}) -> result<str, error> {
        |    return ok(what.id)
        |}
        """,
    )

    fun testCastContinuationAndMemberNamedAs() {
        check(
            """
            |module prices
            |use stocks as lib
            |fn cast(x: Instrument) -> lib::Share? {
            |let share = x as
            |lib::Share
            |assert x is lib::Share
            |return share
            |}
            """,
            """
            |module prices
            |use stocks as lib
            |
            |fn cast(x: Instrument) -> lib::Share? {
            |    let share = x as
            |        lib::Share
            |    assert x is lib::Share
            |    return share
            |}
            """,
        )
        for ((end, indent) in listOf("x as" to "        ", "x is" to "        ", "x.as" to "    ")) {
            val text = "module prices\nfn f(x: Instrument) {\n    return $end\n"
            assertEquals(indent, HglFormatter.lineIndent(createPsiFile("enter", text), text.length))
        }
    }

    fun testBlocksIndentByNesting() = check(
        """
        |module m
        |
        |fn f(x: i64) -> i64 {
        |let y = x
        |        if y > 0 {
        |  return y
        |}
        |    else {
        |return 0
        |    }
        |}
        """,
        """
        |module m
        |
        |fn f(x: i64) -> i64 {
        |    let y = x
        |    if y > 0 {
        |        return y
        |    }
        |    else {
        |        return 0
        |    }
        |}
        """,
    )

    fun testMultiLineArgumentLists() = check(
        """
        |module m
        |
        |fn f() -> i64 {
        |let total = g(
        |1,
        |            2,
        |)
        |    return g(1,
        |  2)
        |}
        """,
        """
        |module m
        |
        |fn f() -> i64 {
        |    let total = g(
        |        1,
        |        2,
        |    )
        |    return g(1,
        |        2)
        |}
        """,
    )

    /** A continuation aligned under the line above keeps its column relative to that line. */
    fun testAlignedArgumentsMoveWithTheirLine() = check(
        """
        |module m
        |
        |test t {
        |assert eval g(a: [1,  2],
        |              b: [10, 20]) == [11, 22]
        |}
        """,
        """
        |module m
        |
        |test t {
        |    assert eval g(a: [1,  2],
        |                  b: [10, 20]) == [11, 22]
        |}
        """,
    )

    fun testGenericParameterList() = check(
        """
        |module m
        |
        |operator summarize<
        |T,
        |        const max_size: i64,
        |    >(window: rolling_window<T, max_size>) -> T
        """,
        """
        |module m
        |
        |operator summarize<
        |    T,
        |    const max_size: i64,
        |>(window: rolling_window<T, max_size>) -> T
        """,
    )

    /** Clauses and continued expressions take one step; a body brace and `else` do not. */
    fun testContinuationLines() = check(
        """
        |module m
        |
        |fn f<T>(value: T) -> T
        |requires T in {f64}
        |=> value
        |
        |fn g(a: f64)
        |-> f64
        |{
        |a
        |}
        |
        |fn h(a: f64) -> f64 =>
        |a
        |+ 1.0
        """,
        """
        |module m
        |
        |fn f<T>(value: T) -> T
        |    requires T in {f64}
        |    => value
        |
        |fn g(a: f64)
        |    -> f64
        |{
        |    a
        |}
        |
        |fn h(a: f64) -> f64 =>
        |    a
        |    + 1.0
        """,
    )

    /** EXPR-34, GEN-16h: the type after `is` continues its line, and an option's braces indent what is in them. */
    fun testTypeTestsAndRequirementOptions() = check(
        """
        |module m
        |
        |const fn f(x: Shape) -> bool => x is
        |Round
        |
        |const fn g<T>(a: T) -> bool
        |requires eq_{
        |abs: f64,
        |}(T, T) => true
        """,
        """
        |module m
        |
        |const fn f(x: Shape) -> bool => x is
        |    Round
        |
        |const fn g<T>(a: T) -> bool
        |    requires eq_{
        |        abs: f64,
        |    }(T, T) => true
        """,
    )

    fun testSwitchCases() = check(
        """
        |module m
        |
        |fn f(x: i64) -> str {
        |switch x {
        |case 1:
        |return "one"
        |default:
        |return "other"
        |}
        |}
        """,
        """
        |module m
        |
        |fn f(x: i64) -> str {
        |    switch x {
        |        case 1:
        |            return "one"
        |        default:
        |            return "other"
        |    }
        |}
        """,
    )

    /** LEX-25: a text block moves with its line, so its value keeps the same text. */
    fun testTextBlockMovesWithItsLine() = check(
        """
        |module m
        |
        |fn usage() -> str {
        |let text = ${"\"\"\""}
        |    Usage: run
        |
        |      -v  verbose
        |    ${"\"\"\""}
        |return text
        |}
        """,
        """
        |module m
        |
        |fn usage() -> str {
        |    let text = ${"\"\"\""}
        |        Usage: run
        |
        |          -v  verbose
        |        ${"\"\"\""}
        |    return text
        |}
        """,
    )

    /** Removing the shift would cut into the text: the block stays as written. */
    fun testTextBlockThatCannotMoveStays() = check(
        """
        |module m
        |
        |fn usage() -> str {
        |        let text = ${"\"\"\""}
        |    Usage
        |${"\"\"\""}
        |    return text
        |}
        """,
        """
        |module m
        |
        |fn usage() -> str {
        |    let text = ${"\"\"\""}
        |    Usage
        |${"\"\"\""}
        |    return text
        |}
        """,
    )

    fun testTextBlockInAnArgumentList() = check(
        """
        |module m
        |
        |fn f() -> str {
        |return join(
        |${"\"\"\""}
        |    a
        |    ${"\"\"\""},
        |"b",
        |)
        |}
        """,
        """
        |module m
        |
        |fn f() -> str {
        |    return join(
        |        ${"\"\"\""}
        |            a
        |            ${"\"\"\""},
        |        "b",
        |    )
        |}
        """,
    )

    fun testDocumentationCommentMovesWhole() = check(
        """
        |module m
        |
        |struct S {
        |/**
        | Summary.
        |
        | Fields:
        |     x: the value
        | */
        |x: i64
        |}
        """,
        """
        |module m
        |
        |struct S {
        |    /**
        |     Summary.
        |
        |     Fields:
        |         x: the value
        |     */
        |    x: i64
        |}
        """,
    )

    /** SDOC-5: one blank line between definitions, imports together, comments stay with what follows. */
    fun testBlankLinesBetweenDefinitions() = check(
        """
        |module m
        |use a::{b}
        |use a::{c}
        |fn f() -> i64 => 1
        |# About g.
        |fn g() -> i64 => 2
        |
        |
        |
        |fn h() -> i64 => 3
        """,
        """
        |module m
        |use a::{b}
        |use a::{c}
        |
        |fn f() -> i64 => 1
        |
        |# About g.
        |fn g() -> i64 => 2
        |
        |fn h() -> i64 => 3
        """,
    )

    /** An application's statements are not definitions (SVC-11, UNIT-14): the specification's lines stay. */
    fun testApplicationStatementsStayTogether() {
        for (name in listOf("services-and-adaptors-1", "program-execution-4")) {
            val text = File(testDataPath, "parser/spec/$name.hgl").readText()
            assertEquals(name, text, format(text))
        }
    }

    fun testTrailingSpacesAndAlignedComments() = check(
        "module m\n\nfn f() -> i64 {   \n    let x = 1        # one\n                     # two\n  return x\n}\n",
        "module m\n\nfn f() -> i64 {\n    let x = 1        # one\n                     # two\n    return x\n}\n",
    )

    /** LEX-15: an added line break takes the source's first form. */
    fun testAddedLineBreakTakesTheSourceForm() = check(
        "module m\r\nfn f() -> i64 {\r\nreturn 1\r\n}\r\nfn g() -> i64 => 2\r\n",
        "module m\r\nfn f() -> i64 {\r\n    return 1\r\n}\r\n\r\nfn g() -> i64 => 2\r\n",
    )

    /** Spaces between tokens carry meaning (LEX-27) and stay as written. */
    fun testSpacesWithinALineStay() = check(
        "module m\n\nfn f() -> bool {\nreturn  x <y\n}\n",
        "module m\n\nfn f() -> bool {\n    return  x <y\n}\n",
    )

    /** A selection touching any line of a moving text block formats the block and its first line whole. */
    fun testSelectionInsideATextBlockMovesItWhole() {
        val source = """
            |module m
            |
            |fn usage() -> str {
            |let text = ${"\"\"\""}
            |    Usage: run
            |
            |      -v  verbose
            |    ${"\"\"\""}
            |return text
            |}
            |""".trimMargin()
        val moved = """
            |module m
            |
            |fn usage() -> str {
            |    let text = ${"\"\"\""}
            |        Usage: run
            |
            |          -v  verbose
            |        ${"\"\"\""}
            |return text
            |}
            |""".trimMargin()
        // Content only, the closing delimiter only, and the opening line only.
        checkSelection(source, "Usage: run", moved)
        checkSelection(source, "    ${"\"\"\""}\n", moved)
        checkSelection(source, "let text", moved)
        // Only the line break after the content line.
        val lineBreak = source.indexOf("Usage: run") + "Usage: run".length
        checkRange(source, TextRange(lineBreak, lineBreak + 1), moved)
        // Outside the block, the block stays as written.
        checkSelection(source, "return text", source.replace("return text", "    return text"))
    }

    fun testSelectionInsideADocumentationComment() {
        val source = """
            |module m
            |
            |struct S {
            |/**
            | Summary.
            |
            | Fields:
            |     x: the value
            | */
            |x: i64
            |}
            |""".trimMargin()
        val moved = """
            |module m
            |
            |struct S {
            |    /**
            |     Summary.
            |
            |     Fields:
            |         x: the value
            |     */
            |x: i64
            |}
            |""".trimMargin()
        checkSelection(source, "Fields:", moved)
        checkSelection(source, "x: the value", moved)
        checkSelection(source, " */", moved)
    }

    /** A selection's end is exclusive: whole lines ending where a text block's line starts leave the block alone. */
    fun testSelectionEndingAtALineStartLeavesThatLine() {
        val quotes = "\"\"\""
        val source = "module m\n\nfn usage() -> str {\nlet n = 1\nlet text = $quotes\n    Usage\n    $quotes\nreturn text\n}\n"
        val from = source.indexOf("let n")
        checkRange(source, TextRange(from, source.indexOf("let text")), source.replace("let n", "    let n"))
        // The caret on a line formats that line.
        val caret = source.indexOf("return")
        checkRange(source, TextRange(caret, caret), source.replace("return", "    return"))
    }

    /** A tab after a token moves what follows it by other than the line's shift; alignment is not kept across it. */
    fun testTabAfterATokenDoesNotKeepAlignment() = check(
        "module m\n\nfn f() -> i64 {\n return g(1,\t2,\n                3,\n)\n}\n",
        "module m\n\nfn f() -> i64 {\n    return g(1,\t2,\n        3,\n    )\n}\n",
    )

    /** LEX-15: CR, a space, LF are two line breaks; joining them into one CRLF would drop the blank line. */
    fun testSpacesBetweenALoneCrAndAnLfStay() =
        check("module m\nfn a() -> i64 => 1\r \nfn b() -> i64 => 2\n", "module m\nfn a() -> i64 => 1\r \nfn b() -> i64 => 2\n")

    /** CR-only blank runs collapse as LF ones do. */
    fun testCrOnlyBlankRunCollapses() = check(
        "module m\rfn a() -> i64 => 1\r\r\r\rfn b() -> i64 => 2\r",
        "module m\rfn a() -> i64 => 1\r\rfn b() -> i64 => 2\r",
    )

    /** After a lone CR the run keeps a blank line whose break starts with CR, so nothing joins into CRLF. */
    fun testBlankRunAfterALoneCrKeepsACrLine() = check(
        "module m\nfn a() -> i64 => 1\r \n\r\rfn b() -> i64 => 2\n",
        "module m\nfn a() -> i64 => 1\r\rfn b() -> i64 => 2\n",
    )

    /** A selection touching one line of a blank run formats the run whole. */
    fun testSelectionInABlankRunFormatsTheRun() {
        val source = "module m\n\nfn a() -> i64 => 1\n\n  \n\nfn b() -> i64 => 2\n"
        val spaces = source.indexOf("  ")
        checkRange(source, TextRange(spaces, spaces + 2), "module m\n\nfn a() -> i64 => 1\n\nfn b() -> i64 => 2\n")
    }

    /** An added LF goes before a lone CR, not after it, where it would make one CRLF. */
    fun testAddedLineBreakAfterALoneCr() =
        check("module m\nfn a() -> i64 => 1\rfn b() -> i64 => 2\n", "module m\nfn a() -> i64 => 1\n\rfn b() -> i64 => 2\n")

    private fun checkSelection(source: String, marker: String, expected: String) {
        val at = source.indexOf(marker)
        assertTrue("no $marker", at >= 0)
        checkRange(source, TextRange(at, at + marker.trimEnd('\n').length), expected)
    }

    private fun checkRange(source: String, range: TextRange, expected: String) {
        val file = createPsiFile("selected", source)
        val result = HglFormatter.apply(source, HglFormatter.edits(file, listOf(range)))
        assertEquals("selection $range", expected, result)
        assertEquals("tree changed for selection $range", shape(source), shape(result))
    }

    fun testLineIndentForEnter() {
        val text = "module m\n\nfn f() -> i64 {\n    let x = a +\n\n    return g(1,\n\n}\n"
        val file = createPsiFile("enter", text)
        assertEquals("        ", HglFormatter.lineIndent(file, text.indexOf("+\n") + 2))
        assertEquals("        ", HglFormatter.lineIndent(file, text.indexOf("1,\n") + 3))
        assertEquals("", HglFormatter.lineIndent(file, text.length))
        val header = "module m\n\nfn f() -> i64 =>\n"
        assertEquals("    ", HglFormatter.lineIndent(createPsiFile("eof", header), header.length))
        // Inside a text block the indent is part of the value: Enter leaves it alone.
        val block = "module m\n\nfn f() -> str {\n    let t = \"\"\"\n        a\n        \"\"\"\n    return t\n}\n"
        assertNull(HglFormatter.lineIndent(createPsiFile("text", block), block.indexOf("a\n")))
    }

    private fun check(input: String, expected: String) {
        // Margin text is a raw string from a new line; anything else is exact, line breaks included.
        val source = if (input.startsWith("\n")) input.trimMargin() + "\n" else input
        val wanted = if (expected.startsWith("\n")) expected.trimMargin() + "\n" else expected
        if (!input.startsWith("\n")) assertEquals("line breaks reach the formatter", input, createPsiFile("raw", input).text)
        val once = format(source)
        assertEquals(wanted, once)
        assertEquals("tree changed", shape(source), shape(once))
        assertEquals("second pass changed the text", once, format(once))
    }

    /** LEX-16: a leading byte order mark is kept, and the indentation after it goes in one pass. */
    fun testLeadingByteOrderMarkIsKept() {
        val marked = "\uFEFFmodule m\n\nconst fn f() -> i64 => 1\n"
        assertEquals(marked, format(marked))
        val indented = "\uFEFF    module m\n"
        val once = format(indented)
        assertEquals("\uFEFFmodule m\n", once)
        assertEquals(once, format(once))
    }

    private fun format(text: String): String = HglFormatter.format(createPsiFile("formatted", text))

    /**
     * The tree with whitespace dropped, each run of line breaks counted once, and a text
     * block or comment by its content: a text block by its value (LEX-25), a comment
     * with each line's leading spaces removed.
     */
    private fun shape(text: String): String {
        val out = StringBuilder()
        shape(createPsiFile("shape", text).node, out)
        return out.toString()
    }

    private fun shape(node: ASTNode, out: StringBuilder) {
        val type = node.elementType
        val psi = node.psi
        if (node.firstChildNode == null) {
            when {
                type == TokenType.WHITE_SPACE -> if (node.chars.contains('\\')) out.append("\\ ")
                type == HglTypes.NEWLINE -> if (!out.endsWith("NL ")) out.append("NL ")
                type in HglTokenSets.COMMENTS -> out.append(type).append('[')
                    .append(node.text.lines().joinToString("\n") { it.trimStart(' ', '\t') }).append("] ")
                type == HglTypes.STRING_LITERAL && node.text.startsWith("\"\"\"") ->
                    out.append("TEXT[").append(textBlockValue(node.text)).append("] ")
                psi is PsiErrorElement -> out.append("ERROR(").append(psi.errorDescription).append(") ")
                else -> out.append(type).append('[').append(node.text).append("] ")
            }
            return
        }
        out.append(type).append(if (psi is PsiErrorElement) "(${psi.errorDescription})" else "").append("( ")
        var child = node.firstChildNode
        while (child != null) {
            shape(child, out)
            child = child.treeNext
        }
        out.append(") ")
    }

    private fun textBlockValue(text: String): String {
        val lines = text.split(Regex("\r\n|\r|\n"))
        if (lines.size < 2) return "MALFORMED $text"
        val prefix = lines.last().removeSuffix("\"\"\"")
        if (prefix.any { it != ' ' && it != '\t' }) return "MALFORMED $text"
        return lines.subList(1, lines.size - 1).joinToString("\n") { line ->
            when {
                line.all { it == ' ' || it == '\t' } -> ""
                line.startsWith(prefix) -> line.removePrefix(prefix)
                else -> "MALFORMED $line"
            }
        }
    }

    private fun firstDifference(a: String, b: String): String {
        val at = a.zip(b).indexOfFirst { (x, y) -> x != y }.let { if (it < 0) minOf(a.length, b.length) else it }
        val from = maxOf(0, at - 120)
        return "  before: ${a.substring(from, minOf(a.length, at + 120))}\n  after:  ${b.substring(from, minOf(b.length, at + 120))}"
    }
}
