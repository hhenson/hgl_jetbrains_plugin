package io.github.hhenson.hgl

import com.intellij.codeInsight.TargetElementUtil
import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.navigation.NavigationGutterIconRenderer
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.CodeInsightTestUtil
import io.github.hhenson.hgl.psi.HglNamedElement
import io.github.hhenson.hgl.reference.HglGotoSuperHandler
import io.github.hhenson.hgl.reference.OperatorTargetRenderer

class HglOperatorNavigationTest : HglEditorFixture() {
    private fun source(path: String, text: String) = myFixture.addFileToProject(path, text.trimIndent() + "\n")

    private fun open(file: PsiFile, offset: Int) {
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        myFixture.editor.caretModel.moveToOffset(offset)
    }

    private fun implementations(file: PsiFile, offset: Int): List<PsiElement> {
        open(file, offset)
        val data = CodeInsightTestUtil.gotoImplementation(myFixture.editor, myFixture.file)
        return (data.targets.toList() + data.items.orEmpty().mapNotNull { it.dereference() }).distinct()
    }

    private fun gutterTargets(file: PsiFile, name: String): List<PsiElement> {
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        myFixture.doHighlighting()
        val marker = myFixture.findAllGutters()
            .filterIsInstance<LineMarkerInfo.LineMarkerGutterIconRenderer<*>>()
            .single { it.icon == AllIcons.Gutter.ImplementedMethod && it.lineMarkerInfo.element!!.text == name }
        return (marker.lineMarkerInfo.navigationHandler as NavigationGutterIconRenderer).targetElements
    }

    private fun labels(targets: List<PsiElement>) = targets.map {
        "${it.containingFile.name}: ${OperatorTargetRenderer.getElementText(it)}"
    }.sorted()

    private fun setUpTwice(): Map<String, PsiFile> = mapOf(
        "api" to source("api.hgl", """
            module math.ops
            export operator twice<T>(value: T) -> T
            fn doubled(value: i64) -> i64 => twice(value)
            test truth {
                impl fn twice(value: bool) -> bool => value
                assert twice(true)
            }
        """),
        "local" to source("local.hgl", """
            module math.ops part local
            impl const fn twice(value: i64) -> i64 => value + value
            native impl const fn twice(value: f64) -> f64
            test numbers {
                assert twice(2) == 4
            }
        """),
        "external" to source("external.hgl", """
            module extensions
            use math.ops::{twice}
            impl fn twice(value: str) -> str => value + value
            fn shout(value: str) -> str => twice(value)
            test text {
                assert twice("a") == "aa"
            }
        """),
        "timers" to source("timers.hgl", """
            module clocks.timers
            use math.ops::{twice}
            native impl const fn twice(value: duration) -> duration
        """),
        "other" to source("other.hgl", "module other\noperator twice(value: bool) -> bool\nnative impl fn twice(value: bool) -> bool"),
        "plain" to source("plain.hgl", "module plain\nfn twice(value: i64) -> i64 => value\nconst fn four() -> i64 => twice(2)"),
    )

    private val everyCandidate = listOf(
        "api.hgl: impl fn twice(value: bool) -> bool",
        "external.hgl: impl fn twice(value: str) -> str",
        "local.hgl: impl const fn twice(value: i64) -> i64",
        "local.hgl: native impl const fn twice(value: f64) -> f64",
        "timers.hgl: native impl const fn twice(value: duration) -> duration",
    )

    fun testDeclarationListsTheGutterCandidatesAcrossFilesAndModules() {
        val api = setUpTwice().getValue("api")
        val found = implementations(api, api.text.indexOf("twice"))
        assertEquals(everyCandidate, labels(found))
        assertEquals(labels(gutterTargets(api, "twice")), labels(found))
    }

    fun testCallListsTheCandidatesVisibleAtTheCall() {
        val files = setUpTwice()
        val api = files.getValue("api")
        val local = files.getValue("local")
        val external = files.getValue("external")
        val moduleCandidates = everyCandidate.filterNot { it.startsWith("api.hgl") }

        // Ordinary code does not see the test-local candidate; the module's test code does, from any part.
        assertEquals(moduleCandidates, labels(implementations(api, api.text.indexOf("twice(value)"))))
        assertEquals(everyCandidate, labels(implementations(api, api.text.indexOf("twice(true)"))))
        assertEquals(everyCandidate, labels(implementations(local, local.text.indexOf("twice(2)"))))
        // Another module's code and tests see only module-scope candidates.
        assertEquals(moduleCandidates, labels(implementations(external, external.text.indexOf("twice(value)"))))
        assertEquals(moduleCandidates, labels(implementations(external, external.text.indexOf("twice(\"a\")"))))
    }

    fun testGoToDeclarationAtACallStillListsTheCallsCandidates() {
        val api = setUpTwice().getValue("api")
        val call = api.text.indexOf("twice(true)")
        open(api, call)
        assertNull(TargetElementUtil.getInstance().findTargetElement(
            myFixture.editor, TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED, call))
        val reference = myFixture.file.findReferenceAt(call) as PsiPolyVariantReference
        val targets = reference.multiResolve(false).map { it.element }
        assertEquals(api.text.indexOf("twice"), (targets.first() as HglNamedElement).nameIdentifier!!.textOffset)
        assertEquals(4, targets.size)
    }

    fun testGoToSuperGoesFromAnImplementationToItsOperator() {
        val files = setUpTwice()
        val api = files.getValue("api")
        val operatorOffset = api.text.indexOf("twice")
        for ((name, marker) in listOf(
            "local" to "twice(value: i64)", "local" to "value + value", "local" to "twice(value: f64)",
            "external" to "twice(value: str)", "timers" to "twice(value: duration)", "api" to "twice(value: bool)",
        )) {
            val file = files.getValue(name)
            open(file, file.text.indexOf(marker))
            myFixture.performEditorAction(IdeActions.ACTION_GOTO_SUPER)
            PlatformTestUtil.waitWithEventsDispatching("Go to Super from $name at '$marker' did not reach the operator", {
                val editor = FileEditorManager.getInstance(project).selectedTextEditor ?: return@waitWithEventsDispatching false
                FileDocumentManager.getInstance().getFile(editor.document) == api.virtualFile &&
                    editor.caretModel.offset == operatorOffset
            }, 5)
        }
        val other = files.getValue("other")
        val bound = HglGotoSuperHandler.superOperators(other, other.text.indexOf("native impl"))
        assertEquals(listOf(other.text.indexOf("twice")), bound.map { it.nameIdentifier!!.textOffset })
    }

    fun testPlainFunctionOffersNothing() {
        val files = setUpTwice()
        val plain = files.getValue("plain")
        assertEmpty(implementations(plain, plain.text.indexOf("twice")))
        // At a call the platform falls back to the declaration when nothing implements it.
        assertEquals(listOf(plain.text.indexOf("twice")),
            implementations(plain, plain.text.indexOf("twice(2)")).map { (it as HglNamedElement).nameIdentifier!!.textOffset })
        assertEmpty(HglGotoSuperHandler.superOperators(plain, plain.text.indexOf("twice")))
        assertEmpty(HglGotoSuperHandler.superOperators(plain, plain.text.indexOf("twice(2)")))
        val api = files.getValue("api")
        assertEmpty(HglGotoSuperHandler.superOperators(api, api.text.indexOf("twice")))
        assertEmpty(HglGotoSuperHandler.superOperators(api, api.text.indexOf("twice(value)")))
    }
}
