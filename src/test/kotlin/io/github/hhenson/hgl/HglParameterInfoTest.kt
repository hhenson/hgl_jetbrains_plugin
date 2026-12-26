package io.github.hhenson.hgl

import com.intellij.lang.parameterInfo.LanguageParameterInfo
import com.intellij.lang.parameterInfo.UpdateParameterInfoContext
import com.intellij.testFramework.utils.parameterInfo.MockCreateParameterInfoContext
import com.intellij.testFramework.utils.parameterInfo.MockParameterInfoUIContext
import com.intellij.testFramework.utils.parameterInfo.MockUpdateParameterInfoContext
import io.github.hhenson.hgl.editor.HglCallSignature
import io.github.hhenson.hgl.editor.HglParameterInfoHandler
import io.github.hhenson.hgl.psi.HglArguments

class HglParameterInfoTest : HglEditorFixture() {
    private val handler = HglParameterInfoHandler()

    private fun configure(body: String, header: String = "module info") {
        myFixture.configureByText("info.hgl", header + "\n" + body.trimIndent())
    }

    /** The popup's lines with the current parameter in `«»`, or null when no popup opens. */
    private fun popup(body: String, header: String = "module info"): List<String>? {
        configure(body, header)
        val (owner, signatures) = open() ?: return null
        assertSame(owner, updatedOwner(owner))
        return lines(owner, signatures)
    }

    private fun open(): Pair<HglArguments, Array<HglCallSignature>>? {
        val context = MockCreateParameterInfoContext(myFixture.editor, myFixture.file)
        val owner = handler.findElementForParameterInfo(context) ?: return null
        return owner to context.itemsToShow!!.map { it as HglCallSignature }.toTypedArray()
    }

    private fun updateContext(owner: HglArguments, signatures: Array<HglCallSignature>): UpdateParameterInfoContext {
        val mock = MockUpdateParameterInfoContext(myFixture.editor, myFixture.file, arrayOf<Any>(*signatures))
        // The mock reports the caret as the list's start; the IDE reports where the popup opened.
        return object : UpdateParameterInfoContext by mock {
            override fun getParameterListStart() = owner.textRange.startOffset
        }
    }

    private fun updatedOwner(owner: HglArguments): HglArguments? =
        handler.findElementForUpdatingParameterInfo(updateContext(owner, emptyArray()))

    private fun lines(owner: HglArguments, signatures: Array<HglCallSignature>): List<String> {
        handler.updateParameterInfo(owner, updateContext(owner, signatures))
        return signatures.map {
            val ui = MockParameterInfoUIContext(owner)
            handler.updateUI(it, ui)
            val text = ui.text!!
            if (ui.highlightStart < 0) text
            else text.substring(0, ui.highlightStart) + "«" + text.substring(ui.highlightStart, ui.highlightEnd) +
                "»" + text.substring(ui.highlightEnd)
        }
    }

    private val add = "fn add(a: i64, b: i64 = 2) -> i64 => a\n"

    fun testHandlerIsRegistered() {
        assertTrue(LanguageParameterInfo.INSTANCE.allForLanguage(HglLanguage)
            .any { it is HglParameterInfoHandler })
    }

    fun testPositionalAndNamedArgumentsHighlightTheirParameter() {
        fun call(arguments: String) = popup(add + "fn caller() -> i64 => add($arguments)")
        assertEquals(listOf("(«a: i64», b: i64 = 2) -> i64"), call("<caret>"))
        assertEquals(listOf("(a: i64, «b: i64 = 2») -> i64"), call("1, <caret>"))
        assertEquals(listOf("(«a: i64», b: i64 = 2) -> i64"), call("1<caret>, 2"))
        assertEquals(listOf("(a: i64, «b: i64 = 2») -> i64"), call("b: <caret>"))
        assertEquals(listOf("(«a: i64», b: i64 = 2) -> i64"), call("b: 1, a: <caret>2"))
        assertEquals(listOf("(a: i64, b: i64 = 2) -> i64"), call("1, 2, <caret>"))
        assertEquals(listOf("(a: i64, b: i64 = 2) -> i64"), call("b: 1, <caret>"))
        assertEquals(listOf("(a: i64, b: i64 = 2) -> i64"), call("c: <caret>"))
    }

    fun testIncompleteAndMultiLineCalls() {
        val second = listOf("(a: i64, «b: i64 = 2») -> i64")
        assertEquals(second, popup(add + "fn caller() -> i64 => add(1, <caret>"))
        assertEquals(second, popup(add + "fn caller() -> i64 => add(1, <caret>\nfn next() -> i64 => 1"))
        assertEquals(second, popup(add + "fn caller() -> i64 => add(\n    1,\n    <caret>\n)"))
        assertEquals(second, popup(add + "fn caller() -> i64 {\n    return add(1, # one\n        <caret>)\n}"))
        assertNull(popup(add + "fn caller() -> i64 => add(1)<caret>"))
        assertNull(popup(add + "fn caller() -> i64 => add<caret>(1)"))
    }

    fun testDeclarationTextLosesCommentsAndLineBreaksButKeepsLiterals() {
        val declaration = "fn long(\n    a: i64,  # first\n    b: str =\n        \"two  spaces\",\n) => a\n"
        assertEquals(listOf("(«a: i64», b: str = \"two  spaces\")"), popup(declaration + "fn caller() => long(<caret>)"))
    }

    fun testNestedCallsFollowTheCaret() {
        val max = "fn max(left: i64, right: i64) -> i64 => left\n"
        val nested = add + max + "fn caller() -> i64 => add(1, max(<caret>2, 3))"
        assertEquals(listOf("(«left: i64», right: i64) -> i64"), popup(nested))
        assertEquals(
            listOf("(a: i64, «b: i64 = 2») -> i64"),
            popup(add + max + "fn caller() -> i64 => add(1, max(2, 3)<caret>)"),
        )
        assertEquals(
            listOf("(a: i64, «b: i64 = 2») -> i64"),
            popup(add + max + "fn caller() -> i64 => add(1, (max<caret>(2, 3)))"),
        )

        // A popup opened on the outer call stays on it while the caret is in the nested one.
        configure(add + max + "fn caller() -> i64 => add(<caret>1, max(2, 3))")
        val (outer, signatures) = open()!!
        val text = myFixture.file.text
        myFixture.editor.caretModel.moveToOffset(text.indexOf("3))"))
        assertSame(outer, updatedOwner(outer))
        assertEquals(listOf("(a: i64, «b: i64 = 2») -> i64"), lines(outer, signatures))
        myFixture.editor.caretModel.moveToOffset(text.length)
        assertNull(updatedOwner(outer))
    }

    fun testOperatorCandidatesUseTheOperatorsNames() {
        // GEN-4: a call names the operator's parameter, whatever the candidate writes.
        val declarations = """
            operator twice(value: i64) -> i64
            impl fn twice(count: i64) -> i64 => count
            impl const fn twice(value: i64, extra: i64 = 1) -> i64 => value
        """.trimIndent() + "\n"
        assertEquals(
            listOf(
                "(«value: i64») -> i64", "(«count: i64») -> i64", "(«value: i64», extra: i64 = 1) -> i64",
            ),
            popup(declarations + "fn caller() -> i64 => twice(value: <caret>)"),
        )
        assertEquals(
            listOf("(value: i64) -> i64", "(count: i64) -> i64", "(value: i64, «extra: i64 = 1») -> i64"),
            popup(declarations + "fn caller() -> i64 => twice(1, extra: <caret>)"),
        )
    }

    fun testSameNameFunctionsAreAllListed() {
        val declarations = "fn pick(a: i64) -> i64 => a\nconst fn pick(a: str, b: str) -> str => a\n"
        assertEquals(
            listOf("(«a: i64») -> i64", "(«a: str», b: str) -> str"),
            popup(declarations + "fn caller() => pick(<caret>)"),
        )
    }

    fun testAliasCallsListExportedOperatorsAndImportedCandidates() {
        myFixture.addFileToProject("lib.hgl", """
            module lib
            export operator scale(x: f64, factor: f64 = 2.0) -> f64
            impl fn scale(x: f64, factor: f64) -> f64 => x
            fn hidden(a: i64) -> i64 => a
        """.trimIndent())
        myFixture.addFileToProject("more.hgl", """
            module more
            use lib::{scale}
            impl fn scale(x: i64, factor: f64) -> f64 => factor
        """.trimIndent())
        val lines = popup("use lib as l\nfn caller() -> f64 => l::scale(1.0, <caret>)")!!
        assertSameElements(
            lines,
            "(x: f64, «factor: f64 = 2.0») -> f64",
            "(x: f64, «factor: f64») -> f64",
            "(x: i64, «factor: f64») -> f64",
        )
        assertEquals(3, popup("use lib::{scale}\nfn caller() -> f64 => scale(<caret>)")!!.size)
        assertNull(popup("use lib as l\nfn caller() => l::hidden(<caret>)"))
        assertNull(popup("fn caller() => l::scale(<caret>)"))
    }

    fun testPositionalAndNamedPacks() {
        val spread = "fn spread(head: i64, rest: ...i64) -> i64 => head\n"
        val rest = listOf("(head: i64, «rest: ...i64») -> i64")
        assertEquals(rest, popup(spread + "fn caller() => spread(1, <caret>)"))
        assertEquals(rest, popup(spread + "fn caller() => spread(1, 2, 3<caret>)"))
        assertEquals(rest, popup(spread + "fn caller(xs: i64) => spread(...xs<caret>)"))
        assertEquals(rest, popup(spread + "fn caller(xs: i64) => spread(...xs, <caret>)"))
        val keyed = "fn keyed<...Fields>(a: i64, fields: ...{Fields}) -> i64 => a\n"
        assertEquals(
            listOf("<...Fields>(a: i64, «fields: ...{Fields}») -> i64"),
            popup(keyed + "fn caller() => keyed(1, label: <caret>)"),
        )
        assertEquals(
            listOf("<...Fields>(a: i64, fields: ...{Fields}) -> i64"),
            popup(keyed + "fn caller() => keyed(1, <caret>)"),
        )
    }

    fun testAllGenericParametersShowAndOnlyValuesCanBeNamed() {
        val ratio = "fn ratio<T, const zero: i64 = 0>(a: T) -> T => a\n"
        assertEquals(
            listOf("<T, «const zero: i64 = 0»>(a: T) -> T"),
            popup(ratio + "fn caller() => ratio(1, zero: <caret>)"),
        )
        assertEquals(listOf("<T, const zero: i64 = 0>(«a: T») -> T"), popup(ratio + "fn caller() => ratio<i64>(<caret>)"))
        // GEN-8: a type parameter is not given by name.
        assertEquals(listOf("<T, const zero: i64 = 0>(a: T) -> T"), popup(ratio + "fn caller() => ratio(T: <caret>)"))
    }

    fun testPackCardinalityAndRequiresClausesAreShown() {
        val declarations = """
            operator bounded<T, ...Rest>(first: T, rest: ...Rest) -> T
            impl fn bounded<T, ...Rest{1:*}>(first: T, rest: ...Rest) -> T
                requires T in struct => first
        """.trimIndent() + "\n"
        assertEquals(
            listOf(
                "<T, ...Rest>(«first: T», rest: ...Rest) -> T",
                "<T, ...Rest{1:*}>(«first: T», rest: ...Rest) -> T requires T in struct",
            ),
            popup(declarations + "fn caller() => bounded(<caret>)"),
        )
    }

    fun testCallbackCallsShowTheFunctionType() {
        assertEquals(
            listOf("(i64, «count: i64») -> i64"),
            popup("fn relay(f: fn(i64, count: i64) -> i64) -> i64 => f(1, <caret>)"),
        )
    }

    fun testStructConstructorsListEveryField() {
        val structs = """
            abstract struct Base {
                id: i64
                venue: str = "x"
            }
            struct Quote : Base {
                bid: f64
                venue = "lse"
                ask: f64?
            }
        """.trimIndent() + "\n"
        val fields = "id: i64, venue: str = \"lse\", "
        assertEquals(
            listOf("(${fields}«bid: f64», ask: f64?)"),
            popup(structs + "fn caller() => Quote(id: 1, bid: <caret>)"),
        )
        // TYPE-5: a constructor takes no positional argument.
        assertEquals(listOf("(${fields}bid: f64, ask: f64?)"), popup(structs + "fn caller() => Quote(<caret>)"))
        // TYPE-3: abstract values are not constructible.
        assertNull(popup(structs + "fn caller() => Base(<caret>)"))
    }

    fun testImportedGenericConstructorsAndCyclicParents() {
        myFixture.addFileToProject("shapes.hgl", "module shapes\nexport struct Box<T> {\n    value: T\n}\n")
        assertEquals(listOf("<T>(«value: T»)"), popup("use shapes as s\nfn caller() => s::Box<i64>(value: <caret>)"))
        assertEquals(listOf("<T>(«value: T»)"), popup("use shapes::{Box}\nfn caller() => Box(value: <caret>)"))
        // TYPE-5: a constructor's names are fields, even where a generic value has the same spelling.
        assertEquals(
            listOf("<const size: i64 = 2>(«size: i64»)"),
            popup("struct Sized<const size: i64 = 2> {\n    size: i64\n}\nfn caller() => Sized(size: <caret>)"),
        )
        assertEquals(
            listOf("(b: i64, «a: i64»)"),
            popup("abstract struct B : A {\n    b: i64\n}\nstruct A : B {\n    a: i64\n}\nfn caller() => A(a: <caret>)"),
        )
    }

    fun testHarnessAndApplicationCalls() {
        val second = listOf("(a: i64, «b: i64 = 2») -> i64")
        assertEquals(second, popup(add + "test adds {\n    assert eval add([1], <caret>) == [1]\n}"))
        assertEquals(second, popup(add + "add(1, <caret>)", header = "application info"))
    }

    fun testUnresolvedAndUncallableCalleesShowNothing() {
        assertNull(popup("fn caller() => missing(<caret>)"))
        assertNull(popup(add + "fn caller() => add(missing(<caret>))"))
        assertNull(popup(add + "fn caller(row: i64) => row.add(<caret>)"))
        assertNull(popup(add + "fn caller() {\n    let add = 1\n    add(<caret>)\n}"))
        assertNull(popup("fn caller(x: i64) => x(<caret>)"))
    }

    fun testCoreRemoveParameterInfoShowsOperatorAndVarCandidates() {
        myFixture.addFileToProject(
            "core/collection_operations.hgl",
            java.io.File("src/test/testData/parser/core/hgl_native_collection_operations.hgl").readText(),
        )
        val first = listOf(
            "<C, K>(«values: C», key: K)",
            "<K, V>(«var values: dict<K, V>», key: K)",
            "<T>(«var values: set<T>», key: T)",
        )
        val second = listOf(
            "<C, K>(values: C, «key: K»)",
            "<K, V>(var values: dict<K, V>, «key: K»)",
            "<T>(var values: set<T>, «key: T»)",
        )
        assertEquals(first, popup("""const fn drop(var limits: dict<str, i64>) { remove(<caret>limits, "bid") }"""))
        assertEquals(second, popup("""const fn drop(var limits: dict<str, i64>) { remove(limits, <caret>"bid") }"""))
        assertEquals(first, popup("""const fn drop(var limits: dict<str, i64>) { remove(values: <caret>limits, key: "bid") }"""))
    }
}
