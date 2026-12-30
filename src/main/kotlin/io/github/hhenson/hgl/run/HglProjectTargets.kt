package io.github.hhenson.hgl.run

import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.psi.search.FileTypeIndex
import com.intellij.psi.search.GlobalSearchScope
import io.github.hhenson.hgl.HglFileType
import io.github.hhenson.hgl.project.HglBuildFile
import io.github.hhenson.hgl.reference.HglModuleIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import java.io.IOException
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.Files
import java.nio.file.Path

internal class HglTargetsStartup : ProjectActivity {
    override suspend fun execute(project: Project) = project.service<HglProjectTargets>().start()
}

/** Publish HGL source declarations as native Run/Debug configurations. */
@Service(Service.Level.PROJECT)
internal class HglProjectTargets(private val project: Project, private val coroutineScope: CoroutineScope) : Disposable {
    private data class Catalog(val applications: Set<String>, val modules: Map<String, List<String>>)
    private var started = false
    private var rescan = true
    private val edited = mutableSetOf<Path>()
    @Volatile private var watchedRoots = emptyList<Path>()
    private val changes = MutableStateFlow(0L)
    private val headers = mutableMapOf<Path, HglModuleIndex.Companion.Header?>()
    @Volatile private var catalogVersion = -1L
    @Volatile private var catalog = Catalog(emptySet(), emptyMap())

    override fun dispose() {}

    @get:TestOnly
    val isCurrent get() = catalogVersion == changes.value

    @get:TestOnly
    @set:TestOnly
    @Volatile
    var refreshGate: Deferred<Unit>? = null

    /** Discovery cycles that could not read the build settings. */
    @get:TestOnly
    @Volatile var failedReads = 0
        private set

    fun start() {
        if (started) return
        val base = project.basePath?.let(Path::of) ?: return
        started = true
        watchedRoots = listOf(base)
        val config = base.resolve(HglBuildFile.NAME)
        project.messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                var changed = false
                synchronized(edited) {
                    for (event in events) {
                        if (event.fileSystem.protocol != "file") continue
                        val paths = when (event) {
                            is VFileMoveEvent -> listOf(event.oldPath, event.newPath)
                            is VFilePropertyChangeEvent -> if (event.propertyName == VirtualFile.PROP_NAME)
                                listOf(event.oldPath, event.newPath) else continue
                            else -> listOf(event.path)
                        }
                        val directory = event.file?.isDirectory == true || event is VFileCreateEvent && event.isDirectory
                        for (value in paths) {
                            val path = Path.of(value)
                            if (path == config) rescan = true
                            else if (directory && watchedRoots.any { path.startsWith(it) || it.startsWith(path) }) rescan = true
                            else if (value.endsWith(".hgl") && watchedRoots.any(path::startsWith)) {
                                if (event is VFileContentChangeEvent) edited.add(path) else rescan = true
                            } else continue
                            changed = true
                        }
                    }
                }
                if (changed) changes.update { it + 1 }
            }
        })
        coroutineScope.launch {
            var appRoots = emptyList<Path>()
            var caseRoots = emptyList<Path>()
            var installed = false
            changes.collect { revision ->
                val gate = refreshGate
                if (gate == null) delay(150) else gate.await()
                // A project closed in the meantime has no run configurations to keep.
                if (project.isDisposed) return@collect
                val (full, paths) = synchronized(edited) {
                    (rescan to edited.toList()).also { rescan = false; edited.clear() }
                }
                // A cycle that stops on a closed project leaves its changes pending and the catalog not current.
                fun abandon() = synchronized(edited) { if (full) rescan = true; edited.addAll(paths) }
                val next = if (full) {
                    // The disposal check and the read are one read action.
                    val build = try { readAction { if (project.isDisposed) null else project.buildSettings() } }
                        catch (_: IllegalArgumentException) {
                            // Unreadable or invalid settings: keep the rescan for the next change.
                            abandon()
                            failedReads++
                            return@collect
                        }
                    if (build == null) {
                        abandon()
                        return@collect
                    }
                    appRoots = build.sourceRoots.map { base.resolve(it).normalize() }
                    caseRoots = build.caseRoots.map { base.resolve(it).normalize() }
                    val roots = build.programRootsForTests
                    watchedRoots = roots.map { base.resolve(it).normalize() }.ifEmpty { listOf(base) }
                    val files = sourceFiles(roots, base)
                    withContext(Dispatchers.IO) {
                        headers.keys.retainAll(files)
                        files.forEach(::readHeader)
                        snapshot(appRoots, caseRoots)
                    }
                } else withContext(Dispatchers.IO) {
                    // A body edit reads only that file and leaves RunManager untouched.
                    var changed = false
                    for (path in paths) if (path in headers && readHeader(path)) changed = true
                    if (changed) snapshot(appRoots, caseRoots) else null
                }
                if (next != null && (!installed || next != catalog)) {
                    val done = withContext(Dispatchers.EDT) { !project.isDisposed && run { install(next); true } }
                    if (!done) {
                        abandon()
                        return@collect
                    }
                    installed = true
                }
                catalogVersion = revision
            }
        }
    }

    private suspend fun sourceFiles(roots: List<String>, base: Path): Set<Path> {
        if (roots.isEmpty()) return smartReadAction(project) {
            FileTypeIndex.getFiles(HglFileType, GlobalSearchScope.projectScope(project))
                .filter { it.isInLocalFileSystem }.map { it.toNioPath() }.filter { it.startsWith(base) }.toSet()
        }
        return withContext(Dispatchers.IO) { filesUnder(roots.map { base.resolve(it).normalize() }) }
    }

    private fun filesUnder(roots: Collection<Path>, checkCanceled: () -> Unit = {}): Set<Path> = buildSet {
        check(!ApplicationManager.getApplication().isDispatchThread) { "The source tree is not walked on the UI thread." }
        val visitor = object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                checkCanceled()
                if (attrs.isRegularFile && file.fileName.toString().endsWith(".hgl")) add(file)
                return FileVisitResult.CONTINUE
            }
            override fun visitFileFailed(file: Path, exc: IOException) = FileVisitResult.CONTINUE
            override fun postVisitDirectory(dir: Path, exc: IOException?) = FileVisitResult.CONTINUE
        }
        for (root in roots.distinct()) {
            Files.walkFileTree(root, setOf(FileVisitOption.FOLLOW_LINKS), Int.MAX_VALUE, visitor)
        }
    }

    private fun header(file: Path) = try { HglModuleIndex.headerOf(Files.readString(file)) } catch (_: IOException) { null }

    private fun readHeader(file: Path): Boolean {
        val next = header(file)
        return headers.put(file, next) != next
    }

    private fun snapshot(appRoots: List<Path>, caseRoots: List<Path>): Catalog {
        val applications = sortedSetOf<String>()
        val modules = sortedMapOf<String, MutableList<String>>()
        for ((file, header) in headers.toSortedMap()) {
            if (header == null) continue
            if (header.application) {
                if ((appRoots.isEmpty() && caseRoots.isEmpty()) || appRoots.any(file::startsWith)) applications.add(header.name)
            } else if (caseRoots.isEmpty() || caseRoots.any(file::startsWith)) {
                modules.getOrPut(header.name) { mutableListOf() }.add(file.toString())
            }
        }
        return Catalog(applications, modules)
    }

    fun moduleSources(name: String, roots: Collection<Path>): List<String> {
        // Run can be clicked immediately after Save or before project startup completes.
        val paths = if (catalogVersion == changes.value) catalog.modules[name].orEmpty() else readModuleParts(name, roots)
        if (paths.isEmpty()) throw RuntimeConfigurationError("Module $name is absent from the HGL source roots.")
        return paths
    }

    /**
     * A Run builds its command on the UI thread, so the walk and the reads go to a background thread while a
     * cancellable progress dialog keeps the IDE painting. The debug runner is in the background already.
     */
    private fun readModuleParts(name: String, roots: Collection<Path>): List<String> =
        if (!ApplicationManager.getApplication().isDispatchThread) moduleParts(name, roots, ProgressManager::checkCanceled)
        else runWithModalProgressBlocking(project, "Finding the files of HGL module $name") {
            withContext(Dispatchers.IO) { moduleParts(name, roots) { ensureActive() } }
        }

    private fun moduleParts(name: String, roots: Collection<Path>, checkCanceled: () -> Unit): List<String> {
        // With no configured roots, select from the same project scope as the catalog.
        val files = roots.ifEmpty { listOf(Path.of(requireNotNull(project.basePath))) }
        val parts = filesUnder(files, checkCanceled).filter { file ->
            checkCanceled()
            header(file)?.let { !it.application && it.name == name } == true
        }
        return (if (roots.isEmpty()) inProjectScope(parts) else parts).sorted().map(Path::toString)
    }

    /** A file the IDE has not seen yet takes the answer of its nearest known folder. */
    private fun inProjectScope(files: List<Path>): List<Path> = runReadActionBlocking {
        val scope = GlobalSearchScope.projectScope(project)
        val fileSystem = LocalFileSystem.getInstance()
        files.filter { file ->
            val known = generateSequence(file) { it.parent }.firstNotNullOfOrNull(fileSystem::findFileByNioFile)
            known != null && scope.contains(known)
        }
    }

    private fun install(next: Catalog) {
        catalog = next
        val manager = RunManager.getInstance(project)
        val desired = buildMap<String, Pair<String, Boolean>> {
            for (name in next.applications) put("application:$name", name to false)
            if (next.modules.isNotEmpty()) for (name in listOf("") + next.modules.keys) {
                put("test:$name", name to false)
                put("integration:$name", name to true)
            }
        }
        val retained = mutableSetOf<String>()
        for (settings in manager.allSettings) {
            val key = discoveredKey(settings) ?: continue
            if (key in desired) retained.add(key) else manager.removeConfiguration(settings)
        }
        for ((key, target) in desired) {
            if (key in retained) continue
            val (name, integration) = target
            val application = key.startsWith("application:")
            val type = if (application) ConfigurationTypeUtil.findConfigurationType(HglApplicationType::class.java)
                else ConfigurationTypeUtil.findConfigurationType(HglScopedTestType::class.java)
            val title = when {
                application -> name
                name.isEmpty() -> if (integration) "All HGL Integration Tests" else "All HGL Tests"
                integration -> "$name — Integration Tests"
                else -> "$name — Tests"
            }
            val settings = manager.createConfiguration(manager.suggestUniqueName(title, type), type)
            settings.storeInLocalWorkspace()
            when (val config = settings.configuration) {
                is HglRunConfiguration -> {
                    config.discoveredId = "$key|${settings.uniqueID}"
                    config.selector = name
                    config.sourcePath = "."
                }
                is HglScopedTestConfiguration -> {
                    config.discoveredId = "$key|${settings.uniqueID}"
                    config.moduleName = name
                    config.allModules = name.isEmpty()
                    config.testPath = "."
                    config.integrationOnly = integration
                }
            }
            settings.folderName = if (application) "HGL Applications" else "HGL Tests"
            manager.addConfiguration(settings)
        }
    }

    // Only retire entries created by discovery. Copies, renamed or retargeted entries, and shared
    // configurations belong to the user, even if another declaration later takes the same name.
    private fun discoveredKey(settings: RunnerAndConfigurationSettings): String? {
        if (settings.isShared) return null
        val (key, id) = when (val config = settings.configuration) {
            is HglRunConfiguration -> {
                if (config.type !is HglApplicationType || config.sourcePath != "." || config.extraRoot.isNotEmpty()) return null
                "application:${config.selector}" to config.discoveredId
            }
            is HglScopedTestConfiguration -> {
                if (config.testPath != "." || config.allModules != config.moduleName.isEmpty() || config.extraRoot.isNotEmpty()) return null
                val kind = if (config.integrationOnly) "integration" else "test"
                "$kind:${config.moduleName}" to config.discoveredId
            }
            else -> return null
        }
        return key.takeIf { id == "$key|${settings.uniqueID}" }
    }
}
