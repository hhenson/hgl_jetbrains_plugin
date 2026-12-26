package io.github.hhenson.hgl

import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.Lookup
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.psi.util.PsiTreeUtil
import io.github.hhenson.hgl.psi.HglFile
import io.github.hhenson.hgl.psi.HglFunctionDecl

/** Completion of other modules' exports with a selective `use` (UNIT-2, UNIT-10, UNIT-12). */
class HglImportCompletionTest : HglEditorFixture() {
    private lateinit var calendar: HglFile

    override fun setUp() {
        super.setUp()
        calendar = myFixture.addFileToProject("cold/calendar.hgl", """
            module cold.calendar
            export struct Chime { hour: i64 }
            export fn chime_for(hour: i64) -> i64 => hour
            export operator chime_op<T>(value: T) -> i64
            fn chime_private() -> i64 => 1
            test {
                fn chime_helper() -> i64 => 1
            }
            test chime_test { assert true }
        """.trimIndent()) as HglFile
        myFixture.addFileToProject("cold/calendar_extra.hgl", """
            module cold.calendar part extra
            export const chime_limit: i64 = 3
            export operator chime_op(value: str) -> i64
        """.trimIndent())
        myFixture.addFileToProject("warm/bells.hgl", "module warm.bells\nexport fn chime_for(hour: f64) -> f64 => hour")
        myFixture.addFileToProject("core.hgl", "module core\nexport fn chime_core() -> i64 => 1")
        myFixture.addFileToProject("app.hgl", "application demo.app\nexport fn chime_app() -> i64 => 1")
    }

    override fun tearDown() {
        try {
            CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION = true
        } finally {
            super.tearDown()
        }
    }

    private fun complete(text: String): List<LookupElement> {
        // Keep a single match in the lookup so that the test chooses it.
        CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION = false
        myFixture.configureByText("sample.hgl", text)
        return checkNotNull(myFixture.completeBasic()) { myFixture.editor.document.text }.toList()
    }

    /** An item as `name (module)`, or `name` for one already in scope. */
    private fun label(element: LookupElement): String {
        val tail = LookupElementPresentation.renderElement(element).tailText.orEmpty()
        val module = Regex(""" \(([\w.]+)\)$""").find(tail)?.groupValues?.get(1)
        return element.lookupString + (module?.let { " ($it)" } ?: "")
    }

    private fun items(text: String): List<String> = complete(text).map(::label).filter { it.startsWith("chime") }.sorted()

    private fun choose(text: String, item: String): String {
        val element = complete(text).single { label(it) == item }
        myFixture.lookup.currentItem = element
        myFixture.finishLookup(Lookup.NORMAL_SELECT_CHAR)
        return myFixture.editor.document.text
    }

    private val all = listOf(
        "chime_core", "chime_for (cold.calendar)", "chime_for (warm.bells)", "chime_limit (cold.calendar)", "chime_op (cold.calendar)",
    )

    fun testSliceStepsOfferExpressionAndImportCompletion() {
        for (start in listOf("::", "a::", "a: :")) {
            val source = "module sample\nfn read(xs: list<i64>, a: i64) => xs[$start"
            assertEquals(all, items(source + "chime<caret>]"))
            assertContainsElements(complete(source + "<caret>]").map { it.lookupString }, "if", "true")
        }
    }

    fun testAddsAUseAfterTheHeader() {
        assertEquals(
            "module sample\n\nuse cold.calendar::{chime_limit}\n\nconst fn f() -> i64 => chime_limit",
            choose("module sample\n\nconst fn f() -> i64 => chime<caret>", "chime_limit (cold.calendar)"),
        )
        assertEquals(
            "module sample\n\nuse cold.calendar::{chime_limit}\n\nconst fn f() -> i64 => chime_limit",
            choose("module sample\nconst fn f() -> i64 => chime<caret>", "chime_limit (cold.calendar)"),
        )
        assertEquals(
            "module sample // header\n\nuse cold.calendar::{Chime}\n\nfn f(c: Chime) -> i64 => 1",
            choose("module sample // header\n\nfn f(c: Chi<caret>) -> i64 => 1", "Chime (cold.calendar)"),
        )
    }

    fun testAddsAUseAfterTheLastOne() {
        assertEquals(
            "module sample\nuse warm.bells as bells\nuse cold.calendar as cal\nuse cold.calendar::{chime_limit}\n\n" +
                "const fn f() -> i64 => chime_limit",
            choose(
                "module sample\nuse warm.bells as bells\nuse cold.calendar as cal\n\nconst fn f() -> i64 => chime<caret>",
                "chime_limit (cold.calendar)",
            ),
        )
    }

    fun testExtendsAnExistingSelectiveUse() {
        assertEquals(
            "module sample\nuse cold.calendar::{Chime, chime_limit}\n\nconst fn f() -> i64 => chime_limit",
            choose("module sample\nuse cold.calendar::{Chime}\n\nconst fn f() -> i64 => chime<caret>", "chime_limit (cold.calendar)"),
        )
        assertEquals(
            "module sample\nuse cold.calendar::{\n    Chime, chime_limit,\n}\n\nconst fn f() -> i64 => chime_limit",
            choose(
                "module sample\nuse cold.calendar::{\n    Chime,\n}\n\nconst fn f() -> i64 => chime<caret>",
                "chime_limit (cold.calendar)",
            ),
        )
    }

    fun testOffersEveryPartOfAModuleOnce() {
        // `chime_op` has overloads in both parts of `cold.calendar`.
        assertEquals(all, items("module sample\n\nconst fn f() -> i64 => chime<caret>"))
        assertEquals(
            "module sample\n\nuse cold.calendar::{chime_op}\n\nconst fn f() -> i64 => chime_op",
            choose("module sample\n\nconst fn f() -> i64 => chime<caret>", "chime_op (cold.calendar)"),
        )
    }

    fun testAnEmptyPrefixListsExportsOnTheSecondInvocation() {
        myFixture.configureByText("sample.hgl", "module sample\n\nconst fn f() -> i64 => <caret>")
        myFixture.completeBasic()
        assertDoesntContain(myFixture.lookupElementStrings.orEmpty(), "chime_for", "chime_limit")
        assertContainsElements(myFixture.lookupElementStrings.orEmpty(), "chime_core")
        myFixture.complete(CompletionType.BASIC, 2)
        assertContainsElements(myFixture.lookupElementStrings.orEmpty(), "chime_for", "chime_limit")
    }

    fun testCompletesInAnApplication() {
        val text = "application demo.other\n\neval run_it(chime<caret>)"
        assertEquals(all, items(text))
        assertEquals(
            "application demo.other\n\nuse warm.bells::{chime_for}\n\neval run_it(chime_for)",
            choose(text, "chime_for (warm.bells)"),
        )
    }

    fun testTwoModulesExportingOneNameAreTwoItems() {
        assertEquals(
            "module sample\n\nuse warm.bells::{chime_for}\n\nconst fn f() -> f64 => chime_for(1.0)",
            choose("module sample\n\nconst fn f() -> f64 => chime<caret>(1.0)", "chime_for (warm.bells)"),
        )
        assertEquals(
            "module sample\n\nuse cold.calendar::{chime_for}\n\nconst fn f() -> f64 => chime_for(1.0)",
            choose("module sample\n\nconst fn f() -> f64 => chime<caret>(1.0)", "chime_for (cold.calendar)"),
        )
    }

    fun testExcludesNamesThatWouldBeHiddenOrAmbiguous() {
        // Already imported: the other module's `chime_for` would be ambiguous.
        assertEquals(
            listOf("chime_core", "chime_for", "chime_limit (cold.calendar)", "chime_op (cold.calendar)"),
            items("module sample\nuse warm.bells::{chime_for}\n\nconst fn f() -> i64 => chime<caret>"),
        )
        // A nearer parameter, local or module declaration hides an import.
        assertEquals(
            listOf("chime_core", "chime_for (cold.calendar)", "chime_for (warm.bells)", "chime_limit", "chime_op (cold.calendar)"),
            items("module sample\n\nconst fn f(chime_limit: i64) -> i64 => chime<caret>"),
        )
        assertEquals(
            listOf("chime_core", "chime_for (cold.calendar)", "chime_for (warm.bells)", "chime_limit (cold.calendar)", "chime_op"),
            items("module sample\n\nconst fn f() -> i64 {\n    let chime_op = 1\n    return chime<caret>\n}"),
        )
        assertEquals(
            listOf("chime_core", "chime_for", "chime_limit (cold.calendar)", "chime_op (cold.calendar)"),
            items("module sample\n\nexport fn chime_for() -> i64 => 1\nconst fn f() -> i64 => chime<caret>"),
        )
        // A test-scope helper of the module takes the name outside tests too.
        assertEquals(
            listOf("chime_core", "chime_limit (cold.calendar)", "chime_op (cold.calendar)"),
            items("module sample\n\ntest {\n    fn chime_for() -> i64 => 1\n}\nconst fn f() -> i64 => chime<caret>"),
        )
    }

    fun testExcludesPrivateTestOnlyPreludeAndOwnModuleNames() {
        // The module's own declarations are visible already; core's are visible without a `use`.
        assertEquals(
            listOf("chime_core", "chime_for", "chime_limit", "chime_op", "chime_private"),
            items("module cold.calendar part other\n\nconst fn f() -> i64 => chime<caret>"),
        )
        val elsewhere = items("module sample\n\nconst fn f() -> i64 => chime<caret>")
        for (hidden in listOf("chime_private", "chime_helper", "chime_test", "chime_app", "chime_core (core)")) {
            assertFalse(hidden, elsewhere.any { it == hidden || it.startsWith("$hidden ") })
        }
    }

    fun testRenamedExportShowsAtOnce() {
        val text = "module sample\n\nconst fn f() -> i64 => chime<caret>"
        assertEquals(all, items(text))
        val chime = PsiTreeUtil.findChildrenOfType(calendar, HglFunctionDecl::class.java).single { it.name == "chime_for" }
        WriteCommandAction.runWriteCommandAction(project) { chime.setName("chime_at") }
        assertEquals((all - "chime_for (cold.calendar)" + "chime_at (cold.calendar)").sorted(), items(text))
    }

    fun testOneUndoRemovesTheNameAndTheUse() {
        val text = "module sample\n\nconst fn f() -> i64 => chime<caret>"
        choose(text, "chime_limit (cold.calendar)")
        val editor = TextEditorProvider.getInstance().getTextEditor(myFixture.editor) as TextEditor
        UndoManager.getInstance(project).undo(editor)
        assertEquals(text.replace("<caret>", ""), myFixture.editor.document.text)
    }
}
