package io.github.hhenson.hgl

import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.process.NopProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.psi.search.GlobalSearchScope
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import io.github.hhenson.hgl.run.HglScopedTestType
import io.github.hhenson.hgl.run.HglTestConsole
import io.github.hhenson.hgl.run.HglTestSettings
import javax.swing.JPanel

class HglTestConsoleTest : HglEditorFixture() {
    private class Process : NopProcessHandler() {
        fun finish(code: Int) = notifyProcessTerminated(code)
    }

    private fun results(
        chunks: List<String>, code: Int, stderr: String = "", stderrChunk: Int = Int.MAX_VALUE,
        configuration: RunConfiguration? = null, check: (List<SMTestProxy>) -> Unit) {
        val config = configuration ?: run {
            myFixture.configureByText("suite.hgl", "module suite\ntest <caret>selected { assert true }")
            runConfigurationAt(myFixture.file.findElementAt(myFixture.caretOffset)!!)
        }
        val console = SMTestRunnerConnectionUtil.createConsole(HglTestConsole(config, DefaultRunExecutor.getRunExecutorInstance()))
        val process = Process()
        val exitCode = AtomicReference<Int?>()
        process.addProcessListener(object : ProcessListener {
            override fun processTerminated(event: ProcessEvent) = exitCode.set(event.exitCode)
        })
        try {
            console.attachToProcess(process)
            process.startNotify()
            for (part in stderr.chunked(stderrChunk)) process.notifyTextAvailable(part, ProcessOutputTypes.STDERR)
            for (chunk in chunks) process.notifyTextAvailable(chunk, ProcessOutputTypes.STDOUT)
            process.finish(code)
            val root = console.resultsViewer.testsRootNode
            dispatchUntil { exitCode.get() != null && root.isFinal }
            assertEquals(code, exitCode.get())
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

    /** The gate's half of HglCompilerRunTest.testRunConsoleExecutesOnlyTheSelectedCase, which runs the real compiler. */
    fun testGutterRunSelectsOneCaseAndShowsItsResult() {
        val source = """
            module checkout.suite part checks
            test ordinary { assert true }
            integration_test live { assert true }
            test broken { assert false }
        """.trimIndent()
        val root = File(project.basePath!!, "scripted case with spaces").apply { mkdirs() }
        val checks = root.resolve("checks.hgl").apply { writeText(source) }
        // Stands for the compiler: the selector it is given decides what it prints and its exit code.
        val script = mapOf(
            "checkout.suite::ordinary" to ("passed   executable  checkout.suite::ordinary\n" to 0),
            "checkout.suite::live" to ("passed   executable  checkout.suite::live\n" to 0),
            "checkout.suite::broken" to ("FAILED   executable  checkout.suite::broken\n    assertion failed\n" to 1),
        )
        val settings = project.service<HglTestSettings>()
        val before = settings.state
        try {
            settings.loadState(HglTestSettings.Options("hgl", root.path))
            val file = VfsUtil.findFileByIoFile(checks, true)!!
            myFixture.configureFromExistingVirtualFile(file)
            for (case in listOf("ordinary", "live", "broken")) {
                val configuration = runConfigurationAt(highlightedLeaf("$case {"))
                val arguments = configuration.commandLine().parametersList.list
                assertEquals(listOf("test", "--test", "checkout.suite::$case", "--target", "hgraph",
                    "--test-path", file.path, "--", root.path), arguments)
                val (output, code) = script.getValue(arguments[arguments.indexOf("--test") + 1])
                results(listOf(output), code, configuration = configuration) { cases ->
                    val result = cases.single()
                    assertEquals("checkout.suite::$case", result.name)
                    assertEquals(case != "broken", result.isPassed)
                    assertEquals(case == "broken", result.isDefect)
                }
            }
        } finally {
            settings.loadState(before)
        }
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

    /** A source file whose bad operand is `1`, after a character outside the BMP, and a second file to point away to. */
    private inner class Broken {
        private val first = "let s = \"🙂\"; assert 1"
        val source = "module checkout.broken\ntest broken { $first }\ntest other { assert 2 }\n"
        val file = File(project.basePath!!, "pre run sources").apply { mkdirs() }.resolve("broken.hgl").apply { writeText(source) }
        val other = file.resolveSibling("other.hgl").apply { writeText("module checkout.other\n") }
        val virtual = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file)!!
        val offset = source.indexOf("assert 1") + "assert ".length

        /** The rendered error; the compiler counts Unicode scalars from 1. */
        val error: String
            get() {
                val prefix = "test broken { let s = \"🙂\"; assert "
                val column = prefix.codePointCount(0, prefix.length) + 1
                return "error[type/type.mismatch]: an `assert` takes a `bool`\n" +
                    "  ┌─ ${file.path}:2:$column\n  │\n2 │ test broken { $first }\n  │ ^\n  │\n  = rule ASSERT-1\n\n"
            }

        fun assertNavigates(failure: SMTestProxy) {
            failure.navigate(true)
            PlatformTestUtil.waitWithEventsDispatching("pre-run failure did not navigate", {
                val editor = FileEditorManager.getInstance(project).selectedTextEditor ?: return@waitWithEventsDispatching false
                FileDocumentManager.getInstance().getFile(editor.document) == virtual && editor.caretModel.offset == offset
            }, 10)
            assertEquals('1', FileEditorManager.getInstance(project).selectedTextEditor!!.document.charsSequence[offset])
        }
    }

    private fun assertNoLocation(failure: SMTestProxy) =
        assertNull(failure.getLocation(project, GlobalSearchScope.allScope(project)))

    fun testPreRunCompilerFailureNavigatesToItsFirstPrimaryLocation() {
        val broken = Broken()
        val diagnostic = broken.error + "error[type/type.mismatch]: an `assert` takes a `bool`\n  ┌─ ${broken.other.path}:1:1\n"
        results(emptyList(), 1, diagnostic) { cases ->
            val error = cases.single()
            assertEquals("hgl test", error.name)
            assertTrue(error.isDefect)
            assertTrue(error.errorMessage.orEmpty().startsWith(diagnostic.trim()))
            broken.assertNavigates(error)
        }
    }

    fun testPreRunLocationSurvivesChunkedAndLongStderr() {
        val broken = Broken()
        // Output before the error and chunks that split the heading and the location line must not lose it.
        val noise = "compiling checkout.broken (1 of 2)\n".repeat(600)
        results(emptyList(), 1, noise + "warning[lint/unused]: unused\n  ┌─ ${broken.other.path}:1:1\n\n" + broken.error + noise,
            stderrChunk = 7) { cases ->
            // The message keeps only the end of stderr, which no longer holds the error; the location still does.
            assertFalse(cases.single().errorMessage.orEmpty().contains("error[type/type.mismatch]"))
            broken.assertNavigates(cases.single())
        }
    }

    fun testPreRunErrorWithoutAnExcerptDoesNotBorrowALaterDiagnosticsLocation() {
        val broken = Broken()
        val sourceLess = "error[operator/operator.no_candidate]: no value candidate of operator `convert`\n  = rule OP-1\n\n"
        for (later in listOf(broken.error, "warning[lint/unused]: unused\n  ┌─ ${broken.file.path}:2:1\n")) {
            results(emptyList(), 1, sourceLess + later, stderrChunk = 11) { cases ->
                assertTrue(cases.single().errorMessage.orEmpty().startsWith(sourceLess.trim()))
                assertNoLocation(cases.single())
            }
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

    fun testANamedTestThatSelectsNoCaseIsAProblem() {
        results(listOf("no case was selected: this run shows nothing\n"), 0) { cases ->
            val error = cases.single()
            assertEquals("hgl test", error.name)
            assertTrue(error.isDefect)
            assertTrue(error.errorMessage.orEmpty(), "suite::selected did not run" in error.errorMessage.orEmpty())
        }
        results(listOf("passed   executable  suite::selected\n"), 0) { assertTrue(it.single().isPassed) }
        // A suite names no test: it may hold none.
        val type = ConfigurationTypeUtil.findConfigurationType(HglScopedTestType::class.java)
        results(listOf("no case was selected: this run shows nothing\n"), 0,
            configuration = type.createTemplateConfiguration(project)) { assertEmpty(it) }
    }

    /** The failed case of [detail] opens [path], a file of the project, at [line] and [column]. */
    private fun assertOpens(path: String, line: Int, column: Int, vararg details: String) {
        val file = File(project.basePath!!, path).apply { parentFile.mkdirs(); writeText("# a source line\n".repeat(20)) }
        val output = details.joinToString("") { "    $it\n" }
        results(listOf("FAILED   executable  demo::failing\n$output"), 1) { cases ->
            val location = cases.single().getLocation(project, GlobalSearchScope.allScope(project))
            assertNotNull(details.joinToString(), location)
            val descriptor = location!!.navigatable as OpenFileDescriptor
            assertEquals(LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file), descriptor.file)
            val document = FileDocumentManager.getInstance().getDocument(descriptor.file)!!
            val row = document.getLineNumber(descriptor.offset)
            assertEquals(line to column, row + 1 to descriptor.offset - document.getLineStartOffset(row) + 1)
        }
    }

    fun testAFailedCaseOpensItsSourceWhenAPathOrMessageHoldsAPosition() {
        assertOpens("src/demo.routed.hgl", 12, 5,
            "src/demo.routed.hgl:12:5: no case of the `switch` has the value \"09:30:00: open\"")
        assertOpens("linked:12:34: sources/checks.hgl", 3, 4, "linked:12:34: sources/checks.hgl:3:4: assertion failed")
        assertOpens("src/checks.hgl", 6, 3,
            "reported parse/string.unclosed at src/checks.hgl:6:3, not expected: found \"a.hgl:1:2, not expected\"")
    }

    fun testAPositionWithAColumnWinsOverAnUnmetExpectation() {
        val expected = "expected type/type.mismatch on line 7 of src/checks.hgl: not reported"
        assertOpens("src/checks.hgl", 7, 1, expected)
        assertOpens("src/checks.hgl", 9, 2, expected, "src/checks.hgl:9:2: assertion failed")
    }

    fun testNotRunExitDoesNotAddAFailedCase() {
        results(listOf("not run  executable  demo::later\n    no target\n"), 2) {
            assertTrue(it.single().isIgnored)
        }
    }
}
