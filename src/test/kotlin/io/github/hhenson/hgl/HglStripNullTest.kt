package io.github.hhenson.hgl

import com.intellij.lang.annotation.HighlightSeverity
import io.github.hhenson.hgl.highlighting.HglColors

class HglStripNullTest : HglEditorFixture() {
    fun testConstraintTypesUseContextualHighlighting() {
        val source = """
            module constraints
            const fn matches<T>(value: T) -> bool
                requires T in {strip_null(T), dict<str, strip_null(T)>} => true
            const fn strip_null(value: i64) -> i64 => value
            const fn ordinary() -> i64 => strip_null(1)
        """.trimIndent()
        myFixture.configureByText("constraints.hgl", source)
        val highlights = myFixture.doHighlighting(HighlightSeverity.INFORMATION)
        val occurrences = Regex("strip_null").findAll(source).toList()
        fun keys(index: Int) = highlights.filter {
            it.startOffset == occurrences[index].range.first && it.endOffset == occurrences[index].range.last + 1
        }.map { it.forcedTextAttributesKey }
        assertContainsElements(keys(0), HglColors.CONTEXTUAL_KEYWORD)
        assertContainsElements(keys(1), HglColors.CONTEXTUAL_KEYWORD)
        assertContainsElements(keys(3), HglColors.FUNCTION_CALL)
        assertFalse(HglColors.CONTEXTUAL_KEYWORD in keys(3))
    }

    fun testCompletionIsLimitedToConstraintTypes() {
        fun suggestions(declaration: String): List<String> {
            myFixture.configureByText("completion.hgl", "module completion\n$declaration")
            myFixture.completeBasic()
            return myFixture.lookupElementStrings.orEmpty()
        }

        assertContainsElements(suggestions("const fn f<T>(x: T) -> T requires <caret> => x"), "strip_null")
        assertContainsElements(suggestions("const fn f<T>(x: T) -> T requires T in {strip_null(<caret>)} => x"), "i64", "strip_null")
        assertContainsElements(suggestions("const fn f<T>(x: T) -> T requires T in {dict<str, <caret>>} => x"), "strip_null")
        assertDoesntContain(suggestions("const fn f(x: <caret>) => x"), "strip_null")
        assertDoesntContain(suggestions("const fn f(x: i64) -> i64 => <caret>"), "strip_null")
    }
}
