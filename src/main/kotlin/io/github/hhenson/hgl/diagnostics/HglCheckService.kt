package io.github.hhenson.hgl.diagnostics

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessAdapter
import com.intellij.execution.process.OSProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessOutput
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import com.intellij.psi.PsiManager
import io.github.hhenson.hgl.run.buildSettings
import io.github.hhenson.hgl.run.HglTestSettings
import io.github.hhenson.hgl.run.hglCommandLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

@Service(Service.Level.PROJECT)
class HglCheckService(private val project: Project, private val scope: CoroutineScope) : Disposable {
    private data class Snapshot(val document: Long, val file: Long)
    private data class Findings(val file: VirtualFile, val stamp: Snapshot?, val diagnostics: List<CheckDiagnostic>)
    private data class Check(val job: Job, val changed: MutableSet<Path>)

    // The annotator reads on background threads. VFS events, saves and publication run on the EDT.
    private val findings = ConcurrentHashMap<Path, Findings>()
    private val running = mutableMapOf<List<Path>, Check>()
    private var lastFailure: String? = null

    init {
        project.messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                if (running.isEmpty() && findings.isEmpty()) return
                for (event in events) {
                    if (event.fileSystem != LocalFileSystem.getInstance()) continue
                    val paths = when (event) {
                        is VFileMoveEvent -> listOf(event.oldPath, event.newPath)
                        is VFilePropertyChangeEvent -> if (event.propertyName == VirtualFile.PROP_NAME)
                            listOf(event.oldPath, event.newPath) else continue
                        else -> listOf(event.path)
                    }
                    val directory = event is VFileCreateEvent && event.isDirectory || event.file?.isDirectory == true
                    for (value in paths) {
                        val path = Path.of(value)
                        for (check in running.values) check.changed.add(path)
                        if (directory) findings.keys.removeIf { it.startsWith(path) } else findings.remove(path)
                    }
                }
            }
        })
    }

    override fun dispose() {}

    internal fun diagnostics(file: VirtualFile, document: Document): List<CheckDiagnostic> {
        if (!file.isValid || !file.isInLocalFileSystem) return emptyList()
        val result = findings[file.toNioPath()] ?: return emptyList()
        if (result.file != file || FileDocumentManager.getInstance().isDocumentUnsaved(document)) return emptyList()
        return if (result.stamp == null || result.stamp == stamp(file, document)) result.diagnostics else emptyList()
    }

    private fun stamp(file: VirtualFile, document: Document) = Snapshot(document.modificationStamp, file.modificationStamp)

    internal fun saved(
        file: VirtualFile,
        execute: suspend (GeneralCommandLine) -> ProcessOutput = ::runCheck,
    ): Job? {
        val settings = project.service<HglTestSettings>().state
        if (!settings.checkOnSave || !TrustedProjects.isProjectTrusted(project)) return null
        val directory = project.basePath?.let(Path::of) ?: return null
        val build = try { project.buildSettings() } catch (error: IllegalArgumentException) {
            warn(error.localizedMessage)
            return null
        }
        val roots = try {
            build.programRootsForTests.map { directory.resolve(it).normalize() }.ifEmpty { listOf(file.toNioPath()) }
        } catch (e: IllegalArgumentException) {
            warn(e.message ?: "Invalid HGL source root")
            return null
        }
        if (!inRoots(file, roots)) return null
        running.remove(roots)?.job?.cancel()
        val executable = build.compiler
        val documents = FileDocumentManager.getInstance()
        val openFiles = FileEditorManager.getInstance(project).openFiles.toSet() + file
        val targets = openFiles.filter { it.isLocalHgl && inRoots(it, roots) }.mapNotNull { target ->
            val document = documents.getCachedDocument(target) ?: return@mapNotNull null
            if (documents.isDocumentUnsaved(document)) return@mapNotNull null
            target to stamp(target, document)
        }.toMap()

        // Save All can report every file in one set of roots. Only its latest check is useful.
        val changed = mutableSetOf<Path>()
        val job = scope.launch(Dispatchers.EDT) {
            delay(150)
            val result = try {
                checkRoots(directory, roots, executable, execute).also { lastFailure = null }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                warn(e.message ?: "Invalid hgl check output")
                emptyMap()
            }
            publish(roots, targets, changed, result)
        }
        val check = Check(job, changed)
        running[roots] = check
        job.invokeOnCompletion {
            scope.launch(Dispatchers.EDT) { running.remove(roots, check) }
        }
        return job
    }

    private fun inRoots(file: VirtualFile, roots: List<Path>) = roots.any { file.toNioPath().startsWith(it) }

    private fun publish(
        roots: List<Path>,
        targets: Map<VirtualFile, Snapshot>,
        changed: Set<Path>,
        report: Map<Path, List<CheckDiagnostic>>,
    ) {
        val documents = FileDocumentManager.getInstance()
        // Replace the whole report for these roots, including findings on files still closed.
        val paths = report.keys + findings.keys.filter { path -> roots.any(path::startsWith) }
        for (path in paths) {
            val current = report[path]?.let { diagnostics ->
                val file = LocalFileSystem.getInstance().findFileByNioFile(path) ?: return@let null
                if (generateSequence(path) { it.parent }.any { it in changed }) return@let null
                val document = documents.getCachedDocument(file)
                if (document != null && documents.isDocumentUnsaved(document)) return@let null
                val expected = targets[file]
                if (expected != null && (document == null || stamp(file, document) != expected)) return@let null
                Findings(file, expected, diagnostics)
            }
            val previous = if (current == null) findings.remove(path) else findings.put(path, current)
            if (current != previous) {
                val file = (current ?: previous)!!.file
                if (file.isValid && documents.getCachedDocument(file) != null) refresh(file)
            }
        }
    }

    internal fun reset() {
        running.values.toList().forEach { it.job.cancel() }
        running.clear()
        lastFailure = null
        val affected = findings.values.map { it.file }
        findings.clear()
        affected.forEach(::refresh)
    }

    private fun refresh(file: VirtualFile) {
        if (!file.isValid) return
        PsiManager.getInstance(project).findFile(file)?.let { DaemonCodeAnalyzer.getInstance(project).restart(it, this) }
    }

    private fun warn(message: String) {
        if (message == lastFailure) return
        lastFailure = message
        NotificationGroupManager.getInstance().getNotificationGroup("HGL compiler")
            .createNotification("HGL check on save failed", StringUtil.escapeXmlEntities(message), NotificationType.WARNING)
            .notify(project)
    }
}

private suspend fun checkRoots(
    directory: Path,
    roots: List<Path>,
    executable: String,
    execute: suspend (GeneralCommandLine) -> ProcessOutput,
): Map<Path, List<CheckDiagnostic>> = withContext(Dispatchers.IO) {
    val command = hglCommandLine(executable).withParameters("check", "--json", "--")
        .withWorkDirectory(directory.toFile()).withParameters(roots.map(Path::toString))
        .withCharset(Charsets.UTF_8)
    val output = execute(command)
    if (output.exitCode !in 0..1) {
        throw ExecutionException(output.stderr.trim().ifEmpty { "hgl check exited ${output.exitCode}" })
    }
    parseCheckReport(output.stdout, directory)
}

/** Cancellation stops the compiler and discards its buffered output. */
internal suspend fun runCheck(command: GeneralCommandLine): ProcessOutput {
    val handler = OSProcessHandler(command)
    return suspendCancellableCoroutine { continuation ->
        val output = ProcessOutput()
        handler.addProcessListener(object : CapturingProcessAdapter(output) {
            override fun processTerminated(event: ProcessEvent) {
                super.processTerminated(event)
                continuation.resume(output)
            }
        })
        continuation.invokeOnCancellation { handler.destroyProcess() }
        handler.startNotify()
    }
}
