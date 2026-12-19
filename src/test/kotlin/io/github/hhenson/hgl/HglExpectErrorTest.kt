package io.github.hhenson.hgl

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import io.github.hhenson.hgl.highlighting.HglColors
import io.github.hhenson.hgl.highlighting.HglDiagnosticCatalogue
import io.github.hhenson.hgl.highlighting.HglSyntaxHighlighter
import io.github.hhenson.hgl.lexer.HglLexerAdapter
import io.github.hhenson.hgl.psi.HglTypes
import java.io.File

/** TST-12: an `expect-error` annotation is a pragma, coloured by part, and a malformed one is warned about. */
class HglExpectErrorTest : BasePlatformTestCase() {
    private val annotation = Regex("""# expect-error\((\S+), "(.*)"\)""")

    private fun load(): String {
        val text = File("src/test/testData/highlighting/expectError.hgl").readText()
        myFixture.configureByText("expect_error.hgl", text)
        return text
    }

    private fun lineStart(text: String, line: String) = text.indexOf(line).also { assertTrue(line, it >= 0) }

    fun testTokenIsColouredAsAnnotationAndOtherCommentsAsComments() {
        val highlighter = HglSyntaxHighlighter()
        assertEquals(listOf(HglColors.EXPECT_ERROR), highlighter.getTokenHighlights(HglTypes.EXPECT_ERROR).toList())
        assertEquals(listOf(HglColors.LINE_COMMENT), highlighter.getTokenHighlights(HglTypes.LINE_COMMENT).toList())
    }

    fun testKeywordCategoryAndCodeAreColouredForEveryCategoryInUse() {
        val text = load()
        val highlights = myFixture.doHighlighting(HighlightSeverity.INFORMATION)
        fun coloursAt(offset: Int, length: Int) = highlights
            .filter { it.startOffset == offset && it.endOffset == offset + length }
            .mapNotNull { it.forcedTextAttributesKey }
        val found = mutableSetOf<String>()
        for (match in annotation.findAll(text)) {
            val (category, code) = match.destructured
            val start = match.range.first
            val keyword = start + "# ".length
            val categoryStart = keyword + "expect-error(".length
            val codeStart = categoryStart + category.length + ", ".length
            assertContainsElements(coloursAt(keyword, "expect-error".length), HglColors.EXPECT_ERROR_KEYWORD)
            assertContainsElements(coloursAt(categoryStart, category.length), HglColors.EXPECT_ERROR_CATEGORY)
            assertContainsElements(coloursAt(codeStart, code.length + 2), HglColors.EXPECT_ERROR_CODE)
            found += category
        }
        for (category in listOf("type", "constraint", "operator", "injectable", "name", "phase", "parse", "module")) {
            assertContainsElements(found, category)
        }
    }

    fun testOnlyMalformedAnnotationsAreWarnedAbout() {
        val text = load()
        val warnings = myFixture.doHighlighting(HighlightSeverity.WARNING)
            .filter { it.severity == HighlightSeverity.WARNING }
            .associate { text.substring(it.startOffset, it.endOffset) to it.description }
        assertEquals(
            setOf(
                "types", "\"type.mismatched\"", "\"type.mismatch\"", "# expect-error(type)",
                "# expect-error(type, type.mismatch)", "# expect-errors are not annotations",
                "# expect-error(type, \"type.mismatch\")",
            ),
            warnings.keys,
        )
        assertTrue(warnings.getValue("types").startsWith("Unknown diagnostic category `types`"))
        assertTrue(warnings.getValue("\"type.mismatched\"").contains("`type.mismatched` is no code of the `type` category"))
        assertTrue(warnings.getValue("# expect-error(type)").startsWith("Malformed expected error annotation"))
        assertTrue(warnings.getValue("# expect-error(type, type.mismatch)").startsWith("Malformed expected error annotation"))
    }

    fun testWarningsStandOnTheMalformedPartOnly() {
        val text = load()
        val warnings = myFixture.doHighlighting(HighlightSeverity.WARNING).filter { it.severity == HighlightSeverity.WARNING }
        fun warned(line: String): Boolean {
            val start = lineStart(text, line)
            return warnings.any { it.startOffset >= start && it.startOffset < start + line.length }
        }
        assertFalse(warned("# A plain comment stays a comment."))
        assertFalse(warned("# expect-error(constraint, \"my.module_code\")"))
        assertFalse(warned("# expect-error(function-kind, \"call.role\")"))
        assertFalse(warned("# expect-error(shape, \"delta.unsupported_shape\")"))
        assertTrue(warned("# expect-error(name, \"type.mismatch\")"))
        // An annotation after code on its line is not alone on it.
        val trailing = warnings.single { text.substring(it.startOffset, it.endOffset).startsWith("# expect-error(type, \"type.mismatch\")") }
        assertTrue(trailing.description.contains("stands alone on its line"))
    }

    fun testCatalogueCoversTheCategoriesInUse() {
        assertContainsElements(
            HglDiagnosticCatalogue.categories,
            "type", "constraint", "operator", "injectable", "name", "phase", "parse", "module", "shape", "function-kind",
        )
        assertContainsElements(HglDiagnosticCatalogue.codesByCategory.getValue("type"), "type.mismatch")
        assertContainsElements(HglDiagnosticCatalogue.codesByCategory.getValue("operator"), "operator.no_candidate")
    }

    /** The catalogue is the pinned chapter's source-rejection table, not a list kept by hand. */
    fun testCatalogueIsThePinnedSpecCatalog() {
        val chapter = File("spec/hgl_spec/spec/language/errors-and-diagnostics.md").readLines()
        val table = chapter.dropWhile { !it.startsWith("| Category | Code |") }.drop(2).takeWhile { it.startsWith("|") }
        val row = Regex("""\| ([a-z-]+) \| `([a-z0-9_.]+)` \|.*""")
        val pinned = table.map { row.matchEntire(it)!!.destructured.let { (category, code) -> category to code } }
        val loaded = HglDiagnosticCatalogue.codesByCategory.flatMap { (category, codes) -> codes.map { category to it } }
        assertTrue(pinned.isNotEmpty())
        assertEquals(pinned.toSet(), loaded.toSet())
    }

    /** Every annotation of the pinned examples is a catalogue row, and lexes as the annotation token. */
    fun testEveryAnnotationOfThePinnedExamplesIsACatalogueRowAndOneToken() {
        val files = listOf("spec", "core").flatMap { File("src/test/testData/parser/$it").walkTopDown().filter { f -> f.extension == "hgl" }.toList() }
        var annotations = 0
        for (file in files) {
            val lexer = HglLexerAdapter()
            lexer.start(file.readText())
            while (lexer.tokenType != null) {
                val text = lexer.tokenText
                if (Regex("""^#[ \t]*expect-error""").containsMatchIn(text)) {
                    assertEquals(file.name + ": " + text, HglTypes.EXPECT_ERROR, lexer.tokenType)
                    val (category, code) = annotation.matchEntire(text.replace(Regex("""\s+$"""), ""))!!.destructured
                    assertContainsElements(HglDiagnosticCatalogue.codesByCategory[category].orEmpty(), code)
                    annotations++
                }
                lexer.advance()
            }
        }
        assertTrue(annotations > 100)
    }

    fun testDefaultsDifferFromCommentsInDarculaAndDefault() {
        val manager = EditorColorsManager.getInstance()
        for (name in listOf("Default", "Darcula")) {
            val scheme = manager.getScheme(name) ?: error("no $name colour scheme")
            fun colour(key: TextAttributesKey) = scheme.getAttributes(key)?.foregroundColor ?: error("$name: no colour for $key")
            val comment = colour(HglColors.LINE_COMMENT)
            val base = colour(HglColors.EXPECT_ERROR)
            assertFalse("$name: annotation colour equals comment colour", comment == base)
            for (key in listOf(HglColors.EXPECT_ERROR_KEYWORD, HglColors.EXPECT_ERROR_CATEGORY, HglColors.EXPECT_ERROR_CODE)) {
                assertFalse("$name: $key equals comment colour", colour(key) == comment)
            }
            // The parts are told apart from one another.
            assertEquals(3, listOf(HglColors.EXPECT_ERROR_KEYWORD, HglColors.EXPECT_ERROR_CATEGORY, HglColors.EXPECT_ERROR_CODE).map(::colour).toSet().size)
        }
    }
}
