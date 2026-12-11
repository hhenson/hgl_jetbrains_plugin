package io.github.hhenson.hgl

import com.intellij.codeInsight.lookup.Lookup
import com.intellij.codeInsight.lookup.LookupElementPresentation

/** Completion of the callee of an `eval` or `run` harness target (#197). */
class HglHarnessCompletionTest : HglEditorFixture() {
    override fun setUp() {
        super.setUp()
        myFixture.addFileToProject("quotes.hgl", """
            module a.b
            export const fn chime_of(value: i64) -> i64 => value
            export const fn chorus<T>(value: T) -> T => value
        """.trimIndent())
    }

    private fun names(text: String): List<String> {
        myFixture.configureByText("app.hgl", text)
        // Null means that a single match was inserted, which would hide it from the assertions.
        return checkNotNull(myFixture.completeBasic()) { myFixture.editor.document.text }
            .map { it.lookupString }.sorted()
    }

    fun testOffersNamesInScopeAtTheCalleeBeforeTheArguments() {
        for (statement in listOf("eval chi<caret>()", "run chi<caret>()", "eval chi<caret>(value: 1)", "eval chi<caret><i64>(1)")) {
            val source = "application demo.app\nconst fn chime(value: i64) -> i64 => value\nconst fn chimes(value: i64) -> i64 => value\n$statement\n"
            // chime_of is an export of another module, offered at an unqualified name (#193).
            assertEquals(source, listOf("chime", "chime_of", "chimes"), names(source).filter { it.startsWith("chime") })
        }
    }

    fun testOffersExportsAtTheQualifiedCallee() {
        val source = "application demo.app\nuse a.b as m\neval m::ch<caret>()\n"
        assertEquals(listOf("chime_of", "chorus"), names(source))
    }

    fun testOffersNamesInTestsAndAfterCallOptions() {
        val local = "const fn chime(value: i64) -> i64 => value\nconst fn chimes(value: i64) -> i64 => value\n"
        for (body in listOf(
            "eval chi<caret>()",
            "assert true\n    eval chi<caret>()",
            "eval { x: 1 } chi<caret>()",
            "eval {\n        x: 1\n    } chi<caret>()",
            "eval { x: {1: 2}, y: 3 } chi<caret>()",
            "eval {\n        x: {1: 2},\n        y: 3\n    } chi<caret>()",
            "eval {\n        x: {1: 2}\n    } chi<caret><i64>()",
        )) {
            val source = "module demo\n${local}test t {\n    $body\n}\n"
            assertTrue(source, "chime" in names(source))
        }
    }

    fun testOffersExportsAfterMultilineOptions() {
        val source = "application demo.app\nuse a.b as m\neval {\n    x: {1: 2}\n} m::ch<caret>()\n"
        assertEquals(listOf("chime_of", "chorus"), names(source))
    }

    /** #198's exported names at an unqualified callee: offered with their module, and choosing one adds the `use`. */
    fun testOffersAndImportsExportsAtTheUnqualifiedCallee() {
        val expected = mapOf(
            "application demo.app\neval ch<caret>()\n" to "application demo.app\n\nuse a.b::{chime_of}\n\neval chime_of()\n",
            "application demo.app\neval {\n    x: {1: 2}\n} ch<caret>()\n" to
                "application demo.app\n\nuse a.b::{chime_of}\n\neval {\n    x: {1: 2}\n} chime_of()\n",
            "module demo\ntest t {\n    eval ch<caret>()\n}\n" to "module demo\n\nuse a.b::{chime_of}\n\ntest t {\n    eval chime_of()\n}\n",
        )
        for ((source, result) in expected) {
            myFixture.configureByText("app.hgl", source)
            val items = checkNotNull(myFixture.completeBasic()) { myFixture.editor.document.text }
            assertEquals(source, listOf("chime_of (a.b)", "chorus (a.b)"), items.map {
                val tail = LookupElementPresentation.renderElement(it).tailText.orEmpty()
                it.lookupString + Regex(""" \(([\w.]+)\)$""").find(tail)?.let { module -> " (${module.groupValues[1]})" }.orEmpty()
            }.filter { it.endsWith(")") }.sorted())
            myFixture.lookup.currentItem = items.single { it.lookupString == "chime_of" }
            myFixture.finishLookup(Lookup.NORMAL_SELECT_CHAR)
            assertEquals(source, result, myFixture.editor.document.text)
        }
    }

    fun testStillOffersNamesInsideTheArguments() {
        val source = "application demo.app\nconst fn chime(value: i64) -> i64 => value\nconst fn chimes(value: i64) -> i64 => value\neval chime(chi<caret>)\n"
        assertTrue(source, "chime" in names(source))
    }
}
