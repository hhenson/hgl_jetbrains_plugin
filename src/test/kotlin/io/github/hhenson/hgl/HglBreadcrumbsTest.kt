package io.github.hhenson.hgl

import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.editor.impl.stickyLines.StickyLinesCollector
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.psi.NavigatablePsiElement
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.ui.breadcrumbs.BreadcrumbsProvider
import com.intellij.ui.components.breadcrumbs.Crumb
import com.intellij.xml.breadcrumbs.NavigatableCrumb
import io.github.hhenson.hgl.structure.HglBreadcrumbsProvider
import io.github.hhenson.hgl.structure.HglStructureViewElement
import java.util.concurrent.Callable

class HglBreadcrumbsTest : HglEditorFixture() {
    private val source = """
        module examples.crumbs
        use examples.other::{thing}

        export struct Quote {
            bid: f64
        }

        operator twice(value: i64) -> i64

        impl fn twice(value: i64) -> i64 {
            let doubled = value + value
            doubled
        }

        test {
            fn fixture(v: f64) -> f64 => v
            test fixture_ticks {
                fn local_helper(v: f64) -> f64 {
                    v
                }
                assert eval local_helper(v: [1.0]) == [1.0]
            }
        }

        integration_test app_runs {
            impl fn twice(value: i64) -> i64 {
                value
            }
            assert true
        }
    """.trimIndent()

    private fun crumbsAt(marker: String, text: String = source): List<Crumb> {
        val index = text.indexOf(marker)
        assertTrue("marker $marker", index >= 0)
        myFixture.configureByText("crumbs.hgl", text.substring(0, index) + "<caret>" + text.substring(index))
        return myFixture.breadcrumbsAtCaret
    }

    private fun accepted(): List<PsiElement> {
        val provider = HglBreadcrumbsProvider()
        return PsiTreeUtil.collectElements(myFixture.file) { provider.acceptElement(it) }.toList()
    }

    fun testProviderIsRegisteredForHgl() {
        assertTrue(BreadcrumbsProvider.EP_NAME.extensionList.any { it is HglBreadcrumbsProvider })
    }

    fun testCrumbsFollowNestingAndNameDeclarationsAsTheStructureView() {
        for ((marker, expected) in listOf(
            "bid: f64" to listOf("Quote"),
            "doubled\n}" to listOf("twice"),
            "    v\n" to listOf("test context", "fixture_ticks", "local_helper"),
            "assert eval" to listOf("test context", "fixture_ticks"),
            "=> v" to listOf("test context", "fixture"),
            "        value\n" to listOf("app_runs", "twice"),
            "assert true" to listOf("app_runs"),
        )) {
            val crumbs = crumbsAt(marker)
            assertEquals(marker, expected, crumbs.map { it.text })
            for (crumb in crumbs) {
                (crumb as NavigatableCrumb).navigate(myFixture.editor, false)
                val target = accepted().single { it.textOffset == myFixture.caretOffset }
                val structureName = HglStructureViewElement(target as NavigatablePsiElement).presentation.presentableText
                assertEquals(marker, structureName, crumb.text)
            }
        }
    }

    fun testCrumbNavigatesToTheDeclarationName() {
        val crumb = crumbsAt("    v\n").last()
        (crumb as NavigatableCrumb).navigate(myFixture.editor, false)
        assertEquals(source.indexOf("local_helper"), myFixture.caretOffset)
    }

    fun testTooltipsAndIconsComeFromTheSharedPresentation() {
        val impl = crumbsAt("doubled\n}").single()
        assertEquals("impl fn twice(value) -> i64", impl.tooltip)
        assertEquals(AllIcons.Nodes.Lambda, impl.icon)

        val nested = crumbsAt("        value\n")
        assertEquals(listOf("integration test app_runs", "impl fn twice(value) -> i64"), nested.map { it.tooltip })
        assertEquals(AllIcons.Nodes.Test, nested.first().icon)

        val context = crumbsAt("assert eval")
        assertEquals(listOf("test context", "test fixture_ticks"), context.map { it.tooltip })
        assertEquals(AllIcons.Nodes.TestGroup, context.first().icon)
    }

    fun testCaretOutsideAnyDeclarationHasNoCrumb() {
        assertEmpty(crumbsAt("module examples"))
        assertEmpty(crumbsAt("use examples"))
        assertEmpty(crumbsAt("thing}"))
    }

    fun testIncompleteSourceRaisesNoException() {
        val unfinishedBody = """
            module broken
            test {
                test unfinished {
                    fn helper(v: f64) -> f64 {
                        let x =
                    }
                }
            }
        """.trimIndent()
        assertEquals(listOf("test context", "unfinished", "helper"), crumbsAt("let x", unfinishedBody).map { it.text })

        val broken = """
            module broken
            use broken.other::{
            struct {
            fn (
            test {
                test unfinished {
                    fn helper(v: f64) -> {
                        let x =
            integration_test
            operator
        """.trimIndent()
        myFixture.configureByText("broken.hgl", broken)
        for (offset in 0..broken.length) {
            myFixture.editor.caretModel.moveToOffset(offset)
            for (crumb in myFixture.breadcrumbsAtCaret) {
                assertFalse(crumb.text.isBlank())
                assertNotNull(crumb.tooltip)
            }
        }
        stickyLineOffsets()
    }

    /** The platform's sticky lines collect from the breadcrumbs provider: one line per accepted declaration. */
    fun testStickyLinesFollowTheBreadcrumbsProvider() {
        myFixture.configureByText("crumbs.hgl", source)
        val expected = accepted().map { it.textOffset }.toSet()
        assertEquals(9, expected.size)
        assertEquals(expected, stickyLineOffsets())
    }

    private fun stickyLineOffsets(): Set<Int> {
        val file = myFixture.file.virtualFile
        val document = myFixture.editor.document
        val future = ApplicationManager.getApplication().executeOnPooledThread(Callable {
            runReadActionBlocking { StickyLinesCollector(project, document).collectLines(file, EmptyProgressIndicator()) }
        })
        return PlatformTestUtil.waitForFuture(future).map { it.textOffset }.toSet()
    }
}
