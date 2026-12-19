package io.github.hhenson.hgl.project

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import io.github.hhenson.hgl.diagnostics.HglCheckService
import io.github.hhenson.hgl.run.HglTestSettings
import io.github.hhenson.hgl.run.buildSettings
import io.github.hhenson.hgl.run.sharedDefaults
import java.io.IOException
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * The HGL source roots are `build.sourceRoots` in hgl.json, the list Run, Build and the check on save
 * already read. Marking, unmarking and the run notification edit that list and keep no copy of it.
 */
internal object HglSourceRoots {
    fun base(project: Project): Path? = project.basePath?.let(Path::of)

    /** A root as it is written in hgl.json: relative to the project with `/`, `.` for the project itself. */
    fun spell(base: Path, path: Path): String {
        val normal = path.normalize()
        if (!normal.startsWith(base)) return normal.toString().replace('\\', '/')
        return base.relativize(normal).joinToString("/") { it.toString() }.ifEmpty { "." }
    }

    fun resolve(base: Path, root: String): Path = base.resolve(root).normalize()

    /** The configured source roots, or none when hgl.json cannot be read. */
    fun configured(project: Project): List<String> =
        try { project.buildSettings().sourceRoots } catch (_: IllegalArgumentException) { emptyList() } catch (_: IOException) { emptyList() }

    fun isMarked(project: Project, directory: Path): Boolean {
        val base = base(project) ?: return false
        val target = directory.normalize()
        return configured(project).any { try { resolve(base, it) == target } catch (_: InvalidPathException) { false } }
    }

    fun mark(project: Project, directory: Path) = mark(project, listOf(directory))

    fun unmark(project: Project, directory: Path) = unmark(project, listOf(directory))

    /** One edit of hgl.json, so one write, one undo step and one reset of the check. */
    fun mark(project: Project, directories: List<Path>) = edit(project) { build, base ->
        var roots = build.sourceRoots
        for (target in directories.map(Path::normalize)) {
            if (roots.none { resolve(base, it) == target }) roots = roots + spell(base, target)
        }
        build.copy(sourceRoots = roots)
    }

    fun unmark(project: Project, directories: List<Path>) = edit(project) { build, base ->
        val targets = directories.map(Path::normalize).toSet()
        build.copy(sourceRoots = build.sourceRoots.filterNot { resolve(base, it) in targets })
    }

    /** Runs [change] and tells the user, in a notification, when hgl.json cannot be read or written. */
    fun edited(project: Project, change: () -> Unit) {
        try {
            change()
        } catch (error: IllegalArgumentException) {
            report(project, error)
        } catch (error: IOException) {
            report(project, error)
        }
    }

    private fun report(project: Project, error: Exception) {
        val text = error.localizedMessage?.takeIf { it.isNotBlank() } ?: "Cannot save ${HglBuildFile.NAME}."
        NotificationGroupManager.getInstance().getNotificationGroup("HGL compiler")
            .createNotification(StringUtil.escapeXmlEntities(text), NotificationType.ERROR).notify(project)
    }

    /** Throws IllegalArgumentException with a message for the user when hgl.json cannot be read or saved. */
    private fun edit(project: Project, change: (HglBuild, Path) -> HglBuild) {
        val base = requireNotNull(base(project)) { "The project needs a directory." }
        val file = project.service<HglBuildFile>()
        val previous = file.read()
        val current = previous ?: project.service<HglTestSettings>().state.sharedDefaults()
        val updated = change(current, base)
        if (updated == current) return
        file.save(updated, previous)
        project.getServiceIfCreated(HglCheckService::class.java)?.reset()
    }
}
