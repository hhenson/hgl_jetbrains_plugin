package io.github.hhenson.hgl

import com.intellij.psi.search.PsiTodoSearchHelper
import com.intellij.spellchecker.inspections.SpellCheckingInspection

class HglTodoAndSpellingTest : HglEditorFixture() {
    private fun todos(source: String): List<String> {
        val file = myFixture.configureByText("todo.hgl", source)
        return PsiTodoSearchHelper.getInstance(project).findTodoItems(file)
            .map { file.text.substring(it.textRange.startOffset, it.textRange.endOffset) }
    }

    private fun typos(source: String): List<String> {
        myFixture.enableInspections(object : SpellCheckingInspection() {})
        myFixture.configureByText("spell.hgl", source)
        return myFixture.doHighlighting().mapNotNull { it.description }
            .filter { it.startsWith("Typo") }
            .map { Regex("'(.*)'").find(it)!!.groupValues[1] }
            .sorted()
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
