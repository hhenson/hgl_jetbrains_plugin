package io.github.hhenson.hgl.run

import com.intellij.execution.Executor
import com.intellij.execution.Location
import com.intellij.execution.PsiLocation
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.process.ProcessOutputType
import com.intellij.execution.testframework.TestConsoleProperties
import com.intellij.execution.testframework.sm.SMCustomMessagesParsing
import com.intellij.execution.testframework.sm.runner.OutputToGeneralTestEventsConverter
import com.intellij.execution.testframework.sm.runner.SMTestLocator
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties
import com.intellij.execution.testframework.sm.runner.events.TestFailedEvent
import com.intellij.execution.testframework.sm.runner.events.TestFinishedEvent
import com.intellij.execution.testframework.sm.runner.events.TestIgnoredEvent
import com.intellij.execution.testframework.sm.runner.events.TestStartedEvent
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.pom.Navigatable
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import java.io.File
import javax.swing.JComponent

private data class SourceLocation(val path: String, val line: String, val column: String)

private val encodedLocation = Regex("""^(.*):(\d+):(\d+)$""")
private val renderedHeading = Regex("""^(error|warning|note|help|bug)(\[[^\]]*])?:""")
private val renderedPrimary = Regex("""^\s*┌─ (.*):(\d+):(\d+)\s*$""")
internal const val HGL_CONSOLE_DIAGNOSTIC_LIMIT = 16000

/**
 * Finds the primary location of the first error the compiler renders on stderr, one line at a time
 * with bounded state, so earlier or later output cannot push it out. The renderer prints the primary
 * label's `┌─ path:line:column` right after the heading (a label in another file follows `:::`).
 * The scan ends at the first diagnostic's end: the next heading, or its location.
 */
private class RenderedErrorLocation {
    private enum class Scan { BEFORE, IN_FIRST_ERROR, DONE }

    private val line = StringBuilder()
    private var overflow = false
    private var scan = Scan.BEFORE
    var location: SourceLocation? = null
        private set

    fun feed(text: String) {
        for (part in text.splitToSequence('\n').withIndex()) {
            if (part.index > 0) endLine()
            if (scan == Scan.DONE) continue
            val room = HGL_CONSOLE_DIAGNOSTIC_LIMIT - line.length
            if (part.value.length > room) overflow = true
            line.append(part.value, 0, minOf(part.value.length, room))
        }
    }

    fun finish() {
        if (line.isNotEmpty()) endLine()
    }

    private fun endLine() {
        val text = line.toString()
        val clipped = overflow
        line.clear()
        overflow = false
        when (scan) {
            Scan.DONE -> return
            Scan.BEFORE -> if (text.startsWith("error") && renderedHeading.containsMatchIn(text)) scan = Scan.IN_FIRST_ERROR
            Scan.IN_FIRST_ERROR -> {
                if (renderedHeading.containsMatchIn(text)) {
                    scan = Scan.DONE
                } else if (text.trimStart().startsWith("┌─")) {
                    scan = Scan.DONE
                    renderedPrimary.find(text)?.takeUnless { clipped }?.let {
                        location = SourceLocation(it.groupValues[1], it.groupValues[2], it.groupValues[3])
                    }
                }
            }
        }
    }
}

/** [path] as a command run in the project directory reads it. */
private fun projectFile(project: Project, path: String): File? {
    val written = File(path)
    return if (written.isAbsolute) written else File(project.basePath ?: return null, path)
}

private fun failureUrl(file: File, line: Any, column: Any) = "hgl://${file.path}:$line:$column"

/**
 * The source action of a failed case: the first place in its details that names a file, read as the console
 * reads them, since a path or message may hold a `:1:2` of its own. A line with a column wins over an unmet
 * expectation, which names only a line.
 */
private fun failureLocation(project: Project, details: List<String>): String? {
    var expected: String? = null
    for (detail in details) {
        // The console's patterns expect the indent the details were printed with.
        val (written, file) = writtenLocations("    $detail").firstNotNullOfOrNull { written ->
            projectFile(project, written.path)?.takeIf { it.isFile }?.let { written to it }
        } ?: continue
        val url = failureUrl(file, written.line, written.column ?: 1)
        if (written.column != null) return url
        if (expected == null) expected = url
    }
    return expected
}

internal class HglTestConsole(configuration: RunConfiguration, executor: Executor) :
    SMTRunnerConsoleProperties(configuration, "HGL", executor), SMCustomMessagesParsing {
    override fun appendAdditionalActions(group: DefaultActionGroup, parent: JComponent, properties: TestConsoleProperties) {
        super.appendAdditionalActions(group, parent, properties)
        group.add(object : DumbAwareAction("Configure HGL Test Roots…", "Choose source dependencies and test locations", null) {
            override fun actionPerformed(event: AnActionEvent) = HglTestRootsDialog.open(project)
        })
    }

    override fun createTestEventsConverter(framework: String, properties: TestConsoleProperties) =
        HglTestEvents(framework, properties)

    private val locator = object : SMTestLocator {
        override fun getLocation(
            protocol: String, path: String, project: Project, scope: GlobalSearchScope,
        ): List<Location<*>> {
            if (protocol != "hgl") return emptyList()
            val match = encodedLocation.matchEntire(path) ?: return emptyList()
            val line = match.groupValues[2].toIntOrNull()?.dec()?.takeIf { it >= 0 } ?: return emptyList()
            val column = match.groupValues[3].toIntOrNull()?.dec()?.takeIf { it >= 0 } ?: return emptyList()
            val file = LocalFileSystem.getInstance().refreshAndFindFileByPath(match.groupValues[1]) ?: return emptyList()
            val psi = PsiManager.getInstance(project).findFile(file) ?: return emptyList()
            val document = FileDocumentManager.getInstance().getDocument(file) ?: return emptyList()
            if (line >= document.lineCount) return emptyList()
            val lineStart = document.getLineStartOffset(line)
            val text = document.getText(TextRange(lineStart, document.getLineEndOffset(line)))
            if (column > text.codePointCount(0, text.length)) return emptyList()
            val descriptor = OpenFileDescriptor(project, file, lineStart + text.offsetByCodePoints(0, column))
            return listOf(object : PsiLocation<PsiFile>(project, psi) {
                override fun getNavigatable(): Navigatable = descriptor
            })
        }
    }

    override fun getTestLocator(): SMTestLocator = locator
}

/** hgl test prints one fixed-column outcome per case followed by indented diagnostic lines. */
internal class HglTestEvents(framework: String, properties: TestConsoleProperties) :
    OutputToGeneralTestEventsConverter(framework, properties) {
    private val hglProject = properties.project
    private val line = StringBuilder()
    private val stderr = StringBuilder()
    private val renderedLocation = RenderedErrorLocation()
    private var current: MatchResult? = null
    private val details = mutableListOf<String>()
    private val noSourceRoots = try {
        properties.project.buildSettings().sourceRoots.isEmpty()
    } catch (_: IllegalArgumentException) {
        false
    }
    /** The test this run names; a suite, which may hold none, has no name. */
    private val namedTest = (properties.configuration as? HglRunConfiguration)?.takeIf { it.type is HglTestType }?.selector
    private var sawCase = false
    private var reportedFailure = false
    private var reportedSkip = false

    @Synchronized
    override fun process(text: String, outputType: Key<*>) {
        fireOnUncapturedOutput(text, outputType)
        if (ProcessOutputType.isStderr(outputType)) {
            stderr.append(text)
            if (stderr.length > HGL_CONSOLE_DIAGNOSTIC_LIMIT) {
                stderr.delete(0, stderr.length - HGL_CONSOLE_DIAGNOSTIC_LIMIT)
            }
            renderedLocation.feed(text)
        }
        if (!ProcessOutputType.isStdout(outputType)) return
        for (part in text.splitToSequence('\n').withIndex()) {
            if (part.index > 0) consumeLine()
            line.append(part.value)
        }
    }

    private fun consumeLine() {
        val text = line.toString().removeSuffix("\r")
        line.clear()
        if (text.startsWith("    ") && current != null) {
            details.add(text.removePrefix("    "))
            return
        }
        finishCase()
        current = header.matchEntire(text)
        current?.let {
            sawCase = true
            if (it.groupValues[1] != "FAILED") processor.onTestStarted(TestStartedEvent(it.groupValues[2], null))
        }
    }

    private fun finishCase() {
        val case = current ?: return
        val name = case.groupValues[2]
        val reason = details.joinToString("\n")
        when (case.groupValues[1]) {
            "FAILED" -> {
                reportedFailure = true
                processor.onTestStarted(TestStartedEvent(name, failureLocation(hglProject, details)))
                processor.onTestFailure(TestFailedEvent(name, reason.ifBlank { "HGL test failed." }, null, false, null, null))
            }
            "not run" -> {
                reportedSkip = true
                processor.onTestIgnored(TestIgnoredEvent(name, reason.ifBlank { "The compiler did not run this case." }, null))
            }
        }
        processor.onTestFinished(TestFinishedEvent(name, null as Long?))
        current = null
        details.clear()
    }

    @Synchronized
    override fun flushBufferOnProcessTermination(exitCode: Int) {
        if (line.isNotEmpty()) consumeLine()
        finishCase()
        renderedLocation.finish()
        // The compiler succeeds when it selects no case (TST-15), but a named test that did not run is a problem.
        val unmatched = namedTest.takeIf { exitCode == 0 && !sawCase }
        if (unmatched != null) {
            reportRunnerError("No case was selected, so $unmatched did not run. Check the name, and that the HGL " +
                "source or test roots hold its module. If the test moved to another file, run it from its gutter icon.", null)
        } else if (exitCode == 1 && !reportedFailure || exitCode == 2 && !reportedFailure && !reportedSkip) {
            val diagnostic = stderr.toString().trim().ifBlank { "Compiler exited with code $exitCode. See the console output." }
            val missingOption = listOf("--test-path", "--integration-only").firstOrNull { "unexpected argument '$it'" in diagnostic }
            val message = when {
                missingOption != null -> "This test selection requires an HGL compiler with hgl test $missingOption. Check the compiler in HGL build settings.\n$diagnostic"
                exitCode == 1 && !sawCase && noSourceRoots ->
                    "$diagnostic\n\nNo project source roots are configured. To include a library, open Test Results options → Configure HGL Test Roots…"
                else -> diagnostic
            }
            val location = renderedLocation.location?.let { found ->
                projectFile(hglProject, found.path)?.let { failureUrl(it, found.line, found.column) }
            }
            reportRunnerError(message, location)
        }
    }

    private fun reportRunnerError(message: String, location: String?) {
        val name = "hgl test"
        processor.onTestStarted(TestStartedEvent(name, location))
        processor.onTestFailure(TestFailedEvent(name, message, null, true, null, null))
        processor.onTestFinished(TestFinishedEvent(name, null as Long?))
    }

    companion object {
        private val header = Regex("""(passed|FAILED|not run) +(?:executable|rejection) +(.+)""")
    }
}
