package io.github.hhenson.hgl.project

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.ide.projectView.ProjectView
import com.intellij.ide.projectView.ProjectViewNode
import com.intellij.ide.projectView.ProjectViewNodeDecorator
import com.intellij.ide.projectView.PresentationData
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import io.github.hhenson.hgl.HglIcons
import java.nio.file.InvalidPathException
import java.nio.file.Path

/** The project's local directories in the selection, or empty when anything else is selected. */
private fun selectedDirectories(event: AnActionEvent): List<Path> {
    val project = event.project ?: return emptyList()
    val base = HglSourceRoots.base(project) ?: return emptyList()
    val files = event.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY) ?: return emptyList()
    val directories = files.map { directory(it) ?: return emptyList() }
    return directories.takeIf { all -> all.isNotEmpty() && all.all { it.startsWith(base) } }.orEmpty()
}

private fun directory(file: VirtualFile): Path? = if (file.isDirectory && file.isInLocalFileSystem) file.toNioPath().normalize() else null

/** Mark Directory as > HGL Source Root adds the folder to `build.sourceRoots` in hgl.json. */
class HglMarkSourceRootAction : HglSourceRootAction(mark = true)

/** Mark Directory as > Unmark HGL Source Root removes it again. */
class HglUnmarkSourceRootAction : HglSourceRootAction(mark = false)

abstract class HglSourceRootAction(private val mark: Boolean) : AnAction(), DumbAware {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        val project = event.project
        if (project == null || applicable(project, selectedDirectories(event)).isEmpty()) {
            event.presentation.isVisible = false
            event.presentation.isEnabled = false
            return
        }
        event.presentation.isVisible = true
        event.presentation.isEnabled = TrustedProjects.isProjectTrusted(project)
    }

    // The directories the action changes: unmarked ones to mark, marked ones to unmark.
    private fun applicable(project: Project, directories: List<Path>) =
        directories.filter { HglSourceRoots.isMarked(project, it) != mark }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        if (!TrustedProjects.isProjectTrusted(project)) return
        HglSourceRoots.edited(project) {
            val paths = applicable(project, selectedDirectories(event))
            if (mark) HglSourceRoots.mark(project, paths) else HglSourceRoots.unmark(project, paths)
        }
    }
}

/** Gives a folder that is an HGL source root its own icon in the Project view. */
class HglSourceRootDecorator : ProjectViewNodeDecorator {
    override fun decorate(node: ProjectViewNode<*>, data: PresentationData) {
        val project = node.project ?: return
        val path = node.virtualFile?.let(::directory) ?: return
        if (HglSourceRoots.isMarked(project, path)) data.setIcon(HglIcons.SOURCE_ROOT)
    }
}

/** The Project view reads hgl.json through the decorator, so it redraws when the file changes, from any editor. */
class HglBuildFileListener : BulkFileListener {
    override fun after(events: List<VFileEvent>) {
        // Only a real file can be hgl.json; an in-memory or archive event never touches a project.
        if (events.none { it.fileSystem.protocol == "file" }) return
        for (project in ProjectManager.getInstance().openProjects) {
            if (project.isDisposed) continue
            val expected = HglSourceRoots.base(project)?.resolve(HglBuildFile.NAME)?.normalize() ?: continue
            if (!touches(events, expected)) continue
            ApplicationManager.getApplication().invokeLater {
                if (!project.isDisposed) ProjectView.getInstance(project).refresh()
            }
        }
    }

    internal companion object {
        // A rename or move leaves hgl.json at its old path as well as its new one.
        private fun paths(event: VFileEvent): List<String> = when (event) {
            is VFilePropertyChangeEvent -> listOf(event.oldPath, event.newPath)
            is VFileMoveEvent -> listOf(event.oldPath, event.newPath)
            else -> listOf(event.path)
        }

        fun touches(events: List<VFileEvent>, file: Path): Boolean = events.filter { it.fileSystem.protocol == "file" }
            .flatMap { paths(it) + it.path }
            .any { try { Path.of(it).normalize() == file } catch (_: InvalidPathException) { false } }
    }
}
