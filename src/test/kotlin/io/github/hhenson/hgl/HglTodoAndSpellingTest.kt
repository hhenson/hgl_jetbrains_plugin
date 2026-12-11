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

    /**
     * The misspelled words the registered spell-checking strategy offers for [source]: every
     * element goes through the strategy the platform picks for HGL, and the words it hands to the
     * splitter are looked up in the spell checker's dictionaries.
     */
    private fun typos(source: String): List<String> {
        val file = myFixture.configureByText("spell.hgl", source)
        val checker = SpellCheckerManager.getInstance(project)
        val words = mutableListOf<String>()
        val consumer = object : TokenConsumer() {
            override fun consumeToken(
                element: PsiElement, text: String, useRename: Boolean, offset: Int, rangeToCheck: TextRange, splitter: Splitter,
            ) {
                splitter.split(text, rangeToCheck) { range -> words += range.substring(text) }
            }
        }
        for (element in PsiTreeUtil.collectElements(file) { true }) {
            val strategy = SpellcheckingStrategy.getSpellcheckingStrategy(element) ?: continue
            strategy.getTokenizer(element).tokenize(element, consumer)
        }
        return words.filter { checker.hasProblem(it) }.sorted()
    }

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
}
