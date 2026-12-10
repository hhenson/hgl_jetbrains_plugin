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
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import com.intellij.psi.PsiManager
import io.github.hhenson.hgl.HglFileType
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
    private data class Findings(val stamp: Snapshot?, val diagnostics: List<CheckDiagnostic>)
    private data class Check(val job: Job, val changed: MutableSet<VirtualFile>)

    // The annotator reads on background threads. VFS events, saves and publication run on the EDT.
    private val findings = ConcurrentHashMap<VirtualFile, Findings>()
    private val running = mutableMapOf<List<Path>, Check>()
    private var lastFailure: String? = null

    init {
        project.messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun before(events: List<VFileEvent>) {
                if (running.isEmpty() && findings.isEmpty()) return
                for (event in events) {
                    if (event.fileSystem != LocalFileSystem.getInstance()) continue
                    when (event) {
                        is VFileContentChangeEvent, is VFileDeleteEvent, is VFileMoveEvent -> Unit
                        is VFilePropertyChangeEvent -> if (event.propertyName != VirtualFile.PROP_NAME &&
                            event.propertyName != VirtualFile.PROP_SYMLINK_TARGET) continue
                        else -> continue
                    }
                    val file = event.file ?: continue
                    for (check in running.values) check.changed.add(file)
                    if (file.isDirectory) findings.keys.removeIf { VfsUtilCore.isAncestor(file, it, false) }
                    else findings.remove(file)
                }
            }
        })
    }

    override fun dispose() {}

    internal fun diagnostics(file: VirtualFile, document: Document): List<CheckDiagnostic> {
        if (!file.isValid || !file.isInLocalFileSystem) return emptyList()
        val result = findings[file] ?: return emptyList()
        if (FileDocumentManager.getInstance().isDocumentUnsaved(document)) return emptyList()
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
        val sourceRoots = roots.mapNotNull(LocalFileSystem.getInstance()::findFileByNioFile)
        if (!inRoots(file, sourceRoots)) return null
        running.remove(roots)?.job?.cancel()
        val executable = build.compiler
        val documents = FileDocumentManager.getInstance()
        val openFiles = FileEditorManager.getInstance(project).openFiles.toSet() + file
        val targets = openFiles.filter { it.isLocalHgl && inRoots(it, sourceRoots) }.mapNotNull { target ->
            val document = documents.getCachedDocument(target) ?: return@mapNotNull null
            if (documents.isDocumentUnsaved(document)) return@mapNotNull null
            target to stamp(target, document)
        }.toMap()

        // Save All can report every file in one set of roots. Only its latest check is useful.
        val changed = mutableSetOf<VirtualFile>()
        val job = scope.launch(Dispatchers.EDT) {
            delay(150)
            val result = try {
                checkRoots(directory, roots, sourceRoots, executable, execute).also { lastFailure = null }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                warn(e.message ?: "Invalid hgl check output")
                emptyMap()
            }
            publish(sourceRoots, targets, changed, result)
        }
        val check = Check(job, changed)
        running[roots] = check
        job.invokeOnCompletion {
            scope.launch(Dispatchers.EDT) { running.remove(roots, check) }
        }
        return job
    }

    private fun inRoots(file: VirtualFile, roots: List<VirtualFile>) = roots.any { VfsUtilCore.isAncestor(it, file, false) }

    private fun publish(
        roots: List<VirtualFile>,
        targets: Map<VirtualFile, Snapshot>,
        changed: Set<VirtualFile>,
        report: Map<VirtualFile, List<CheckDiagnostic>>,
    ) {
        val documents = FileDocumentManager.getInstance()
        // Replace the whole report for these roots, including findings on files still closed.
        val files = report.keys + findings.keys.filter { inRoots(it, roots) }
        for (file in files) {
            val current = report[file]?.let { diagnostics ->
                if (!file.isValid || generateSequence(file) { it.parent }.any { it in changed }) return@let null
                val document = documents.getCachedDocument(file)
                if (document != null && documents.isDocumentUnsaved(document)) return@let null
                val expected = targets[file]
                if (expected != null && (document == null || stamp(file, document) != expected)) return@let null
                Findings(expected, diagnostics)
            }
            val previous = if (current == null) findings.remove(file) else findings.put(file, current)
            if (current != previous && file.isValid && documents.getCachedDocument(file) != null) refresh(file)
        }
    }

    internal fun reset() {
        running.values.toList().forEach { it.job.cancel() }
        running.clear()
        lastFailure = null
        val affected = findings.keys.toList()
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
    sourceRoots: List<VirtualFile>,
    executable: String,
    execute: suspend (GeneralCommandLine) -> ProcessOutput,
): Map<VirtualFile, List<CheckDiagnostic>> = withContext(Dispatchers.IO) {
    val command = hglCommandLine(executable).withParameters("check", "--json", "--")
        .withWorkDirectory(directory.toFile()).withParameters(roots.map(Path::toString))
        .withCharset(Charsets.UTF_8)
    // A refresh can omit changes to children the VFS has never seen. Observe source
    // identities and versions before launching the compiler, including unindexed roots.
    val versions = readAction {
        buildMap<VirtualFile, Long> {
            for (root in sourceRoots) {
                if (!root.isValid) continue
                VfsUtilCore.iterateChildrenRecursively(root, null) { file ->
                    if (!file.isDirectory && (file == root || file.extension.equals(HglFileType.EXTENSION, ignoreCase = true))) {
                        put(file, file.modificationStamp)
                    }
                    true
                }
            }
        }
    }
    val output = execute(command)
    if (output.exitCode !in 0..1) {
        throw ExecutionException(output.stderr.trim().ifEmpty { "hgl check exited ${output.exitCode}" })
    }
    val report = parseCheckReport(output.stdout, directory)
    readAction {
        val byFile = mutableMapOf<VirtualFile, MutableList<CheckDiagnostic>>()
        for ((path, diagnostics) in report) {
            val file = LocalFileSystem.getInstance().findFileByNioFile(path) ?: continue
            if (versions[file] == file.modificationStamp) byFile.getOrPut(file) { mutableListOf() }.addAll(diagnostics)
        }
        byFile
    }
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
