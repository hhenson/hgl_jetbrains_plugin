package io.github.hhenson.hgl

import com.intellij.navigation.ChooseByNameContributor
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.vfs.VirtualFileFilter
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.util.indexing.FindSymbolParameters
import io.github.hhenson.hgl.reference.HglGoToSymbolContributor

class HglGoToSymbolTest : HglEditorFixture() {
    // The registered extension alone: the IDE's own contributors reject a test-mode query of all of them.
    private val contributor: HglGoToSymbolContributor
        get() = ChooseByNameContributor.SYMBOL_EP_NAME.extensionList.filterIsInstance<HglGoToSymbolContributor>().single()

    private fun names(): List<String> = buildList {
        contributor.processNames({ add(it) }, GlobalSearchScope.projectScope(project), null)
    }

    /** What Navigate | Symbol offers for exactly `name`, from the HGL declarations. */
    private fun symbols(name: String): List<NavigationItem> = buildList {
        val parameters = FindSymbolParameters.wrap(name, GlobalSearchScope.projectScope(project))
        contributor.processElementsWithName(name, { add(it) }, parameters)
    }

    private fun entries(name: String): List<String> = symbols(name).map {
        val presentation = it.presentation!!
        "${presentation.presentableText} | ${presentation.locationString}"
    }.sorted()

    fun testEveryModuleLevelKindIsFoundAndNavigatesToItsName() {
        val source = """
            module kinds
            export fn exported(a: i64) -> i64 => a
            fn plain(a: i64) -> i64 => a
            const fn folded(a: i64) -> i64 => a
            impl fn candidate(a: i64) -> i64 => a
            export native fn foreign(a: i64) -> i64
            export operator combine(a: i64, b: i64) -> i64
            export struct Row { field: i64 }
            abstract struct Base { shared: i64 }
            enum Side { buy, sell }
            export const limit: i64 = 10
        """.trimIndent()
        val file = myFixture.addFileToProject("kinds.hgl", source).virtualFile
        for (name in listOf("exported", "plain", "folded", "candidate", "foreign", "combine", "Row", "Base", "Side", "limit")) {
            val item = symbols(name).single()
            assertTrue(name, item.canNavigate())
            item.navigate(true)
            val editor = FileEditorManager.getInstance(project).selectedTextEditor!!
            assertEquals(name, file, editor.virtualFile)
            assertEquals(name, Regex("\\b$name\\b").find(source)!!.range.first, editor.caretModel.offset)
        }
    }

    fun testOverloadsModulesAndPartsAreSeparateEntriesWithModuleAndSignature() {
        myFixture.addFileToProject("prices.hgl", """
            module market.prices
            export operator blend<T>(a: T, b: T) -> T
            impl fn blend(a: i64, b: i64) -> i64 => a
        """.trimIndent())
        myFixture.addFileToProject("prices_float.hgl", """
            module market.prices part floats
            impl fn blend(a: f64,
                          b: f64) -> f64 => a
        """.trimIndent())
        myFixture.addFileToProject("risk.hgl", """
            module risk
            fn blend{const weight: f64 = 0.5}(a: f64, b: f64) -> ref f64 => a
            struct Row<T> { value: T }
            const scale: f64 = 1.0
        """.trimIndent())
        myFixture.addFileToProject("main.hgl", """
            application tools.report
            const scale: i64 = 2
        """.trimIndent())

        assertEquals(listOf(
            "blend(a: f64, b: f64) -> f64 | market.prices",
            "blend(a: i64, b: i64) -> i64 | market.prices",
            "blend<T>(a: T, b: T) -> T | market.prices",
            "blend{const weight: f64 = 0.5}(a: f64, b: f64) -> ref f64 | risk",
        ), entries("blend"))
        assertEquals(listOf("scale: f64 | risk", "scale: i64 | application tools.report"), entries("scale"))
        assertEquals(listOf("Row<T> | risk"), entries("Row"))
    }

    fun testLocalNamesMembersImportsAndTestsAreNotListed() {
        myFixture.addFileToProject("library.hgl", "module library\nexport fn shared() -> i64 => 1")
        myFixture.addFileToProject("locals.hgl", """
            module locals
            use library::{shared}
            use library as lib
            struct Holder<GenericName> { fieldName: i64 }
            enum Choice { memberName }
            fn outer{const optionName: i64 = 1}(parameterName: i64) -> i64 {
                let localName: i64 = parameterName
                var variableName: i64 = localName
                state stateName: i64 = 0
                return variableName
            }
            test testName {
                fn namedTestHelper() -> i64 => 1
            }
            test {
                fn contextHelper() -> i64 => 1
            }
        """.trimIndent())

        val names = names()
        assertContainsElements(names, "Holder", "Choice", "outer", "shared")
        assertDoesntContain(names, "lib", "GenericName", "fieldName", "memberName", "optionName", "parameterName",
            "localName", "variableName", "stateName", "testName", "namedTestHelper", "contextHelper")
        // The import of `shared` is not a second entry.
        assertEquals(listOf("shared() -> i64 | library"), entries("shared"))
    }

    fun testResultsFollowRenamedAddedAndDeletedDeclarations() {
        val other = myFixture.addFileToProject("other.hgl", "module other\nfn departing() -> i64 => 1")
        myFixture.configureByText("edits.hgl", "module edits\nfn befo<caret>re() -> i64 => 1")
        assertEquals(1, symbols("before").size)

        myFixture.renameElementAtCaret("after")
        assertEmpty(symbols("before"))
        assertEquals(1, symbols("after").size)

        val document = myFixture.editor.document
        WriteCommandAction.runWriteCommandAction(project) {
            document.insertString(document.textLength, "\nconst added: i64 = 1")
        }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        assertEquals(listOf("added: i64 | edits"), entries("added"))

        WriteCommandAction.runWriteCommandAction(project) { document.setText("module edits\n") }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        assertEmpty(symbols("after"))
        assertEmpty(symbols("added"))

        assertEquals(1, symbols("departing").size)
        WriteCommandAction.runWriteCommandAction(project) { other.virtualFile.delete(this) }
        assertEmpty(symbols("departing"))
    }

    fun testLookupReadsOnlyTheFilesThatDeclareTheName() {
        // Written to the file system only, so no test code has parsed them.
        myFixture.tempDirFixture.createFile("wanted.hgl", "module wanted\nfn needle() -> i64 => 1")
        val unrelated = (1..3).map {
            myFixture.tempDirFixture.createFile("unrelated$it.hgl", "module unrelated$it\nfn hay$it() -> i64 => 1")
        }
        assertContainsElements(names(), "needle", "hay1")

        PsiManagerEx.getInstanceEx(project).setAssertOnFileLoadingFilter(
            VirtualFileFilter { it in unrelated }, testRootDisposable)
        assertEquals(listOf("needle() -> i64 | wanted"), entries("needle"))
    }
}
