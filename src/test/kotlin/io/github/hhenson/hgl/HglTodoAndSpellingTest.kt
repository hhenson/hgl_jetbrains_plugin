package io.github.hhenson.hgl

import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.search.PsiTodoSearchHelper
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.spellchecker.SpellCheckerManager
import com.intellij.spellchecker.inspections.Splitter
import com.intellij.spellchecker.tokenizer.SpellcheckingStrategy
import com.intellij.spellchecker.tokenizer.TokenConsumer

class HglTodoAndSpellingTest : HglEditorFixture() {
    private fun todos(source: String): List<String> {
        val file = myFixture.configureByText("todo.hgl", source)
        return PsiTodoSearchHelper.getInstance(project).findTodoItems(file)
            .map { file.text.substring(it.textRange.startOffset, it.textRange.endOffset) }
    }

    /** A word at its offset in the file. */
    private data class Word(val text: String, val offset: Int)

    /**
     * What the registered spell-checking strategy offers for [source]: every element goes through
     * the strategy the platform picks for HGL. [checked] holds the file ranges it hands to a
     * splitter, [words] what the splitter finds in them.
     */
    private inner class Spelling(source: String) {
        val text: String
        val checked = mutableListOf<TextRange>()
        private val words = mutableListOf<Word>()

        init {
            val file = myFixture.configureByText("spell.hgl", source)
            text = file.text
            val consumer = object : TokenConsumer() {
                override fun consumeToken(
                    element: PsiElement, text: String, useRename: Boolean, offset: Int, rangeToCheck: TextRange,
                    splitter: Splitter,
                ) {
                    val base = element.textRange.startOffset + offset
                    checked += rangeToCheck.shiftRight(base)
                    splitter.split(text, rangeToCheck) { range ->
                        words += Word(range.substring(text), base + range.startOffset)
                    }
                }
            }
            for (element in PsiTreeUtil.collectElements(file) { true }) {
                val strategy = SpellcheckingStrategy.getSpellcheckingStrategy(element) ?: continue
                strategy.getTokenizer(element).tokenize(element, consumer)
            }
        }

        /** The words missing from the spell checker's dictionaries. */
        fun typos(): List<Word> {
            val checker = SpellCheckerManager.getInstance(project)
            return words.filter { checker.hasProblem(it.text) }.sortedBy { it.offset }
        }

        /** [word] where the source first has it. */
        fun at(word: String) = Word(word, text.indexOf(word))
    }

    private fun typos(source: String): List<String> = Spelling(source).typos().map { it.text }.sorted()

    fun testTodoInLineBlockAndDocumentationCommentsIsFound() {
        val found = todos(
            """
            module todos
            # TODO: line
            /* FIXME: block */
            /** TODO: documented */
            fn one() -> i64 => 1
            """.trimIndent(),
        )
        assertEquals(3, found.size)
    }

    /** TST-12: an expected error annotation is a pragma, so its code is no prose to find a `TODO` in. */
    fun testTodoInExpectedErrorAnnotationIsNotFound() {
        val found = todos(
            """
            module todos
            # expect-error(constraint, "TODO")
            const flag: bool = 1
            # TODO: a comment
            """.trimIndent(),
        )
        // Only the comment's item: a TODO item runs to the end of its line.
        assertEquals(listOf("TODO: a comment"), found)
    }

    fun testTodoInsideStringIsNotFound() {
        val found = todos(
            """
            module todos
            const text: str = "TODO: not a comment"
            const block: str = ${"\"\"\""}FIXME: text${"\"\"\""}
            """.trimIndent(),
        )
        assertEquals(emptyList<String>(), found)
    }

    fun testTodoInUnfinishedBlockCommentAtEndOfFileIsFoundWhole() {
        assertEquals(listOf("TODO"), todos("module todos\n/* TODO"))
        assertEquals(listOf("TODO"), todos("module todos\n/** TODO"))
        assertEquals(listOf("FIXME"), todos("module todos\n/* FIXME"))
    }

    fun testTodoAtEndOfFinishedBlockCommentIsFoundWhole() {
        assertEquals(listOf("TODO"), todos("module todos\n/* TODO*/"))
        assertEquals(listOf("TODO"), todos("module todos\n/** TODO*/"))
    }

    fun testMisspellingInCommentDocumentationStringAndDeclarationNameIsReported() {
        val found = typos(
            """
            module spelling
            # a commment
            /** a documentaton comment */
            const text: str = "a mispeled string\n"
            fn declaaration() -> i64 => 1
            """.trimIndent(),
        )
        assertEquals(listOf("commment", "declaaration", "documentaton", "mispeled"), found)
    }

    fun testExpectedErrorAnnotationIsNotSpellChecked() {
        val source = """
            module spelling
            # expect-error(constraint, "mispeled.codde")
            const flag: bool = 1
            # a commment
        """.trimIndent()
        val spelling = Spelling(source)
        assertEquals(listOf("commment"), spelling.typos().map { it.text })
        val annotation = spelling.text.indexOf("# expect-error")
        assertTrue(spelling.checked.none { it.startOffset >= annotation && it.startOffset < annotation + "# expect-error(constraint, \"mispeled.codde\")".length })
    }

    fun testReferencesImportsAndKeywordsAreNotChecked() {
        val found = typos(
            """
            module spelling
            use other.paths::{importted}
            fn declaaration() -> i64 => 1
            fn caller() -> i64 => declaaration()
            """.trimIndent(),
        )
        // Only the declaration is reported, not the call, the imported name or any keyword.
        assertEquals(listOf("declaaration"), found)
    }

    fun testUnicodeEscapeInStringsAndTextBlocksIsNotChecked() {
        val spelling = Spelling(
            """
            module spelling
            const text: str = "mispeled\u{abcde}recieve \u{10FFFF} \n\u{0}"
            const block: str = ${"\"\"\""}
                seperate\u{FaCe}occured
                \u{abcde}
                ${"\"\"\""}
            """.trimIndent(),
        )
        val escapes = listOf("\\u{abcde}", "\\u{10FFFF}", "\\n", "\\u{0}", "\\u{FaCe}").flatMap { escape ->
            Regex.fromLiteral(escape).findAll(spelling.text).map { TextRange(it.range.first, it.range.last + 1) }
        }
        assertEquals(6, escapes.size)
        assertEquals(emptyList<TextRange>(), escapes.filter { escape -> spelling.checked.any { it.intersectsStrict(escape) } })
        assertEquals(listOf("mispeled", "recieve", "seperate", "occured").map(spelling::at), spelling.typos())
    }

    fun testEscapedBackslashBeforeUIsNotAUnicodeEscape() {
        val spelling = Spelling(
            """
            module spelling
            const text: str = "\\u{mispeled} \\\u{abcde} recieve"
            """.trimIndent(),
        )
        assertEquals(listOf("mispeled", "recieve").map(spelling::at), spelling.typos())
    }

    fun testUnfinishedUnicodeEscapeStaysInItsLiteral() {
        val spelling = Spelling(
            """
            module spelling
            const text: str = "mispeled \u{
            # a commment }
            const other: str = "recieve \u{seperate"
            const last: str = "\u{
            """.trimIndent(),
        )
        assertEquals(listOf("mispeled", "commment", "recieve", "seperate").map(spelling::at), spelling.typos())
    }
}
