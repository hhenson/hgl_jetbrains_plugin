package io.github.hhenson.hgl

import com.intellij.psi.PsiErrorElement
import com.intellij.psi.util.PsiTreeUtil
import io.github.hhenson.hgl.psi.HglIndexExpr
import io.github.hhenson.hgl.psi.HglParameter
import io.github.hhenson.hgl.psi.HglSliceTail
import io.github.hhenson.hgl.psi.HglStructMember
import io.github.hhenson.hgl.psi.HglUseAlias
import io.github.hhenson.hgl.reference.IndexType
import io.github.hhenson.hgl.reference.indexType
import java.io.File

class HglSliceTest : HglEditorFixture() {
    private fun configure(text: String) = myFixture.configureByText("sample.hgl", text.trimIndent())

    fun testAliasAndShadowingParameterHaveIndependentReferences() {
        val library = myFixture.addFileToProject("library.hgl", "module library\nexport const b: i64 = 1")
        fun source(alias: String, start: String, step: String) = """
            module sample
            use library as $alias
            fn element(xs: list<i64>) => xs[$alias::b]
            fn every(xs: list<i64>, $start: i64, $step: i64) => xs[$start::$step]
        """.trimIndent()
        val file = configure(source("a", "a", "b"))
        myFixture.checkHighlighting()
        val aliasOffset = file.text.indexOf("a::b")
        val valueOffset = file.text.lastIndexOf("a::b")
        val alias = file.findReferenceAt(aliasOffset)!!.resolve()!!
        assertInstanceOf(alias, HglUseAlias::class.java)
        assertEquals(library, file.findReferenceAt(aliasOffset + 3)!!.resolve()?.containingFile)
        assertEquals(1, myFixture.findUsages(alias).size)
        for (offset in listOf(valueOffset, valueOffset + 3)) {
            val target = file.findReferenceAt(offset)!!.resolve()!!
            assertInstanceOf(target, HglParameter::class.java)
            assertEquals(file.text[offset].toString(), (target as HglParameter).name)
            assertEquals(1, myFixture.findUsages(target).size)
        }
        myFixture.renameElement(alias, "positions")
        myFixture.checkResult(source("positions", "a", "b"))
        for ((name, replacement) in listOf("b" to "by", "a" to "first")) {
            myFixture.editor.caretModel.moveToOffset(file.text.lastIndexOf(name))
            myFixture.renameElementAtCaret(replacement)
        }
        myFixture.checkResult(source("positions", "first", "by"))
    }

    fun testValueBindingsAndNestedDelimiters() {
        myFixture.addFileToProject("library.hgl", "module library\nexport const b: i64 = 1\nexport const imported: i64 = 2")
        val file = configure("""
            module sample
            use library as a
            use library::{imported}
            fn read<const n: i64>(xs: list<i64>, b: i64) {
                for a in xs { let subset = xs[a::b] }
                let element = xs[a::b]
                let a = xs[a::b]
                let parts = (xs[a::b], xs[n::b], xs[later::b], xs[imported::b])
                let nested = (xs[(a::b)], xs[[a::b]], xs[{a::b,}], xs[f(a::b)])
                let other = (xs[(a)::b], xs[p.a::b], xs[a::-1], xs[a: :b], xs[a::f<i64>()])
            }
            const later: i64 = 1
        """)
        myFixture.checkHighlighting()
        val slices = PsiTreeUtil.findChildrenOfType(file, HglSliceTail::class.java)
        assertEquals(listOf("xs[a::b]", "xs[a::b]", "xs[n::b]", "xs[later::b]", "xs[imported::b]",
            "xs[(a)::b]", "xs[p.a::b]", "xs[a::-1]", "xs[a: :b]", "xs[a::f<i64>()]"), slices.map { it.parent.text })
    }

    fun testOnlySliceAssignmentsRejectAtTheSeparator() {
        val file = configure("""
            module sample
            use library as a
            fn write(var xs: list<i64>, ys: list<i64>, b: i64) {
                xs[a::b] = 1
                xs[-1] += 1
                xs[ys[1:3][0]] = 1
                xs[1:3] = ys
                xs[:3] += ys
                let a = 1
                xs[a::b] = ys
                xs[::b][0] = 1
            }
        """)
        val errors = PsiTreeUtil.findChildrenOfType(file, PsiErrorElement::class.java)
        assertEquals(listOf(":3] =", ":3] +", "::b] =", "::b][0]").map { file.text.lastIndexOf(it) }, errors.map { it.textOffset })
    }

    fun testElementAndSliceTypes() {
        val file = configure("""
            module sample
            const last: i64 = -1
            fn read(s: str, data: bytes, w: rolling_window<i64, 3>, xs: list<str, 3>, row: tuple<i64, str, bytes>, p: ...f64) {
                let values = (s[0], s[:], data[-1], data[1:], w[-1], w[:2], xs[::2], row[last], row[-2 + 1],
                              row[::-1], row[0:3:2], row[99:], row[::0], p[-1], p[1:])
            }
        """)
        myFixture.checkHighlighting()
        fun show(result: IndexType?): String = when (result) {
            is IndexType.Written -> result.type.text
            is IndexType.Pack -> "..." + result.element.text
            is IndexType.ListOf -> "list<${result.element.text}>"
            is IndexType.Tuple -> result.members.joinToString(prefix = "tuple<", postfix = ">") { show(it) }
            IndexType.Text -> "str"
            IndexType.Octet -> "i64"
            null -> "?"
        }
        assertEquals(listOf("str", "str", "i64", "bytes", "i64", "list<i64>", "list<str>", "bytes", "bytes",
            "tuple<bytes, str, i64>", "tuple<i64, bytes>", "tuple<>", "?", "f64", "...f64"),
            PsiTreeUtil.findChildrenOfType(file, HglIndexExpr::class.java).map { show(it.indexType()) })
    }

    fun testFieldNavigationThroughSlices() {
        val file = configure("""
            module sample
            struct Entry { price: f64 }
            fn read(row: tuple<i64, Entry>, w: rolling_window<Entry, 3>, entries: ...Entry) {
                let prices = (row[::-1][0].price, w[1:][-1].price, entries[-1].price, entries[1:].price)
            }
        """)
        myFixture.checkHighlighting()
        val field = PsiTreeUtil.findChildOfType(file, HglStructMember::class.java)!!
        assertEquals(3, myFixture.findUsages(field).size)
    }

    fun testPinnedExamplesHighlightCleanly() {
        val wanted = setOf("module examples.elements", "module examples.composition_elements",
            "module examples.slices", "module examples.composition_slices", "impl const fn slice{closed: ClosedEnds = .begin}(")
        val examples = File("src/test/testData/parser/spec").listFiles()!!.filter { it.extension == "hgl" }
            .map { it.readText() }.filter { it.substringBefore('\n') in wanted }
        assertEquals(wanted.size, examples.size)
        for (source in examples) {
            configure(source)
            myFixture.checkHighlighting()
        }
    }
}
