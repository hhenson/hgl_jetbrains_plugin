package io.github.hhenson.hgl

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.util.PsiTreeUtil
import io.github.hhenson.hgl.highlighting.HglColors
import io.github.hhenson.hgl.psi.HglFunctionDecl
import io.github.hhenson.hgl.psi.HglGenericParameter
import io.github.hhenson.hgl.psi.HglLocalDecl
import io.github.hhenson.hgl.psi.HglParameter
import io.github.hhenson.hgl.psi.HglQualifiedName
import io.github.hhenson.hgl.psi.HglSliceTail
import io.github.hhenson.hgl.psi.HglStructDecl
import io.github.hhenson.hgl.reference.HglGenericKind
import io.github.hhenson.hgl.reference.kind

class HglDescriptorTypeTest : HglEditorFixture() {
    fun testDescriptorAnnotationsAndOrdinaryValueAndMemberNames() {
        val source = """
            module descriptors
            enum Kind { Type }
            struct Row { Type: Kind }
            const fn inspect() -> Type {
                let Type = Row(Type: Kind.Type)
                let field = Type.Type
                let t: Type = type(42)
                let ts: list<Type?> = [t]
                return type(type(t))
            }
        """.trimIndent()
        myFixture.configureByText("descriptors.hgl", source)
        val colours = myFixture.doHighlighting(HighlightSeverity.INFORMATION)
        fun keyAt(start: Int) = colours.filter { it.startOffset == start && it.endOffset == start + 4 }
            .map { it.forcedTextAttributesKey }
        for ((context, offset) in listOf("-> Type" to 3, "t: Type" to 3, "list<Type" to 5)) {
            val start = source.indexOf(context) + offset
            assertContainsElements(keyAt(start), HglColors.CONTEXTUAL_KEYWORD)
            assertNull(myFixture.file.findReferenceAt(start)?.resolve())
        }
        val field = source.indexOf("Type.Type")
        assertTrue(myFixture.file.findReferenceAt(field)?.resolve() is HglLocalDecl)
        assertContainsElements(keyAt(field), HglColors.LOCAL_VARIABLE)
        assertContainsElements(keyAt(field + 5), HglColors.FIELD)
        assertContainsElements(keyAt(source.indexOf("Row(Type:") + 4), HglColors.NAMED_ARGUMENT)
    }

    fun testGenericTypeValueAndCallSuppliedSlots() {
        myFixture.addFileToProject("lib.hgl", """
            module lib
            export struct Box<T> { item: T }
            export struct Wrapped<T> { box: Box<T> }
            export const fn limit<N>() -> bool requires N != 0 => true
            export const fn sized<N>(items: list<i64, N>) -> i64 => 1
            export const fn flags<const N: i64>() -> i64 => N
            export const fn choose<X>() -> i64 => 1
            export const fn typed<X>() -> bool requires X in {i64, f64} => true
        """.trimIndent())
        val source = """
            module client
            use lib as l
            const fn check(Type: i64) -> i64 {
                let box: l::Box<Type> = l::Box<Type>(type(42))
                let wrapped: l::Wrapped<Type> = l::Wrapped(box)
                let a = l::flags<Type>()
                let b = l::sized<Type>([1])
                let c = l::choose<Type>()
                let d = l::typed<Type>()
                return c
            }
            const fn other() -> i64 => l::choose<Type>()
            const fn missing() -> i64 => l::flags<Type>()
            const fn missingLimit() -> bool => l::limit<Type>()
        """.trimIndent()
        myFixture.configureByText("client.hgl", source)
        val colours = myFixture.doHighlighting(HighlightSeverity.INFORMATION)
        val names = PsiTreeUtil.findChildrenOfType(myFixture.file, HglQualifiedName::class.java)
            .filter { it.text == "Type" }.sortedBy { it.textOffset }
        val expected = listOf(
            "descriptor", "descriptor", "descriptor", "parameter", "parameter", "parameter",
            "descriptor", "descriptor", "unresolved", "unresolved"
        )
        assertEquals(expected.size, names.size)
        for ((name, role) in names.zip(expected)) {
            val reference = name.reference as PsiPolyVariantReference
            val target = reference.multiResolve(false).singleOrNull()?.element
            val keyword = colours.any { it.startOffset == name.textOffset && it.endOffset == name.textRange.endOffset &&
                it.forcedTextAttributesKey == HglColors.CONTEXTUAL_KEYWORD }
            assertEquals("at offset ${name.textOffset}", role == "descriptor", keyword)
            if (role == "parameter") assertTrue(target is HglParameter) else assertNull(target)
        }
    }

    /** Parentheses do not change what a `requires` says of a parameter, and an entry of a type pack is a type (GEN-17). */
    fun testKindsFromGroupedAndIndexedOperands() {
        myFixture.addFileToProject("library.hgl", """
            module library
            export const by: i64 = 2
            export struct Price { amount: i64 }
        """.trimIndent())
        val kinds = mapOf(
            "X in {1, N::by}" to HglGenericKind.VALUE,
            "X in {1, N::by, M}" to HglGenericKind.VALUE,
            "X in {i64, N::Price}" to HglGenericKind.TYPE,
            "X == i64" to HglGenericKind.TYPE,
            "(X) == i64" to HglGenericKind.TYPE,
            "i64 == (X)" to HglGenericKind.TYPE,
            "X == Ps[0]" to HglGenericKind.TYPE,
            "Ps[0] == X" to HglGenericKind.TYPE,
            "X == Ps[\nM]" to HglGenericKind.TYPE,
            "X == sizes[0]" to HglGenericKind.VALUE,
            "X == sizes[\nM]" to HglGenericKind.VALUE,
            "sizes[M] == X" to HglGenericKind.VALUE,
            "sizes[\nX] == 1" to HglGenericKind.VALUE,
            "X[\nM] == 1" to HglGenericKind.VALUE,
            "X == (1)" to HglGenericKind.VALUE,
            "X + 1 == 2" to HglGenericKind.VALUE,
        )
        for ((constraint, kind) in kinds) {
            myFixture.configureByText("kinds.hgl", "module kinds\nuse library as N\nconst sizes: list<i64, 1> = [1]\n" +
                "const fn f<X, const M: i64, ...Ps>(args: ...{Ps}) -> bool requires $constraint => true\n")
            assertEmpty(PsiTreeUtil.findChildrenOfType(myFixture.file, PsiErrorElement::class.java))
            val function = PsiTreeUtil.findChildOfType(myFixture.file, HglFunctionDecl::class.java)!!
            val parameter = PsiTreeUtil.findChildrenOfType(function, HglGenericParameter::class.java).single { it.name == "X" }
            assertEquals(constraint, kind, parameter.kind(function))
        }
    }

    fun testSplitIndexDeterminesSliceBoundKind() {
        val file = myFixture.configureByText("bounds.hgl", """
            module bounds
            const TABLE: list<i64> = [1, 2]
            const i: i64 = 0
            struct Sized<const K: i64> { items: list<i64, K> }
            const fn take<N>(xs: list<i64>, by: i64) -> list<i64>
                requires N == TABLE[
                    i] => xs[N::by]
            const fn sized<N>(s: Sized<TABLE[N
                ]>, xs: list<i64>, by: i64) -> list<i64> => xs[N::by]
        """.trimIndent())
        assertEmpty(PsiTreeUtil.findChildrenOfType(file, PsiErrorElement::class.java))
        val functions = PsiTreeUtil.findChildrenOfType(file, HglFunctionDecl::class.java)
        assertEquals(2, functions.size)
        for (function in functions) {
            val parameter = function.genericParameters!!.genericParameterList.single()
            assertEquals(function.name, HglGenericKind.VALUE, parameter.kind(function))
            val tail = PsiTreeUtil.findChildrenOfType(function, HglSliceTail::class.java).single()
            assertEquals("::by", tail.text)
            assertSame(parameter, file.findReferenceAt(tail.textOffset - 1)!!.resolve())
            assertInstanceOf(file.findReferenceAt(tail.textOffset + 2)!!.resolve(), HglParameter::class.java)
        }
    }

    fun testGenericAndOrdinaryValueDefaultsDetermineKindInEitherOrder() {
        val file = myFixture.configureByText("defaults.hgl", """
            module defaults
            fn earlier<K, const M: i64 = K>() => M
            fn later<const M: i64 = K, K>() => M
            fn ordinary<K>(by: i64 = K) => by
            fn unused<K, const M: i64 = 1>() => M
        """.trimIndent())
        assertEmpty(PsiTreeUtil.findChildrenOfType(file, PsiErrorElement::class.java))
        val functions = PsiTreeUtil.findChildrenOfType(file, HglFunctionDecl::class.java)
        assertEquals(4, functions.size)
        for (function in functions) {
            val parameter = function.genericParameters!!.genericParameterList.single { it.name == "K" }
            val expected = if (function.name == "unused") HglGenericKind.CALL else HglGenericKind.VALUE
            assertEquals(function.name, expected, parameter.kind(function))
        }
    }

    fun testBranchingGenericKindLookupVisitsEachForwardingEdgeOnce() {
        val depth = 20
        val source = buildString {
            appendLine("module sample")
            appendLine("struct S0<N> { items: list<i64, N> }")
            for (i in 1..depth) {
                val child = "S${i - 1}<N>"
                appendLine("struct S$i<N> { left: $child\nright: $child }")
            }
            appendLine("fn take<N>(s: S$depth<N>, xs: list<i64>, by: i64) => xs[0]")
        }
        val file = myFixture.configureByText("sample.hgl", source)
        assertEmpty(PsiTreeUtil.findChildrenOfType(file, PsiErrorElement::class.java))
        val structs = PsiTreeUtil.findChildrenOfType(file, HglStructDecl::class.java).associateBy { it.name }
        val function = PsiTreeUtil.findChildOfType(file, HglFunctionDecl::class.java)!!
        val parameter = function.genericParameters!!.genericParameterList.single()
        val counts = mutableMapOf<String, Int>()
        val kind = parameter.kind(function) { name ->
            val count = counts.getOrDefault(name.text, 0) + 1
            assertTrue("Repeated lookup of ${name.text}", count <= 2)
            counts[name.text] = count
            listOf(structs.getValue(name.text))
        }
        assertEquals(HglGenericKind.VALUE, kind)
        assertEquals(1 + 2 * depth, counts.values.sum())

        val caller = myFixture.configureByText("sample.hgl", source.replace("xs[0]", "xs[N::by]"))
        assertNotNull(PsiTreeUtil.findChildOfType(caller, HglSliceTail::class.java))
    }

    fun testCyclicForwardingStillUsesIndependentKindEvidence() {
        val file = myFixture.configureByText("cycle.hgl", """
            module cycle
            struct Recursive<N> {
                child: Recursive<N>
                items: list<i64, N>
            }
            struct Unknown<N> { child: Unknown<N> }
            fn take<N>(s: Recursive<N>, xs: list<i64>, by: i64) => xs[N::by]
            fn other<K>(s: Unknown<K>, xs: list<i64>, by: i64) => xs[K::by]
        """.trimIndent())
        assertEmpty(PsiTreeUtil.findChildrenOfType(file, PsiErrorElement::class.java))
        val slices = PsiTreeUtil.findChildrenOfType(file, HglSliceTail::class.java)
        assertEquals(listOf("xs[N::by]"), slices.map { it.parent.text })
    }

    fun testGenericDescriptorCompletionInExpressionBody() {
        fun suggestions(call: String): List<String> {
            myFixture.configureByText("completion.hgl", """
                module completion
                const fn pick<T>(x: T) -> T => x
                const fn count<const N: i64>() -> i64 => N
                const fn sample() -> Type => $call
            """.trimIndent())
            myFixture.completeBasic()
            return myFixture.lookupElementStrings.orEmpty()
        }
        assertContainsElements(suggestions("pick<<caret>>(type(1))"), "Type")
        assertDoesntContain(suggestions("count<<caret>>()"), "Type")
    }
}
