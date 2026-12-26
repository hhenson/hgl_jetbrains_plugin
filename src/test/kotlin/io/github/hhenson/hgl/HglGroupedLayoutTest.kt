package io.github.hhenson.hgl

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.ParsingTestCase
import io.github.hhenson.hgl.parser.HglParserDefinition
import io.github.hhenson.hgl.psi.HglArgument
import io.github.hhenson.hgl.psi.HglConstraintOption
import io.github.hhenson.hgl.psi.HglConstraintRequirement
import io.github.hhenson.hgl.psi.HglPack
import io.github.hhenson.hgl.psi.HglPackMember
import io.github.hhenson.hgl.psi.HglReferenceExpr
import io.github.hhenson.hgl.psi.HglTypes

/** LEX-5 ignores line breaks inside these delimiters, including blank lines. */
class HglGroupedLayoutTest : ParsingTestCase("", "hgl", HglParserDefinition()) {
    override fun getTestDataPath(): String = "src/test/testData"

    private val gaps = listOf("", "\n    ", "\n\n    ")

    private inline fun <reified T : PsiElement> PsiElement.only() =
        PsiTreeUtil.findChildrenOfType(this, T::class.java).single()

    private fun accepted(declaration: String) = createPsiFile("layout.hgl", "module demo\n$declaration").also {
        val errors = PsiTreeUtil.findChildrenOfType(it, PsiErrorElement::class.java)
        assertTrue("$declaration\n${errors.joinToString { error -> error.errorDescription }}", errors.isEmpty())
    }

    private fun rejected(declaration: String) {
        val file = createPsiFile("layout.hgl", "module demo\n$declaration")
        assertNotNull(declaration, PsiTreeUtil.findChildOfType(file, PsiErrorElement::class.java))
    }

    fun testRequirementResultInEach() {
        for (gap in gaps) {
            val file = accepted("const fn tags<...Ps>(args: ...{Ps}) -> bool " +
                "requires each k in arg_keys(Ps) { leaf(Ps[k])$gap -> str } => true")
            assertEquals("str", file.only<HglConstraintRequirement>().type?.text)
        }
        rejected("const fn f<T>(x: T) -> bool requires leaf(T)\n\n-> str => true")
    }

    fun testRequirementOption() {
        for (gap in gaps) {
            val file = accepted("const fn near<T>(a: T, b: T) -> bool requires eq_{abs$gap: f64}(T, T) -> bool => true")
            val option = file.only<HglConstraintOption>()
            assertEquals("abs", option.memberName.text)
            assertEquals("f64", option.constraintOperand?.text)
        }
        rejected("const fn near<T>(a: T, b: T) -> bool requires eq_{abs\n: f64} (T, T) -> bool => true")
    }

    fun testNamedPack() {
        fun rest(pack: String) = "const fn rest<R, ...Ps, ...As, const skip: str>(" +
            "f: const fn(...{Ps}) -> R, args: ...{$pack}) -> str => skip"
        for (gap in gaps) {
            val file = accepted(rest("As$gap for$gap f$gap without$gap skip"))
            val pack = PsiTreeUtil.findChildrenOfType(file, HglPack::class.java).single { it.forKw != null }
            assertEquals(listOf("f", "skip"), pack.qualifiedNameList.map { it.text })
            assertNotNull(pack.node.findChildByType(HglTypes.WITHOUT_KW))
        }
        rejected(rest("As for f without"))
    }

    fun testIndexedPackTypeAndConstraintOperand() {
        for (gap in gaps) {
            val member = "Ps[${gap}arg$gap]"
            val type = accepted("fn slots<...Ps>(args: ...{Ps}) { let seen: dict<str, $member> = {:} }")
            val constraint = accepted("fn fits<...Ps>(args: ...{Ps}) requires each arg in arg_keys(Ps) { $member == str } {}")
            for (file in listOf(type, constraint)) {
                assertEquals(listOf("Ps", "arg"), file.only<HglPackMember>().qualifiedNameList.map { it.text })
            }
        }
        rejected("fn slots<...Ps>(args: ...{Ps}) { let seen: dict<str, Ps[]> = {:} }")
    }

    fun testNamedCallLabelAndValue() {
        for (gap in gaps) for (label in listOf("values", "valuez")) {
            val file = accepted("const fn measure_text(values: str) -> i64 => len($label$gap: values)")
            val named = checkNotNull(file.only<HglArgument>().namedArgument)
            assertEquals(label, named.memberName.text)
            assertEquals(label, named.reference?.rangeInElement?.substring(named.text))
            assertEquals("values", named.only<HglReferenceExpr>().text)
        }
    }
}
