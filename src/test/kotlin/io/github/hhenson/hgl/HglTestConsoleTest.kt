package io.github.hhenson.hgl

import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.process.NopProcessHandler
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.search.GlobalSearchScope
import java.io.File
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import io.github.hhenson.hgl.run.HglTestConsole
import io.github.hhenson.hgl.run.HglTestSettings
import javax.swing.JPanel

class HglTestConsoleTest : HglEditorFixture() {
    private class Process : NopProcessHandler() {
        fun finish(code: Int) = notifyProcessTerminated(code)
    }

    private fun results(chunks: List<String>, code: Int, stderr: String = "", check: (List<SMTestProxy>) -> Unit) {
        myFixture.configureByText("suite.hgl", "module suite\ntest <caret>selected { assert true }")
        val config = runConfigurationAt(myFixture.file.findElementAt(myFixture.caretOffset)!!)
        val console = SMTestRunnerConnectionUtil.createConsole(HglTestConsole(config, DefaultRunExecutor.getRunExecutorInstance()))
        val process = Process()
        try {
            console.attachToProcess(process)
            process.startNotify()
            process.notifyTextAvailable(stderr, ProcessOutputTypes.STDERR)
            for (chunk in chunks) process.notifyTextAvailable(chunk, ProcessOutputTypes.STDOUT)
            process.finish(code)
            val root = console.resultsViewer.testsRootNode
            PlatformTestUtil.waitWithEventsDispatching("test results not delivered", { root.isFinal }, 10)
            check(root.children)
        } finally {
            Disposer.dispose(console)
        }
    }

    fun testResultsOfferRootSettingsWithoutAProjectViewSelection() {
        myFixture.configureByText("suite.hgl", "module suite\ntest <caret>selected { assert true }")
        val config = runConfigurationAt(myFixture.file.findElementAt(myFixture.caretOffset)!!)
        val properties = HglTestConsole(config, DefaultRunExecutor.getRunExecutorInstance())
        val actions = DefaultActionGroup()
        properties.appendAdditionalActions(actions, JPanel(), properties)
        assertTrue(actions.getChildren(null).any { it.templatePresentation.text == "Configure HGL Test Roots…" })
    }

    fun testPassFailAndSkipWithChunkedOutputAndRejectionCases() {
        results(listOf("passed   executable  demo::good\r", "\nFAILED   rejection   file with spaces.hgl:4 fn bad\n    expected ",
            "a diagnostic\nnot run  executable  demo::later\n    target unavailable"), 1) { cases ->
            assertEquals(listOf("demo::good", "file with spaces.hgl:4 fn bad", "demo::later"), cases.map { it.name })
            assertTrue(cases[0].isPassed)
            assertTrue(cases[1].isDefect)
            assertTrue(cases[1].errorMessage.orEmpty().contains("expected a diagnostic"))
            assertTrue(cases[2].isIgnored)
        }
    }

    fun testCompilerInvocationErrorAppearsInResults() {
        results(emptyList(), 2, "hgl: invalid source root") { cases ->
            assertEquals("hgl test", cases.single().name)
            assertTrue(cases.single().isDefect)
            assertTrue(cases.single().errorMessage.orEmpty().contains("invalid source root"))
        }
    }

    fun testSourceLessRunnerFailureKeepsItsMessageAndHasNoLocation() {
        results(emptyList(), 2, "hgl: invalid source root") { cases ->
            val error = cases.single()
            assertEquals("hgl: invalid source root", error.errorMessage)
            assertNull(error.getLocation(project, GlobalSearchScope.allScope(project)))
        }
        // A compiler error without a rendered source excerpt has no location either.
        results(emptyList(), 1, "error[operator/operator.no_candidate]: no value candidate of operator `convert`") { cases ->
            assertNull(cases.single().getLocation(project, GlobalSearchScope.allScope(project)))
        }
    }

    fun testPreRunCompilerFailureNavigatesToItsFirstPrimaryLocation() {
        val first = "let s = \"🙂\"; assert 1"
        val source = "module checkout.broken\ntest broken { $first }\ntest other { assert 2 }\n"
        val file = File(project.basePath!!, "pre run sources").apply { mkdirs() }.resolve("broken.hgl")
        file.writeText(source)
        val other = file.resolveSibling("other.hgl").apply { writeText("module checkout.other\n") }
        val virtual = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file)!!
        val prefix = "test broken { let s = \"🙂\"; assert "
        val column = prefix.codePointCount(0, prefix.length) + 1 // the compiler counts Unicode scalars from 1
        val diagnostic = "error[type/type.mismatch]: an `assert` takes a `bool`\n" +
            "  ┌─ ${file.path}:2:$column\n  │\n2 │ test broken { $first }\n  │ ^\n  │\n  = rule ASSERT-1\n\n" +
            "error[type/type.mismatch]: an `assert` takes a `bool`\n  ┌─ ${other.path}:1:1\n"
        results(emptyList(), 1, diagnostic) { cases ->
            val error = cases.single()
            assertEquals("hgl test", error.name)
            assertTrue(error.isDefect)
            assertTrue(error.errorMessage.orEmpty().startsWith(diagnostic.trim()))
            error.navigate(true)
            val offset = source.indexOf("assert 1") + "assert ".length
            PlatformTestUtil.waitWithEventsDispatching("pre-run failure did not navigate", {
                val editor = FileEditorManager.getInstance(project).selectedTextEditor ?: return@waitWithEventsDispatching false
                FileDocumentManager.getInstance().getFile(editor.document) == virtual && editor.caretModel.offset == offset
            }, 10)
            assertEquals('1', FileEditorManager.getInstance(project).selectedTextEditor!!.document.charsSequence[offset])
        }
    }

    fun testFailureBeforeCasesPointsToSetupOnlyWhenSourceRootsAreEmpty() {
        val diagnostic = "error[operator/operator.no_candidate]: no value candidate of operator `convert`"
        val settings = project.service<HglTestSettings>().state
        val previous = settings.roots
        try {
            settings.roots = ""
            results(emptyList(), 1, diagnostic) {
                val message = it.single().errorMessage.orEmpty()
                assertTrue(message.startsWith(diagnostic))
                assertTrue(message.contains("Configure HGL Test Roots…"))
            }
            settings.roots = "library"
            results(emptyList(), 1, diagnostic) { assertEquals(diagnostic, it.single().errorMessage) }
        } finally {
            settings.roots = previous
        }
    }

    fun testOlderCompilerExplainsWhichTestSelectionOptionIsRequired() {
        for (option in listOf("--test-path", "--integration-only")) {
            val diagnostic = "error: unexpected argument '$option' found"
            results(emptyList(), 2, diagnostic) { cases ->
                val error = cases.single()
                assertTrue(error.isDefect)
                assertTrue(error.errorMessage.orEmpty().contains("requires an HGL compiler with hgl test $option"))
                assertTrue(error.errorMessage.orEmpty().contains(diagnostic))
            }
        }
    }

    fun testNotRunExitDoesNotAddAFailedCase() {
        results(listOf("not run  executable  demo::later\n    no target\n"), 2) {
            assertTrue(it.single().isIgnored)
        }
    }
}
