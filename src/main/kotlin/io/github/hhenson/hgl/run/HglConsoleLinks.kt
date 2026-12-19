package io.github.hhenson.hgl.run

import com.intellij.execution.filters.ConsoleFilterProvider
import com.intellij.execution.filters.Filter
import com.intellij.execution.filters.HyperlinkInfo
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.LocalFileSystem
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * Compiler locations in console text. The compiler's renderer starts each file's excerpt with
 * `<gutter>┌─ <path>:<line>:<column>`; the gutter is only leading space, however wide the line numbers
 * grow. A label in the primary file has no location of its own, so only a label in another file adds one.
 * The path runs to the last two numbers, and the line has nothing after them.
 */
private val diagnosticLocation = Regex("""^\s*┌─ (.+):(\d+):(\d+)\s*$""")

/** `hgl test` prints these four-space details under a case: an unmet or unexpected diagnostic, then a runtime failure. */
private val reportedLocation = Regex("""^ {4}reported \S+ at (.+):(\d+):(\d+), not expected""")
private val expectedLocation = Regex("""^ {4}expected \S+ on line (\d+) of (.+): not reported\s*$""")
private val positionedLocation = Regex("""^ {4}(.+?):(\d+):(\d+): """)

/** An error is `category/code`, a warning its code, so another tool's `error[E0308]` keeps its own look. */
private val errorHeading = Regex("""^error\[[a-z][a-z0-9_]*/[A-Za-z0-9_.-]+]""")
private val warningHeading = Regex("""^warning\[[a-z][A-Za-z0-9_.-]*]""")

/** A written path with its one-based line and column, and the span `path:line:column` covers in the console line. */
internal data class HglWrittenLocation(val path: String, val line: Int, val column: Int, val start: Int, val end: Int)

internal fun findWrittenLocation(line: String): HglWrittenLocation? {
    // A number too large for a line or column is no position: leave the text alone.
    fun MatchResult.location(path: Int, row: Int, column: Int?, last: Int): HglWrittenLocation? {
        val first = groups[path]!!
        return HglWrittenLocation(
            first.value, groupValues[row].toIntOrNull() ?: return null, column?.let { groupValues[it].toIntOrNull() ?: return null } ?: 1,
            first.range.first, groups[last]!!.range.last + 1,
        )
    }
    diagnosticLocation.find(line)?.let { return it.location(1, 2, 3, 3) }
    reportedLocation.find(line)?.let { return it.location(1, 2, 3, 3) }
    // "on line N of <path>": the link covers the path, and opens the line.
    expectedLocation.find(line)?.let { return it.location(2, 1, null, 2) }
    return positionedLocation.find(line)?.location(1, 2, 3, 3)
}

/**
 * Finds the file a console path names. Every HGL command runs in the project directory, so a relative
 * path is read from there first and then from each source and test root. Only files inside the project
 * or one of its roots count; anything else stays plain text.
 */
internal class HglConsolePaths(private val base: Path, private val roots: () -> List<String>) {
    fun resolve(written: String): Path? {
        val path = try {
            Path.of(written)
        } catch (_: InvalidPathException) {
            return null
        }
        val directories = (listOf(base) + roots().mapNotNull { root ->
            try { base.resolve(root).normalize() } catch (_: InvalidPathException) { null }
        }).distinct()
        val candidates = if (path.isAbsolute) listOf(path) else directories.map { it.resolve(path) }
        return candidates.map { it.normalize() }.firstOrNull { file ->
            directories.any { file.startsWith(it) } && Files.isRegularFile(file)
        }
    }
}

/** Opens [file] at a position the compiler wrote: its column counts Unicode scalars from 1, the document UTF-16. */
internal data class HglSourceLink(val file: Path, val line: Int, val column: Int) : HyperlinkInfo {
    override fun navigate(project: Project) {
        val virtual = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file) ?: return
        val document = FileDocumentManager.getInstance().getDocument(virtual)
        val descriptor = if (document == null || document.lineCount == 0) {
            OpenFileDescriptor(project, virtual)
        } else {
            // The file may have changed since the compiler read it: stay inside it.
            val row = (line - 1).coerceIn(0, document.lineCount - 1)
            val start = document.getLineStartOffset(row)
            val text = document.getText(TextRange(start, document.getLineEndOffset(row)))
            val skip = (column - 1).coerceIn(0, text.codePointCount(0, text.length))
            OpenFileDescriptor(project, virtual, start + text.offsetByCodePoints(0, skip))
        }
        descriptor.navigate(true)
    }
}

/** Links compiler locations in a console and colours the severity word of a diagnostic's heading. */
internal class HglConsoleFilter(private val paths: HglConsolePaths) : Filter {
    // The console is the way to read a failed build, also while the project indexes.
    override fun isDumbAware() = true

    override fun applyFilter(line: String, entireLength: Int): Filter.Result? {
        val offset = entireLength - line.length
        val items = mutableListOf<Filter.ResultItem>()
        heading(line)?.let { (end, type) ->
            items.add(Filter.ResultItem(offset, offset + end, null, type.attributes))
        }
        findWrittenLocation(line)?.let { written ->
            val file = paths.resolve(written.path) ?: return@let
            items.add(Filter.ResultItem(offset + written.start, offset + written.end, HglSourceLink(file, written.line, written.column)))
        }
        return if (items.isEmpty()) null else Filter.Result(items)
    }

    private fun heading(line: String): Pair<Int, ConsoleViewContentType>? {
        errorHeading.find(line)?.let { return it.range.last + 1 to ConsoleViewContentType.ERROR_OUTPUT }
        return warningHeading.find(line)?.let { it.range.last + 1 to ConsoleViewContentType.LOG_WARNING_OUTPUT }
    }
}

/**
 * The HGL consoles share the platform's console filters: Run, Test and the Build tool window's output all
 * take them. A line that is not a compiler location or heading is left alone, as is a path that names no
 * file of the project, so other tools' consoles are unaffected.
 */
internal class HglConsoleFilterProvider : ConsoleFilterProvider {
    override fun getDefaultFilters(project: Project): Array<Filter> {
        val base = try {
            Path.of(project.basePath ?: return Filter.EMPTY_ARRAY)
        } catch (_: InvalidPathException) {
            return Filter.EMPTY_ARRAY
        }
        val roots = {
            try {
                project.buildSettings().programRootsForTests
            } catch (_: IllegalArgumentException) {
                emptyList()
            }
        }
        return arrayOf(HglConsoleFilter(HglConsolePaths(base, roots)))
    }
}
