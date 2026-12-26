package io.github.hhenson.hgl

import com.intellij.psi.PsiErrorElement
import com.intellij.psi.util.PsiTreeUtil
import io.github.hhenson.hgl.psi.HglAppliedConstructorExpr
import io.github.hhenson.hgl.psi.HglGenericParameter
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

    fun testInferredSizeShadowsAnAliasOnlyInItsDeclaration() {
        myFixture.addFileToProject("library.hgl", "module library\nexport const by: i64 = 2")
        fun source(size: String) = """
            module sample
            use library as N
            fn element(xs: list<i64>) => xs[N::by]
            fn take<$size>(xs: list<i64, $size>, by: i64) => xs[$size::by]
        """.trimIndent()
        val file = configure(source("N"))
        myFixture.checkHighlighting()
        assertInstanceOf(file.findReferenceAt(file.text.indexOf("N::by"))!!.resolve(), HglUseAlias::class.java)
        val start = file.text.lastIndexOf("N::by")
        val size = file.findReferenceAt(start)!!.resolve()!!
        assertInstanceOf(size, HglGenericParameter::class.java)
        assertInstanceOf(file.findReferenceAt(start + 3)!!.resolve(), HglParameter::class.java)
        assertEquals(2, myFixture.findUsages(size).size)
        myFixture.renameElement(size, "count")
        myFixture.checkResult(source("count"))
    }

    fun testOnlySignatureValueUsesMakeABareGenericASliceBound() {
        val file = configure("""
            module sample
            fn defaulted<N>(xs: list<i64>, by: i64 = N) => xs[N::by]
            fn size<N>(xs: rolling_window<i64, N + 1>, by: i64) => xs[N::by]
            fn constrained<N>(xs: list<i64>, by: i64) requires N != 0 => xs[N::by]
            fn typed<T>(xs: list<T>, by: i64) => xs[T::by]
            fn pack<...Ts>(xs: tuple<...Ts>, by: i64) => xs[Ts::by]
        """)
        myFixture.checkHighlighting()
        val slices = PsiTreeUtil.findChildrenOfType(file, HglSliceTail::class.java)
        assertEquals(List(3) { "xs[N::by]" }, slices.map { it.parent.text })
    }

    fun testInferredSliceBoundsFromSetsAndForwardedArguments() {
        myFixture.addFileToProject("library.hgl", """
            module library
            export const by: i64 = 2
            export struct Price { amount: f64 }
            export struct Count<K> { entries: list<i64, K> }
        """.trimIndent())
        val file = configure("""
            module sample
            use library as N
            struct Sized<const K: i64> { v: list<i64, K> }
            struct Box<T> { item: T }
            fn alias(xs: list<i64>) => xs[N::by]
            fn take<N>(xs: list<i64>, by: i64) requires N in {1, 2} => xs[N::by]
            fn sized<N>(xs: list<i64>, by: i64, s: Sized<N>) => xs[N::by]
            fn constrained<K>(xs: list<i64>, by: i64) requires K in {1, N::by} => xs[K::by]
            fn with_const<K, const M: i64>(xs: list<i64>, by: i64) requires K in {1, N::by, M} => xs[K::by]
            fn default_generic<K, const M: i64 = K>(xs: list<i64>, by: i64) => xs[K::by]
            fn default_input<K>(xs: list<i64>, by: i64 = K) => xs[K::by]
            fn unused<U, const M: i64 = 1>(xs: list<i64>, by: i64) => xs[U::by]
            fn type_set<T>(xs: list<i64>, by: i64) requires T in {i64, N::Price} => xs[T::by]
            fn imported<K>(xs: list<i64>, by: i64, s: N::Count<K>) => xs[K::by]
            fn types<T>(xs: list<i64>, by: i64) requires T in {i64, f64} => xs[T::by]
            fn boxed<T>(xs: list<i64>, by: i64, s: Box<T>) => xs[T::by]
        """)
        myFixture.checkHighlighting()
        assertInstanceOf(file.findReferenceAt(file.text.indexOf("N::by"))!!.resolve(), HglUseAlias::class.java)
        val tails = PsiTreeUtil.findChildrenOfType(file, HglSliceTail::class.java)
        assertEquals(List(2) { "xs[N::by]" } + List(5) { "xs[K::by]" }, tails.map { it.parent.text })
        for (tail in tails) {
            val parameter = file.findReferenceAt(tail.textOffset - 1)!!.resolve()!!
            assertInstanceOf(parameter, HglGenericParameter::class.java)
            assertInstanceOf(file.findReferenceAt(tail.textOffset + 2)!!.resolve(), HglParameter::class.java)
            assertEquals(2, myFixture.findUsages(parameter).size)
        }
    }

    fun testInferredSliceAssignmentsRejectAtTheDoubleColon() {
        myFixture.addFileToProject("library.hgl", "module library\nexport const by: i64 = 2")
        val file = configure("""
            module sample
            use library as N
            struct Sized<const K: i64> { v: list<i64, K> }
            fn take<N>(var xs: list<i64>, by: i64) requires N in {1, 2} { xs[N::by] = xs }
            fn sized<N>(var xs: list<i64>, by: i64, s: Sized<N>) { xs[N::by] = xs }
            fn constrained<K>(var xs: list<i64>, by: i64) requires K in {1, N::by} { xs[K::by] = xs }
            fn with_const<K, const M: i64>(var xs: list<i64>, by: i64) requires K in {1, N::by, M} { xs[K::by] = xs }
            fn default_generic<K, const M: i64 = K>(var xs: list<i64>, by: i64) { xs[K::by] = xs }
            fn default_input<K>(var xs: list<i64>, by: i64 = K) { xs[K::by] = xs }
        """)
        val errors = PsiTreeUtil.findChildrenOfType(file, PsiErrorElement::class.java)
        val assignments = Regex("::by] = xs").findAll(file.text).map { it.range.first }.toList()
        assertEquals(6, assignments.size)
        assertEquals(assignments, errors.map { it.textOffset })
    }

    fun testGenericArgumentWithASliceKeepsTheCompleteCall() {
        for (bound in listOf("2", "if true { 2 } else { 1 }", "if [1, 2][0] > 0 { 2 } else { 1 }")) {
            val call = """pick<"abc"[:$bound]>(v: 1)"""
            val file = configure("""
                module sample
                const fn pick<const K: str>(v: i64) -> i64 => v
                const fn sample() -> i64 => $call
            """)
            assertEquals(call, PsiTreeUtil.findChildOfType(file, HglAppliedConstructorExpr::class.java)?.text)
            assertEmpty(PsiTreeUtil.findChildrenOfType(file, PsiErrorElement::class.java))
            myFixture.checkHighlighting()
        }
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
                xs[:][0]
                    .price += 1
                xs[ys[:][0]
                    .price] = 1
            }
            fn set_size<N>(var xs: list<i64, N>, by: i64) {
                xs[N::by] = xs
            }
        """)
        val errors = PsiTreeUtil.findChildrenOfType(file, PsiErrorElement::class.java)
        val separators = listOf(":3] =", ":3] +", "::b] = ys", "::b][0]", ":][0]\n        .price +", "::by]")
        assertEquals(separators.map { file.text.indexOf(it) }, errors.map { it.textOffset })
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

    fun testFieldNavigationThroughResultsAndDeclaredRows() {
        val file = configure("""
            module sample
            struct Entry {
                price: f64
                value: i64
                error: str
            }
            struct Book { entries: list<Entry> }
            native fn fetch() -> list<Entry>
            fn read(book: Book, r: result<list<Entry>, error>, xs: list<result<Entry, error>>,
                    wrapped: list<atomic<result<Entry, error>>>) {
                let prices = (r[-1].price, r[1:][0].price, book.entries[:][0].price, fetch()[-1].price,
                              xs[-1].price, xs[:][0].price, wrapped[0].price, wrapped[:][0].price)
                let own = (xs[0].value, xs[0].error, xs[:][0].value, xs[:][0].error,
                           wrapped[0].value, wrapped[0].error, wrapped[:][0].value, wrapped[:][0].error)
            }
        """)
        myFixture.checkHighlighting()
        val price = PsiTreeUtil.findChildrenOfType(file, HglStructMember::class.java).single { it.name == "price" }
        assertEquals(8, myFixture.findUsages(price).size)
        for (name in listOf("value", "error")) {
            val member = PsiTreeUtil.findChildrenOfType(file, HglStructMember::class.java).single { it.name == name }
            assertEmpty(myFixture.findUsages(member))
        }
    }

    fun testNullConstantAndLeastStepSelectTupleFields() {
        val file = configure("""
            module sample
            struct Entry { price: f64 }
            const lo: i64? = null
            fn read(left: tuple<Entry, i64>, right: tuple<i64, Entry>, unknown: i64?) {
                let prices = (left[lo:][0].price, left[:lo][0].price, right[::-9223372036854775808][0].price,
                              left[unknown:][0].price)
            }
        """)
        myFixture.checkHighlighting()
        val price = PsiTreeUtil.findChildOfType(file, HglStructMember::class.java)!!
        assertEquals(3, myFixture.findUsages(price).size)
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
