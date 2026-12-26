package io.github.hhenson.hgl

import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.util.PsiTreeUtil
import io.github.hhenson.hgl.psi.HglFile
import io.github.hhenson.hgl.psi.HglFunctionDecl

/** Completion after `alias::` (UNIT-12). */
class HglQualifiedCompletionTest : HglEditorFixture() {
    private lateinit var quotes: HglFile

    private val exports = listOf("Quote", "Side", "limit", "mid", "price", "price_of")

    override fun setUp() {
        super.setUp()
        quotes = myFixture.addFileToProject("quotes.hgl", """
            module a.b
            export struct Quote { bid: f64 }
            export const fn price(quote: Quote) -> f64 => quote.bid
            export operator price_of<T>(value: T) -> f64
            impl fn price_of(value: f64) -> f64 => value
            const fn price_hidden() -> f64 => 1.0
            test price_test { assert true }
        """.trimIndent()) as HglFile
        myFixture.addFileToProject("quotes_part.hgl", """
            module a.b part more
            export enum Side { buy, sell }
            export const limit: i64 = 10
            export fn mid(quote: Quote) -> f64 => quote.bid
            export operator price_of(value: str) -> f64
            struct Private { bid: f64 }
        """.trimIndent())
        myFixture.addFileToProject("other.hgl", "module a.c\nexport const price_other: i64 = 1")
        myFixture.addFileToProject("core.hgl", "module core\nexport const price_core: i64 = 1")
    }

    private fun complete(body: String): List<LookupElement> {
        myFixture.configureByText("sample.hgl", "module sample\nuse a.b as m\nuse a.c as other\nconst price_local: i64 = 1\n$body")
        // Null means that a single match was inserted, which would hide it from the assertions.
        return checkNotNull(myFixture.completeBasic()) { myFixture.editor.document.text }.toList()
    }

    private fun names(body: String) = complete(body).map { it.lookupString }.sorted()

    fun testOffersExportsOfEveryPartInExpressionAndTypePosition() {
        for (body in listOf(
            "const fn f() -> f64 => m::<caret>",
            "const fn f() -> f64 {\n    return m::<caret>\n}",
            "const fn f() -> f64 {\n    m::<caret>\n}",
            "const fn f() -> f64 => g(m::<caret>)",
            "fn f(xs: list<i64>) => xs[m::<caret>]",
            "fn f(value: m::<caret>) -> f64 => 1.0",
            "fn f(value: list<m::<caret>>) -> f64 => 1.0",
            "struct Row { quote: m::<caret> }",
            "test t {\n    assert m::<caret>\n}",
        )) assertEquals(body, exports, names(body))
    }

    fun testPrefixNarrowsTheExports() {
        for (body in listOf(
            "const fn f() -> f64 => m::pri<caret>",
            "const fn f() -> f64 => m::pri<caret>(1.0)",
            "fn f(value: m::pri<caret>) -> f64 => 1.0",
        )) assertEquals(body, listOf("price", "price_of"), names(body))
    }

    fun testBreaksAndCommentsAfterTheSeparatorOfferOnlyExports() {
        for (gap in listOf("\n    ", " /* side */ ")) {
            val body = "const fn f() -> f64 => m::$gap<caret>"
            assertEquals(body, exports, names(body))
        }
    }

    fun testUnknownOrShadowedAliasOffersNothing() {
        for (body in listOf(
            "const fn f() -> f64 => missing::<caret>",
            "fn f(value: missing::<caret>) -> f64 => 1.0",
            "const fn f(m: i64) -> f64 => m::<caret>",
            "const fn f() -> f64 {\n    let m = 1\n    return m::<caret>\n}",
        )) assertEquals(body, emptyList<String>(), names(body))
    }

    fun testPresentationMatchesUnqualifiedCompletion() {
        fun presentations(elements: List<LookupElement>) = elements.filter { it.lookupString in exports }.associate {
            val shown = LookupElementPresentation.renderElement(it)
            it.lookupString to listOf(shown.icon, shown.typeText, shown.tailText)
        }
        val qualified = presentations(complete("const fn f() -> f64 => m::<caret>"))
        assertEquals("const fn", qualified.getValue("price")[1])
        assertEquals("(quote) -> f64", qualified.getValue("price")[2])
        assertEquals(": i64", qualified.getValue("limit")[2])

        myFixture.configureByText("sample.hgl", "module a.b part sample\nconst fn f() -> f64 => <caret>")
        assertEquals(qualified, presentations(myFixture.completeBasic().toList()))
    }

    fun testRenamingAnExportUpdatesTheList() {
        val body = "const fn f() -> f64 => m::<caret>"
        assertEquals(exports, names(body))
        val price = PsiTreeUtil.findChildrenOfType(quotes, HglFunctionDecl::class.java).single { it.name == "price" }
        WriteCommandAction.runWriteCommandAction(project) { price.setName("cost") }
        assertEquals((exports - "price" + "cost").sorted(), names(body))
    }
}
