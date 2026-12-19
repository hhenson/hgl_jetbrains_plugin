package io.github.hhenson.hgl.project

import com.intellij.build.BuildViewManager
import com.intellij.build.DefaultBuildDescriptor
import com.intellij.build.progress.BuildProgressDescriptor
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessAdapter
import com.intellij.execution.process.OSProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessOutput
import com.intellij.execution.process.ProcessOutputType
import com.intellij.icons.AllIcons
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import io.github.hhenson.hgl.HglFileType
import io.github.hhenson.hgl.run.HglCompatibility
import io.github.hhenson.hgl.run.HglCompilerVersion
import io.github.hhenson.hgl.run.HglProcessWatch
import io.github.hhenson.hgl.run.buildSettings
import io.github.hhenson.hgl.run.hglCommandLine
import java.nio.file.Files
import java.nio.file.Path

/** Implemented by the optional CLion Compilation Database integration. */
internal interface HglCompilationDatabaseImporter {
    fun load(database: VirtualFile)
}

/** Where a build writes the compiler's output and the IDE's progress messages as they happen. */
internal interface HglBuildOutput {
    fun text(text: String, stderr: Boolean)
    fun progress(message: String)

    companion object {
        val NONE = object : HglBuildOutput {
            override fun text(text: String, stderr: Boolean) {}
            override fun progress(message: String) {}
        }
    }
}

/** A failed build: [message] with the compiler's output, [summary] without the output the view already streamed. */
internal class HglBuildFailure(message: String, val summary: String) : ExecutionException(message)

/** One build in the Build tool window. */
internal class HglBuildView(project: Project, title: String, directory: String, indicator: ProgressIndicator) : HglBuildOutput {
    private val view = BuildViewManager.createBuildProgress(project)

    init {
        val stop = object : DumbAwareAction("Stop", "Stop the HGL build and its build tools", AllIcons.Actions.Suspend) {
            override fun getActionUpdateThread() = ActionUpdateThread.BGT
            override fun update(event: AnActionEvent) { event.presentation.isEnabled = indicator.isRunning && !indicator.isCanceled }
            override fun actionPerformed(event: AnActionEvent) = indicator.cancel()
        }
        val descriptor = DefaultBuildDescriptor(Any(), title, directory, System.currentTimeMillis()).withAction(stop).apply {
            isActivateToolWindowWhenAdded = true
            isActivateToolWindowWhenFailed = true
        }
        view.start(object : BuildProgressDescriptor {
            override fun getTitle() = title
            override fun getBuildDescriptor() = descriptor
        })
    }

    override fun text(text: String, stderr: Boolean) { view.output(text, !stderr) }

    override fun progress(message: String) {
        view.output("$message\n", true)
        view.progress(message)
    }

    fun succeeded() { view.finish() }
    fun cancelled() { view.output("Build cancelled.\n", true); view.cancel() }
    fun failed(message: String) {
        view.output("\n$message\n", false)
        view.fail(System.currentTimeMillis(), message.lineSequence().first())
    }
}

class HglDebugBuildAction : HglBuildAction(debug = true)
class HglRebuildAction : HglBuildAction(clean = true)
class HglDebugRebuildAction : HglBuildAction(debug = true, clean = true)

open class HglBuildAction(private val debug: Boolean = false, private val clean: Boolean = false) : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        val project = event.project
        event.presentation.isVisible = project != null && (project.service<HglBuildFile>().file() != null ||
            event.getData(CommonDataKeys.VIRTUAL_FILE)?.fileType == HglFileType)
        event.presentation.isEnabled = project != null && project.getUserData(running) != true && TrustedProjects.isProjectTrusted(project)
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        if (!TrustedProjects.isProjectTrusted(project) || project.getUserData(running) == true) return
        FileDocumentManager.getInstance().saveAllDocuments()
        val selected = event.getData(CommonDataKeys.VIRTUAL_FILE)?.takeIf { it.fileType == HglFileType }?.path
        project.putUserData(running, true)
        val title = if (clean) "Clean and rebuild HGL project" else "Build HGL project"
        object : Task.Backgroundable(project, title, true) {
            private lateinit var database: VirtualFile
            private var view: HglBuildView? = null
            override fun run(indicator: ProgressIndicator) {
                val output = HglBuildView(project, title, project.basePath.orEmpty(), indicator).also { view = it }
                database = build(project, selected, indicator, debug, clean, output)
            }
            override fun onSuccess() {
                view?.succeeded()
                project.getService(HglCompilationDatabaseImporter::class.java)?.load(database)
                group().createNotification("HGL build succeeded", database.presentableUrl, NotificationType.INFORMATION).notify(project)
            }
            override fun onCancel() { view?.cancelled() }
            override fun onThrowable(error: Throwable) {
                val message = error.localizedMessage.orEmpty().ifBlank { error.toString() }
                // The view already streamed the compiler's own output.
                view?.failed((error as? HglBuildFailure)?.summary ?: message)
                group().createNotification("HGL build failed", message, NotificationType.ERROR).notify(project)
            }
            override fun onFinished() { project.putUserData(running, null) }
        }.queue()
    }

    companion object {
        private val running = Key.create<Boolean>("hgl.build.running")
        private fun group() = NotificationGroupManager.getInstance().getNotificationGroup("HGL compiler")

        internal fun build(
            project: Project, selected: String?, indicator: ProgressIndicator,
            debug: Boolean = false, clean: Boolean = false, output: HglBuildOutput = HglBuildOutput.NONE,
            timing: HglProcessWatch.Timing = HglProcessWatch.Timing.DEFAULT,
        ): VirtualFile {
            val root = Path.of(requireNotNull(project.basePath))
            val settings = project.buildSettings()
            if (settings.sourceRoots.isEmpty() && selected == null) {
                throw ExecutionException("Set HGL source roots or select an HGL file to build.")
            }
            // Tests are not built: a rejection case reports its expected errors, and a tree of them
            // adds warnings written on purpose. HGL Test runs them and reports each case.
            val inputs = if (settings.sourceRoots.isEmpty()) HglBuildInputs(listOfNotNull(selected), emptyList())
                else settings.buildInputs(root)
            if (inputs.paths.isEmpty()) {
                throw ExecutionException("Nothing to build: the test roots ${inputs.leftOut.joinToString(", ")} hold every HGL source. Run them with HGL Test.")
            }
            val buildDir = root.resolve(settings.buildDir.ifBlank { HglBuild().buildDir }).normalize()
            val out = if (debug) buildDir.resolve("debug") else buildDir
            val command = hglCommandLine(settings.compiler).withWorkDirectory(root.toFile())
                .withParameters("build", "--target", "hgraph")
                .apply {
                    if (debug) addParameter("--debug")
                    if (clean) addParameter("--clean")
                }
                .withParameters("--compile-commands", "--out", out.toString(), "--")
                .withParameters(inputs.paths)
            indicator.checkCanceled()
            output.progress(command.commandLineString)
            if (inputs.leftOut.isNotEmpty()) {
                output.progress("Test roots left out of the build: ${inputs.leftOut.joinToString(", ")}. Run them with HGL Test.")
            }
            val version = HglCompilerVersion.of(command) { indicator.isCanceled }
            indicator.checkCanceled()
            // Launch the file the probe ran, not whatever PATH finds next.
            command.exePath = version.path
            output.progress("Compiler: ${version.path}, ${version.described}")
            // The compatibility note goes to the view once, here; a failure's summary does not repeat it.
            val note = version.compatibilityNote()
            if (note == null) output.progress(version.coreRevisions())
            else if (version.isSupported) output.text("$note\n", true)
            else throw ExecutionException(note)
            // Nothing is started, and no --clean removes files, once Cancel was pressed.
            indicator.checkCanceled()
            val result = try {
                run(command, indicator, output, timing)
            } finally {
                // A failed or cancelled clean can also remove previously indexed files.
                if (clean) refreshWorkspace(out)
            }
            indicator.checkCanceled()
            if (result.exitCode != 0) {
                val detail = result.stderr.ifBlank { result.stdout }.trim()
                val guidance = when {
                    clean && "unexpected argument '--clean'" in detail ->
                        "Clean and Rebuild requires hgl build --clean (hgl ${HglCompatibility.minimum} or later)."
                    "unrecognized subcommand 'build'" in detail || "unexpected argument '--compile-commands'" in detail ->
                        "The configured compiler must support hgl build --compile-commands (hgl ${HglCompatibility.minimum} or later)."
                    else -> null
                }
                val exited = "hgl build exited with code ${result.exitCode}."
                // The view streamed the compiler's output and the note; the notification gets both again.
                val message = listOfNotNull(guidance?.let { "$it\n$detail" } ?: detail.ifEmpty { exited }, note)
                throw HglBuildFailure(message.joinToString("\n\n"), listOfNotNull(exited, guidance).joinToString("\n"))
            }
            val path = out.resolve("compile_commands.json")
            if (!Files.isRegularFile(path)) throw ExecutionException("hgl build succeeded but did not produce $path")
            val workspace = if (clean) LocalFileSystem.getInstance().findFileByNioFile(out) else refreshWorkspace(out)
            return workspace?.findChild(path.fileName.toString()) ?: throw ExecutionException("Cannot load $path")
        }

        /** How long Cancel waits for the killed compiler and its build tools to end. */
        private const val CANCEL_WAIT_MS = 10_000L

        /** Runs the compiler, streaming its output and progress; Cancel kills it with its build tools. */
        private fun run(
            command: GeneralCommandLine, indicator: ProgressIndicator, output: HglBuildOutput, timing: HglProcessWatch.Timing,
        ): ProcessOutput {
            val result = ProcessOutput()
            val handler = OSProcessHandler(command)
            val watch = HglProcessWatch.of(handler.process, timing)
            handler.addProcessListener(object : CapturingProcessAdapter(result) {
                override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
                    if (outputType == ProcessOutputType.SYSTEM) return
                    super.onTextAvailable(event, outputType)
                    watch.output()
                    output.text(event.text, ProcessOutputType.isStderr(outputType))
                }
            })
            handler.startNotify()
            var polls = 0
            while (!handler.waitFor(POLL_MS)) {
                if (indicator.isCanceled) {
                    // Kill the compiler's whole process tree, so no build tool keeps the build lock.
                    val process = handler.process
                    val tree = process.toHandle().let { it.descendants().toList() + it }
                    handler.destroyProcess()
                    (tree + process.toHandle().descendants().toList()).distinct()
                        .filter(ProcessHandle::isAlive).forEach { it.destroyForcibly() }
                    handler.waitFor(CANCEL_WAIT_MS)
                    throw ProcessCanceledException()
                }
                // The watch reads the process tree, about once a second.
                if (++polls % 4 != 0) continue
                watch.poll()?.let {
                    indicator.text2 = it
                    output.progress(it)
                }
            }
            return result
        }

        private const val POLL_MS = 250L

        private fun refreshWorkspace(out: Path): VirtualFile? {
            val workspace = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(out)
                ?: return null
            // A rebuild can rewrite generated C++ while leaving compile_commands.json unchanged.
            VfsUtil.markDirtyAndRefresh(false, true, true, workspace)
            return workspace
        }
    }
}
