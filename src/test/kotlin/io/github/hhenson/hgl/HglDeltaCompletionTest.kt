package io.github.hhenson.hgl

import com.intellij.codeInsight.lookup.Lookup

class HglDeltaCompletionTest : HglEditorFixture() {
    private val header = "module delta_labels\nconst fn sample(other: i64) -> str => convert<str>("

    private fun complete(expression: String): Set<String> {
        myFixture.configureByText("sample.hgl", header + expression + ")")
        myFixture.completeBasic()
        return myFixture.lookupElementStrings.orEmpty().toSet()
    }

    fun testDeltaIsOfferedInATypeAnnotation() {
        myFixture.configureByText("annotation.hgl", "module labels\nstruct Change { payload: <caret> }")
        myFixture.completeBasic()
        assertContainsElements(myFixture.lookupElementStrings.orEmpty(), "delta")
    }

    fun testCollectionTypeDeterminesTheConstructorProperties() {
        for (type in listOf("list<i64>", "list<i64, 2>")) {
            assertEquals(setOf("updated", "removed", "size_modified"), complete("delta<$type>(<caret>)"))
        }
        assertEquals(setOf("added", "removed"), complete("delta<set<i64>>(<caret>)"))
        assertEquals(setOf("updated", "removed"), complete("delta<dict<str, i64>>(<caret>)"))
    }

    fun testNullableAndAtomicNullableDeltasOfferValue() {
        for (type in listOf("i64?", "atomic<i64?>", "atomic<list<i64>?>", "atomic<tuple<i64, str>?>", "atomic<Page?>")) {
            assertEquals(setOf("value"), complete("delta<$type>(<caret>)"))
        }
        assertEquals(setOf("value"), complete("delta<list<atomic<list<i64>?>>>(updated: [0: delta<atomic<list<i64>?>>(<caret>)])"))
        assertEquals(setOf("value"), complete("delta<Page>(lines: delta<atomic<list<i64>?>>(<caret>))"))
        for (expression in listOf(
            "delta<atomic<list<i64>?>>(value: [1], <caret>)",
            "delta<atomic<list<i64>?>>(<caret>, value: [1, 2])",
            "delta<atomic<list<i64>?>>(value: <caret>)",
            "delta<atomic<list<i64>>>(<caret>)",
            "delta<atomic<i64>>(<caret>)",
        )) {
            assertDoesntContain(complete(expression), "value")
        }
    }

    fun testSkipPropertiesAlreadyWrittenAndUseTheInnermostConstructor() {
        assertEquals(setOf("removed", "size_modified"), complete("delta<list<i64>>(updated: [0: 4], <caret>)"))
        assertEquals(setOf("updated", "removed"), complete("delta<list<i64>>(<caret>, size_modified: 3)"))
        assertEquals(setOf("added", "removed"), complete("delta<dict<str, set<i64>>>(updated: [\"x\": delta<set<i64>>(<caret>)])"))
        for (expression in listOf("delta<list<i64>>(size_modified: <caret>)", "delta<list<i64>?>(<caret>)",
                "delta<i64>(<caret>)", "delta<tuple<i64, i64>>(<caret>)")) {
            assertDoesntContain(complete(expression), "updated", "removed", "added", "size_modified")
        }
    }

    fun testInsertingAPropertyAddsOrReusesItsColon() {
        for ((input, expected, choice) in listOf(
            Triple("delta<list<i64>>(<caret>)", "delta<list<i64>>(updated: <caret>)", "updated"),
            Triple("delta<list<i64>>(up<caret>dated: [0: 7])", "delta<list<i64>>(updated: <caret>[0: 7])", "updated"),
            Triple("delta<atomic<list<i64>?>>(<caret>)", "delta<atomic<list<i64>?>>(value: <caret>)", "value"),
            Triple("delta<atomic<list<i64>?>>(val<caret>: [1, 2])", "delta<atomic<list<i64>?>>(value: <caret>[1, 2])", "value"),
        )) {
            complete(input)
            myFixture.lookup?.let { lookup ->
                lookup.currentItem = lookup.items.single { it.lookupString == choice }
                myFixture.finishLookup(Lookup.NORMAL_SELECT_CHAR)
            }
            myFixture.checkResult(header + expected + ")")
        }
    }
}
