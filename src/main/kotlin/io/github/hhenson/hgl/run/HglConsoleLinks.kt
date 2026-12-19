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
import java.io.IOException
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

/**
 * `hgl test` prints these four-space details under a case: an unmet or unexpected diagnostic, then a runtime
 * failure. Their path is followed by text, so a path or message may hold a `:1:2` too; the filter tries each
 * place a position could end the path, left to right, and links the first that names a file.
 */
private val reportedPrefix = Regex("""^ {4}reported \S+ at """)
private val reportedSuffix = Regex(""":(\d+):(\d+), not expected""")
private val expectedLocation = Regex("""^ {4}expected \S+ on line (\d+) of (.+): not reported\s*$""")
private val positionedSuffix = Regex(""":(\d+):(\d+): """)
private const val DETAIL_INDENT = 4

/** An error is `category/code`, a warning its code, so another tool's `error[E0308]` keeps its own look. */
private val errorHeading = Regex("""^error\[[a-z][a-z0-9_-]*/[A-Za-z0-9_.-]+](?=:)""")
private val warningHeading = Regex("""^warning\[[a-z][A-Za-z0-9_.-]*](?=:)""")

/** A written path with its one-based line and column, and the span `path:line:column` covers in the console line. */
internal data class HglWrittenLocation(val path: String, val line: Int, val column: Int, val start: Int, val end: Int)

/** The places in [line] a compiler location may be, best first. A number too large for a line or column is no position. */
internal fun writtenLocations(line: String): Sequence<HglWrittenLocation> {
    fun location(path: String, start: Int, row: String, column: String?, end: Int): HglWrittenLocation? {
        if (path.isEmpty()) return null
        return HglWrittenLocation(path, row.toIntOrNull() ?: return null, column?.let { it.toIntOrNull() ?: return null } ?: 1, start, end)
    }
    fun after(from: Int, suffix: Regex) = suffix.findAll(line, from).mapNotNull {
        location(line.substring(from, it.range.first), from, it.groupValues[1], it.groupValues[2], it.groups[2]!!.range.last + 1)
    }
    diagnosticLocation.find(line)?.let {
        val path = it.groups[1]!!
        return sequenceOf(location(path.value, path.range.first, it.groupValues[2], it.groupValues[3], it.groups[3]!!.range.last + 1)).filterNotNull()
    }
    reportedPrefix.find(line)?.let { return after(it.range.last + 1, reportedSuffix) }
    // "on line N of <path>": the link covers the path, and opens the line.
    expectedLocation.find(line)?.let {
        val path = it.groups[2]!!
        return sequenceOf(location(path.value, path.range.first, it.groupValues[1], null, path.range.last + 1)).filterNotNull()
    }
    return if (line.startsWith(" ".repeat(DETAIL_INDENT))) after(DETAIL_INDENT, positionedSuffix) else emptySequence()
}

/**
 * Finds the file a console path names. Every HGL command runs in the project directory, so a relative
 * path is read from there first and then from each source and test root. Only files inside the project
 * or one of its roots count; anything else stays plain text.
 */
internal class HglConsolePaths(base: Path, private val roots: () -> List<String>) {
    private val base = base.normalize()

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
        for (written in writtenLocations(line)) {
            val file = paths.resolve(written.path) ?: continue
            items.add(Filter.ResultItem(offset + written.start, offset + written.end, HglSourceLink(file, written.line, written.column)))
            break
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
        // Filters run on a background thread: an unreadable or invalid hgl.json, or a closed project, has no roots.
        val roots = {
            try {
                if (project.isDisposed) emptyList() else project.buildSettings().programRootsForTests
            } catch (_: IllegalArgumentException) {
                emptyList()
            } catch (_: IOException) {
                emptyList()
            }
        }
        return arrayOf(HglConsoleFilter(HglConsolePaths(base, roots)))
    }
}
