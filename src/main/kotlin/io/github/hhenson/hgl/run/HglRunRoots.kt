package io.github.hhenson.hgl.run

import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.LocalFileSystem
import io.github.hhenson.hgl.HglFileType
import io.github.hhenson.hgl.project.HglSourceRoots
import io.github.hhenson.hgl.reference.HglModuleIndex
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/** What a run does about the folder of its file. */
internal sealed interface HglRootPlan {
    /** The configured roots reach the file, or the run names no file to check. */
    data object Covered : HglRootPlan

    /** The run passes this folder, written relative to the project, together with the configured roots. */
    data class Added(val root: String) : HglRootPlan

    /** No folder holds the file's module tree. */
    data class Refused(val message: String) : HglRootPlan
}

internal object HglRunRoots {
    /**
     * Decides how a run reaches [file]. [configured] are the roots the run would pass. [recorded] is the extra
     * root the configuration kept or the user wrote: it must be a folder in the project. For a file the roots miss
     * it applies while it still holds the file; for a run that names no file, a folder or `.` it applies unless a
     * configured root already holds it. Without configured roots a file is the program itself, as before.
     */
    fun plan(project: Project, configured: List<String>, file: String, recorded: String): HglRootPlan {
        val base = HglSourceRoots.base(project) ?: return HglRootPlan.Covered
        val roots = try { configured.map { HglSourceRoots.resolve(base, it) } } catch (_: InvalidPathException) { return HglRootPlan.Covered }
        val kept = recorded.takeIf { it.isNotBlank() }?.let {
            try { HglSourceRoots.resolve(base, it) } catch (_: InvalidPathException) { null }
        }?.takeIf { Files.isDirectory(it) && it.startsWith(base) }
        val path = file.takeIf { it.isNotBlank() }?.let {
            try { HglSourceRoots.resolve(base, it) } catch (_: InvalidPathException) { null }
        }
        // A folder is its own tree, and a file that is gone fails as before.
        if (path == null || !Files.isRegularFile(path)) {
            if (kept == null || roots.any { kept.startsWith(it) }) return HglRootPlan.Covered
            return HglRootPlan.Added(HglSourceRoots.spell(base, kept))
        }
        if (configured.isEmpty() || roots.any { path.startsWith(it) }) return HglRootPlan.Covered
        val root = kept?.takeIf { path.startsWith(it) } ?: HglEnclosingRoot.find(base, path)
            ?: return HglRootPlan.Refused(refusal(base, path))
        return HglRootPlan.Added(HglSourceRoots.spell(base, root))
    }

    private fun refusal(base: Path, path: Path): String {
        val name = HglSourceRoots.spell(base, path)
        return "$name is outside the HGL source roots and no enclosing folder holds its module tree: " +
            "the module path in its header does not match where the file is. " +
            "Mark its folder as an HGL source root in the Project view or in Settings | Build, Execution, Deployment | HGL."
    }
}

/**
 * The folder a file's module path is relative to, as New > HGL File and the project starter write it:
 * the directories under the root and then the file name, joined with dots. A part file sits in its
 * module's directory under any name, and an application path may name its module and then the file.
 */
internal object HglEnclosingRoot {
    fun find(base: Path, file: Path): Path? {
        val header = try {
            HglModuleIndex.headerOf(text(file))
        } catch (_: IOException) {
            null // unreadable or not text: the compiler reports it
        } ?: return null
        val root = layoutRoot(base, file, header.name.split('.'), header.part, header.application) ?: return null
        return root.takeIf { it.startsWith(base) && file.startsWith(it) }
    }

    /** The editor's text when the file has unsaved edits, since the click that starts a run comes before the save. */
    private fun text(file: Path): CharSequence {
        val open = runReadActionBlocking {
            LocalFileSystem.getInstance().findFileByNioFile(file)?.let { FileDocumentManager.getInstance().getCachedDocument(it)?.text }
        }
        return open ?: Files.readString(file)
    }

    private fun layoutRoot(base: Path, file: Path, segments: List<String>, part: Boolean, application: Boolean): Path? {
        val parent = file.parent ?: return null
        val stem = file.fileName.toString().removeSuffix(".${HglFileType.EXTENSION}")
        val named = if (stem == segments.last()) strip(base, parent, segments.dropLast(1)) else null
        if (part) return strip(base, parent, segments) ?: named
        if (named != null || !application) return named
        // `application demo.main` in main.hgl beside `module demo`: the root holds the module the path starts with.
        val module = segments.dropLast(1)
        if (module.isEmpty()) return null
        val relative = module.joinToString("/")
        return generateSequence(parent) { it.parent }.takeWhile { it.startsWith(base) }.firstOrNull {
            Files.isRegularFile(it.resolve("$relative.${HglFileType.EXTENSION}")) || Files.isDirectory(it.resolve(relative))
        }
    }

    /**
     * [directory] without the trailing [names], or null when it does not end with them. Only the folders
     * under [base] are matched, so a project folder named like its module is not taken for the module's.
     */
    private fun strip(base: Path, directory: Path, names: List<String>): Path? {
        if (!directory.startsWith(base)) return null
        val own = base.relativize(directory).map { it.toString() }.filter { it.isNotEmpty() }
        if (own.size < names.size || own.takeLast(names.size) != names) return null
        var root: Path = directory
        repeat(names.size) { root = root.parent ?: return null }
        return root
    }
}

internal object HglExtraRootNotice {
    /** "examples/ added to this run. Add it to the project's HGL source roots?" */
    fun create(project: Project, root: String): Notification {
        val label = StringUtil.escapeXmlEntities(if (root == ".") "./" else root.trimEnd('/') + "/")
        return NotificationGroupManager.getInstance().getNotificationGroup("HGL compiler")
            .createNotification("$label added to this run. Add it to the project's HGL source roots?", NotificationType.INFORMATION)
            .addAction(NotificationAction.createSimpleExpiring("Add to HGL Source Roots") { add(project, root) })
    }

    fun show(project: Project, root: String) = create(project, root).notify(project)

    private fun add(project: Project, root: String) {
        val base = HglSourceRoots.base(project) ?: return
        HglSourceRoots.edited(project) { HglSourceRoots.mark(project, listOf(HglSourceRoots.resolve(base, root))) }
    }
}
