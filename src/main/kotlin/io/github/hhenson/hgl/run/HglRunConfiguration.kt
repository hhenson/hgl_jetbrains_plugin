package io.github.hhenson.hgl.run

import com.intellij.execution.Executor
import com.intellij.execution.configurations.CommandLineState
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.configurations.RunConfigurationBase
import com.intellij.execution.configurations.RunConfigurationOptions
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.execution.configurations.SimpleConfigurationType
import com.intellij.execution.process.KillableColoredProcessHandler
import com.intellij.execution.process.ProcessTerminatedListener
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.NotNullLazyValue
import io.github.hhenson.hgl.HglIcons
import io.github.hhenson.hgl.project.HglBuild
import java.nio.file.Path
import javax.swing.JTextField
import javax.swing.event.DocumentEvent

private const val IDENTIFIER = "[A-Za-z_][A-Za-z_0-9]*"
private const val DOTTED_PATH = "$IDENTIFIER(?:\\.$IDENTIFIER)*"

// The CLI prints these identities for examples owned by declarations, members and unit headers.
private const val EXAMPLE_OWNER = "(?:$DOTTED_PATH|\\[(?:module|declaration|part $IDENTIFIER)\\])"
private const val EXAMPLE = "$EXAMPLE_OWNER(?:~[1-9][0-9]*)?#example-[1-9][0-9]*"

internal val HGL_RUN_PROGRESS = Key.create<String>("hgl.run.progress")

abstract class HglRunType(
    id: String, name: String, description: String,
    val selectorLabel: String, val selectorPattern: Regex, val command: List<String>,
) : SimpleConfigurationType(id, name, description, NotNullLazyValue.createValue { HglIcons.FILE }) {
    override fun createTemplateConfiguration(project: Project) = HglRunConfiguration(project, this)
    override fun getOptionsClass() = HglRunOptions::class.java
}

class HglTestType : HglRunType(
    "HglSingleTest", "HGL Test", "Run one named HGL test",
    "Module-qualified test or documentation example", Regex("$DOTTED_PATH::(?:$IDENTIFIER|$EXAMPLE)"), listOf("test", "--test"),
)

class HglApplicationType : HglRunType(
    "HglApplication", "HGL Application", "Run one HGL application",
    "Application path (e.g. demo.backtest)", Regex(DOTTED_PATH), listOf("run", "--application"),
)

class HglRunOptions : RunConfigurationOptions() {
    var discoveredId by string("")
    var selector by string("")
    var sourcePath by string("")
    var extraRoot by string("")
    var sourceSelector by string("")
    var recordedRoot by string("")
}

class HglRunConfiguration(project: Project, private val runType: HglRunType) :
    RunConfigurationBase<HglRunOptions>(project, runType, runType.displayName) {
    private val runOptions get() = options as HglRunOptions
    internal var discoveredId: String
        get() = runOptions.discoveredId.orEmpty()
        set(value) { runOptions.discoveredId = value }
    var selector: String
        get() = runOptions.selector.orEmpty()
        set(value) { runOptions.selector = value }
    var sourcePath: String
        get() = runOptions.sourcePath.orEmpty()
        set(value) { runOptions.sourcePath = value }

    /** The folder this run adds to the configured roots because they do not reach its file; empty for none. */
    var extraRoot: String
        get() = runOptions.extraRoot.orEmpty()
        set(value) { runOptions.extraRoot = value }

    /** The selector [sourcePath] was taken for. The file belongs to it; see [runFile]. */
    private var sourceSelector: String
        get() = runOptions.sourceSelector.orEmpty()
        set(value) { runOptions.sourceSelector = value }

    /** The extra root found for that file, as opposed to one the user wrote; empty for none. */
    private var recordedRoot: String
        get() = runOptions.recordedRoot.orEmpty()
        set(value) { runOptions.recordedRoot = value }

    private data class Source(val selector: String, val root: String)

    private fun recordedSource() = when {
        sourceSelector.isNotBlank() -> Source(sourceSelector, recordedRoot)
        // A configuration saved without them took its file, and the root for it, for the selector it has.
        sourcePath.isNotBlank() && sourcePath != "." -> Source(selector, extraRoot)
        else -> Source("", "")
    }

    override fun getConfigurationEditor() = object : SettingsEditor<HglRunConfiguration>() {
        private val selectorField = JTextField()
        private val extraRootField = JTextField()
        private var source = Source("", "")
        private var rootWritten = false
        private var droppingRoot = false

        init {
            onChange(extraRootField) { if (!droppingRoot) rootWritten = true }
            // The root found for the recorded file leaves with it, where the user sees it go and can write another.
            onChange(selectorField) {
                if (rootWritten || source.root.isEmpty() || selectorField.text.trim() == source.selector) return@onChange
                if (extraRootField.text != source.root) return@onChange
                droppingRoot = true
                try { extraRootField.text = "" } finally { droppingRoot = false }
            }
        }

        private fun onChange(field: JTextField, action: () -> Unit) =
            field.document.addDocumentListener(object : DocumentAdapter() {
                override fun textChanged(e: DocumentEvent) = action()
            })

        override fun createEditor() = panel {
            row(runType.selectorLabel) { cell(selectorField).align(AlignX.FILL) }
            row("Extra source root:") {
                cell(extraRootField).align(AlignX.FILL).comment("Passed with the HGL source roots when they do not reach the file. Empty for none.")
            }
            if (runType is HglTestType) row { link("Configure HGL Test Roots…") { HglTestRootsDialog.open(project) } }
        }
        override fun resetEditorFrom(configuration: HglRunConfiguration) {
            source = Source("", "")
            selectorField.text = configuration.selector
            extraRootField.text = configuration.extraRoot
            source = configuration.recordedSource()
            rootWritten = false
        }
        override fun applyEditorTo(configuration: HglRunConfiguration) {
            // Reads no settings: they may be unreadable while the user edits.
            val recorded = configuration.recordedSource()
            configuration.sourceSelector = recorded.selector
            configuration.recordedRoot = if (rootWritten) "" else recorded.root
            configuration.selector = selectorField.text.trim()
            configuration.extraRoot = extraRootField.text.trim()
        }
    }

    private fun configuredRoots(settings: HglBuild) = if (runType is HglTestType) settings.programRootsForTests else settings.sourceRoots

    private fun rootPlan(settings: HglBuild) = HglRunRoots.plan(project, configuredRoots(settings), runFile(settings), extraRoot)

    /**
     * The recorded file this run uses. It belongs to the declaration the selector was taken from, and it restricts
     * the run to that file, so another selector leaves it behind. With no roots configured the file is the program,
     * so it stays.
     */
    private fun runFile(settings: HglBuild): String {
        val other = sourceSelector.isNotBlank() && selector != sourceSelector
        return if (other && configuredRoots(settings).isNotEmpty()) "" else sourcePath
    }

    /** Whether the configuration, with its present selector, still runs from [path]. */
    internal fun runsFrom(path: String?): Boolean {
        val settings = try { project.buildSettings() } catch (_: IllegalArgumentException) { return path == sourcePath }
        return path == runFile(settings)
    }

    /**
     * Takes the file of the declaration the selector names, and keeps the folder the run needs when the roots
     * miss it, so a re-run passes the same one.
     */
    internal fun recordSource(path: String) {
        sourcePath = path
        sourceSelector = selector
        extraRoot = ""
        recordedRoot = ""
        val settings = try { project.buildSettings() } catch (_: IllegalArgumentException) { return }
        extraRoot = (rootPlan(settings) as? HglRootPlan.Added)?.root.orEmpty()
        recordedRoot = extraRoot
    }

    /** The folder this run adds to the configured roots, for the notification. */
    internal fun addedRoot(): String? = (try { rootPlan(project.buildSettings()) } catch (_: IllegalArgumentException) { null } as? HglRootPlan.Added)?.root

    override fun checkConfiguration() {
        if (!selector.matches(runType.selectorPattern)) throw RuntimeConfigurationError("Invalid ${runType.selectorLabel.lowercase()}.")
        val settings = try { project.buildSettings() } catch (error: IllegalArgumentException) {
            throw RuntimeConfigurationError(error.localizedMessage)
        }
        if (settings.compiler.isBlank()) throw RuntimeConfigurationError("Set the HGL executable in Settings | Build, Execution, Deployment | HGL.")
        val roots = if (runType is HglTestType) settings.programRootsForTests else settings.sourceRoots
        if (runFile(settings).isBlank() && roots.isEmpty()) {
            throw RuntimeConfigurationError("Run from a declaration or set source roots in Settings | Build, Execution, Deployment | HGL.")
        }
        (rootPlan(settings) as? HglRootPlan.Refused)?.let { throw RuntimeConfigurationError(it.message) }
    }

    internal fun commandLine(debugBuild: Path? = null): GeneralCommandLine {
        checkConfiguration()
        val settings = project.buildSettings()
        val extra = (rootPlan(settings) as? HglRootPlan.Added)?.root
        val file = runFile(settings)
        val roots = if (runType is HglTestType) settings.testInputs(Path.of(requireNotNull(project.basePath)), file, extra)
            else settings.sourceRoots + listOfNotNull(extra)
        val command = hglCommandLine(settings.compiler)
            .withParameters(runType.command)
            .withParameters(selector, "--target", "hgraph")
            .withWorkDirectory(project.basePath)
        // Without a file the name alone selects the test, wherever the roots hold it.
        if (runType is HglTestType && settings.programRootsForTests.isNotEmpty() && file.isNotBlank()) {
            command.addParameters("--test-path", file)
        }
        if (debugBuild != null) command.addParameters("--debug-build", debugBuild.toString())
        else if (settings.buildDir.isNotBlank()) command.addParameters("--keep", settings.buildDir)
        command.addParameter("--")
        command.addParameters(roots.ifEmpty { listOf(file) })
        return command
    }

    override fun getState(executor: Executor, environment: ExecutionEnvironment) =
        hglRunState(this, environment, isTest = runType is HglTestType, addedRoot = ::addedRoot) { commandLine() }
}

internal fun hglRunState(
    configuration: RunConfiguration, environment: ExecutionEnvironment, isTest: Boolean, addedRoot: () -> String?,
    commandLine: () -> GeneralCommandLine,
) = object : CommandLineState(environment) {
    override fun createConsole(executor: Executor) =
        if (isTest) SMTestRunnerConnectionUtil.createConsole(HglTestConsole(configuration, executor))
        else super.createConsole(executor)

    override fun startProcess(): KillableColoredProcessHandler {
        val command = commandLine()
        environment.getUserData(HGL_RUN_PROGRESS)?.let { command.withEnvironment("HGL_PROGRESS", it) }
        addedRoot()?.let { HglExtraRootNotice.show(configuration.project, it) }
        // Launch the file the version probe runs, not whatever PATH finds next.
        command.exePath = HglCompilerVersion.locate(command).path
        return KillableColoredProcessHandler(command).also {
            ProcessTerminatedListener.attach(it, configuration.project)
            HglProcessWatch.attach(it, it.process, command, configuration.project)
        }
    }
}
