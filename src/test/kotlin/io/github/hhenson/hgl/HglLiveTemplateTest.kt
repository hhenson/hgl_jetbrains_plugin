package io.github.hhenson.hgl

import com.intellij.codeInsight.template.TemplateActionContext
import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.codeInsight.template.impl.TemplateSettings
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.psi.util.PsiTreeUtil

/** The declaration templates and the places that offer them. */
class HglLiveTemplateTest : HglEditorFixture() {

    private val expansions = mapOf(
        "fn" to "fn name(value: i64) -> i64 {\n    return value\n}",
        "cfn" to "const fn name(value: i64) -> i64 {\n    return value\n}",
        "struct" to "struct Name {\n    value: i64\n}",
        "operator" to "operator name<T>(value: T) -> T\n\nimpl const fn name(value: i64) -> i64 => value",
        "test" to "test name {\n    assert true\n}",
    )
    private val topLevel = expansions.keys
    private val testContext = topLevel - "operator"
    private val namedTest = topLevel - "test"

    fun testEveryTemplateHasAnExpansion() {
        assertEquals(topLevel, TemplateSettings.getInstance().templates.filter { it.groupName == "HGL" }.map { it.key }.toSet())
    }

    fun testExpandAtTopLevel() {
        for (key in topLevel) checkExpansion(key, "module m\n\n", "\n", "")
        for (key in topLevel) checkExpansion(key, "application a\nuse m::{f}\n\n", "\n\neval f()\n", "")
    }

    fun testExpandInATestContext() {
        for (key in testContext) checkExpansion(key, "module m\n\ntest {\n    ", "\n}\n", "    ")
    }

    fun testExpandInANamedTest() {
        for (key in namedTest) checkExpansion(key, "module m\n\ntest t {\n    ", "\n    assert true\n}\n", "    ")
    }

    /** The inserted text takes the layout of its place, whatever the abbreviation's indent. */
    fun testExpansionTakesTheIndentOfItsPlace() {
        for (key in topLevel) {
            expand(key, "module m\n\n  ", "\n")
            myFixture.checkResult("module m\n\n${expansions[key]}\n")
        }
    }

    /** The second place of a name and a type follows the first. */
    fun testEditedValuesCarryThrough() {
        TemplateManagerImpl.setTemplateTesting(testRootDisposable)
        myFixture.configureByText("a.hgl", "module m\n\noperator<caret>\n")
        myFixture.type("\tscaled\tprice\t\tf64\t\t")
        TemplateManagerImpl.getTemplateState(myFixture.editor)!!.gotoEnd(false)
        myFixture.checkResult(
            "module m\n\noperator scaled<T>(price: T) -> T\n\nimpl const fn scaled(price: f64) -> f64 => price<caret>\n",
        )
    }

    fun testOfferedWhereADeclarationMayStart() {
        assertOffered(topLevel, "<caret>")
        assertOffered(topLevel, "module m\n\n<caret>")
        assertOffered(topLevel, "module m\nuse a::{b}\n<caret>\nfn f() -> i64 => 1\n")
        assertOffered(topLevel, "module m\n\nfn f() -> i64 {\n    return 1\n}\n<caret>\n")
        assertOffered(topLevel, "module m\n\n@suppress_warning(\"w\")\nfn f() -> i64 => 1\n\n<caret>\n")
        assertOffered(topLevel, "module m\n\n/** Doc. */\n<caret>\n")
        assertOffered(topLevel, "module m\n\n/* a\nb */ <caret> # note\n")
        assertOffered(testContext, "module m\n\ntest {\n    <caret>\n}\n")
        assertOffered(testContext, "module m\n\ntest {\n    fn f() -> i64 => 1\n\n    <caret>\n}\n")
        assertOffered(namedTest, "module m\n\ntest t {\n    <caret>\n}\n")
        assertOffered(namedTest, "module m\n\ntest t {\n    # note\n    const n: i64 = 1\n    <caret>\n    assert true\n}\n")
        assertOffered(namedTest, "module m\n\ntest {\n    test t {\n        <caret>\n    }\n}\n")
        assertOffered(namedTest, "module m\n\nintegration_test t {\n    <caret>\n}\n")
    }

    fun testNotOfferedInCommentsAndStrings() {
        assertOffered(emptySet(), "module m\n\n# <caret>\n")
        assertOffered(emptySet(), "module m\n\n/*\n<caret>\n*/\n")
        assertOffered(emptySet(), "module m\n\n/**\n<caret>\n*/\nfn f() -> i64 => 1\n")
        assertOffered(emptySet(), "module m\n\nconst s: str = \"<caret>\"\n")
        assertOffered(emptySet(), "module m\n\nconst s: str = \"\"\"\n    <caret>\n    \"\"\"\n")
    }

    fun testNotOfferedInsideAnExpression() {
        assertOffered(emptySet(), "module m\n\nconst n: i64 = <caret>\n")
        assertOffered(emptySet(), "module m\n\nconst n: i64 =\n    <caret>\n")
        assertOffered(emptySet(), "module m\n\nconst n: i64 = \\\n<caret>\n")
        assertOffered(emptySet(), "module m\n\nfn f() -> i64 =>\n    <caret>\n")
        assertOffered(emptySet(), "module m\n\nconst n: i64 = g(\n    <caret>\n)\n")
        assertOffered(emptySet(), "module m\n\nconst n: list<i64> = [\n    1,\n    <caret>\n]\n")
        assertOffered(emptySet(), "module m\n\ntest t {\n    assert f(\n        <caret>\n    )\n}\n")
        assertOffered(emptySet(), "module m\n\ntest t {\n    <caret>\n        + 1\n}\n")
    }

    fun testNotOfferedElsewhere() {
        // Statements, members and unfinished headers.
        assertOffered(emptySet(), "module m\n\nfn f() -> i64 {\n    <caret>\n}\n")
        assertOffered(emptySet(), "module m\n\ntest t {\n    assert true\n    <caret>\n}\n")
        assertOffered(emptySet(), "module m\n\nstruct S {\n    <caret>\n}\n")
        assertOffered(emptySet(), "module m\n\nenum E {\n    <caret>\n}\n")
        assertOffered(emptySet(), "module m\n\nerrors {\n    <caret>\n}\n")
        assertOffered(emptySet(), "module m\n\nfn f(\n    <caret>\n) -> i64 => 1\n")
        assertOffered(emptySet(), "module m\n\ntest {\n    fn f(\n        <caret>\n    ) -> i64 => 1\n}\n")
        // A declaration already begun on this line or by its annotation.
        assertOffered(emptySet(), "module m\n\nexport <caret>\n")
        assertOffered(emptySet(), "module m\n\n<caret> fn f() -> i64 => 1\n")
        assertOffered(emptySet(), "module m\n\n@suppress_warning(\"w\")\n<caret>\n")
        // Outside the declarations of the file (UNIT-2, UNIT-14).
        assertOffered(emptySet(), "<caret>\nmodule m\n")
        assertOffered(emptySet(), "<caret>\napplication a\n")
        assertOffered(emptySet(), "module m\n<caret>\nuse a::{b}\n")
        assertOffered(emptySet(), "application a\nuse m::{f}\n\neval f()\n<caret>\n")
        assertOffered(emptySet(), "application a\n\ninject global_state\n<caret>\n")
    }

    fun testOfferedOnlyInHglFiles() {
        assertOffered(emptySet(), "<caret>", "a.txt")
        assertOffered(emptySet(), "module m\n\n<caret>\n", "a.hgl.source")
    }

    private fun checkExpansion(key: String, before: String, after: String, indent: String) {
        expand(key, before, after)
        val body = expansions.getValue(key).lines().joinToString("\n") { if (it.isEmpty()) it else indent + it }
        val expected = before + body.removePrefix(indent) + after
        myFixture.checkResult(expected)
        assertEmpty(PsiTreeUtil.findChildrenOfType(myFixture.file, PsiErrorElement::class.java).map { it.errorDescription })
        WriteCommandAction.runWriteCommandAction(project) {
            CodeStyleManager.getInstance(project).reformat(myFixture.file)
        }
        myFixture.checkResult(expected)
    }

    private fun expand(key: String, before: String, after: String) {
        TemplateManagerImpl.setTemplateTesting(testRootDisposable)
        myFixture.configureByText("a.hgl", "$before$key<caret>$after")
        myFixture.type('\t')
        val state = TemplateManagerImpl.getTemplateState(myFixture.editor)
        assertNotNull("$key did not start in:\n$before", state)
        state!!.gotoEnd(false)
    }

    /** Checks both an empty place and one where each abbreviation is already typed. */
    private fun assertOffered(expected: Set<String>, source: String, name: String = "a.hgl") {
        assertEquals("at the caret of:\n$source", expected, offered(source, name))
        for (key in expansions.keys) {
            assertEquals("$key typed in:\n$source", key in expected, key in offered(source.replace("<caret>", "$key<caret>"), name))
        }
    }

    private fun offered(source: String, name: String): Set<String> {
        myFixture.configureByText(name, source)
        val context = TemplateActionContext.expanding(myFixture.file, myFixture.editor)
        return TemplateManagerImpl.listApplicableTemplateWithInsertingDummyIdentifier(context)
            .filter { it.groupName == "HGL" }.map { it.key }.toSet()
    }
}
