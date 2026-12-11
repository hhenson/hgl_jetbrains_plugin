package io.github.hhenson.hgl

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
            assertEquals(source, listOf("chime", "chimes"), names(source).filter { it.startsWith("chime") })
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

    fun testStillOffersNamesInsideTheArguments() {
        val source = "application demo.app\nconst fn chime(value: i64) -> i64 => value\nconst fn chimes(value: i64) -> i64 => value\neval chime(chi<caret>)\n"
        assertTrue(source, "chime" in names(source))
    }
}
