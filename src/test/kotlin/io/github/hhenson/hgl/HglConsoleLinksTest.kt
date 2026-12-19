package io.github.hhenson.hgl

import com.intellij.execution.filters.ConsoleFilterProvider
import com.intellij.execution.filters.Filter
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.PlatformTestUtil
import io.github.hhenson.hgl.run.HglConsoleFilter
import io.github.hhenson.hgl.run.HglConsoleFilterProvider
import io.github.hhenson.hgl.run.HglConsolePaths
import io.github.hhenson.hgl.run.HglSourceLink
import io.github.hhenson.hgl.run.HglWrittenLocation
import io.github.hhenson.hgl.run.findWrittenLocation
import java.nio.file.Files
import java.nio.file.Path

/** Compiler locations become links in the HGL consoles (#259). */
class HglConsoleLinksTest : HglEditorFixture() {
    private val base: Path get() = Path.of(project.basePath!!)

    private fun source(relative: String, text: String = "module demo\n"): Path =
        base.resolve(relative).also { Files.createDirectories(it.parent); Files.writeString(it, text) }

    private fun filter(vararg roots: String) = HglConsoleFilter(HglConsolePaths(base) { roots.toList() })

    /** The items the filter finds in [line], with the offset the console line starts at. */
    private fun apply(filter: Filter, line: String, before: Int = 40): List<Filter.ResultItem> =
        filter.applyFilter(line, before + line.length)?.resultItems.orEmpty()

    private fun links(line: String, filter: Filter = filter()) = apply(filter, line).filter { it.hyperlinkInfo != null }

    private fun assertLink(line: String, text: String, target: Path, row: Int, column: Int, filter: Filter = filter()) {
        val item = links(line, filter).single()
        assertEquals(text, line.substring(item.highlightStartOffset - 40, item.highlightEndOffset - 40))
        assertEquals(HglSourceLink(target.normalize(), row, column), item.hyperlinkInfo)
    }

    fun testPrimaryLocationLinksTheRelativePathLineAndColumn() {
        val file = source("console links/src/demo/feed.hgl")
        assertLink("  ┌─ console links/src/demo/feed.hgl:3:13\n", "console links/src/demo/feed.hgl:3:13", file, 3, 13)
    }

    fun testWideGutterAndLongLineNumbersStillLink() {
        val file = source("console links/wide.hgl")
        assertLink("      ┌─ console links/wide.hgl:12345:9\n", "console links/wide.hgl:12345:9", file, 12345, 9)
        assertLink("┌─ console links/wide.hgl:1:1", "console links/wide.hgl:1:1", file, 1, 1)
    }

    fun testSecondaryLabelInAnotherFileLinksAndOneInTheSameFileHasNoLocationToLink() {
        val first = source("console links/first.hgl")
        val second = source("console links/second.hgl")
        val diagnostic = """
            error[name/name.duplicate]: `price` is declared twice
              ┌─ console links/first.hgl:4:5
              │
            4 │ let price = 1
              │     ^^^^^ declared again here
              │     ----- first declared here
              │
              ┌─ console links/second.hgl:2:1
              │
            2 │ let price = 2
              │ ----- and here
        """.trimIndent().lines().map { "$it\n" }
        val found = diagnostic.flatMap { links(it) }.map { it.hyperlinkInfo }
        assertEquals(listOf(HglSourceLink(first, 4, 5), HglSourceLink(second, 2, 1)), found)
    }

    fun testAbsolutePathLinks() {
        val file = source("console links/absolute.hgl")
        assertLink("  ┌─ ${file}:7:2\n", "$file:7:2", file, 7, 2)
    }

    fun testRelativePathFallsBackToTheSourceRootsAfterTheWorkingDirectory() {
        val inRoot = source("console links/lib/demo/only_in_root.hgl")
        assertLink("  ┌─ demo/only_in_root.hgl:1:1\n", "demo/only_in_root.hgl:1:1", inRoot, 1, 1, filter("console links/lib"))
        assertTrue(links("  ┌─ demo/only_in_root.hgl:1:1\n").isEmpty())
        // A file in the working directory wins over one with the same relative path in a root.
        val shared = source("console links/shared.hgl")
        source("console links/lib/console links/shared.hgl")
        assertLink("  ┌─ console links/shared.hgl:2:2\n", "console links/shared.hgl:2:2", shared, 2, 2, filter("console links/lib"))
    }

    fun testPathWithSpacesLinks() {
        val file = source("console links/a b (1).hgl")
        assertLink("  ┌─ console links/a b (1).hgl:5:6\n", "console links/a b (1).hgl:5:6", file, 5, 6)
    }

    fun testPathRunsToTheLastTwoNumbers() {
        assertEquals(
            HglWrittenLocation("""C:\proj\src\a.hgl""", 3, 4, 5, 26),
            findWrittenLocation("""  ┌─ C:\proj\src\a.hgl:3:4"""),
        )
        assertEquals(HglWrittenLocation("v1:2/a.hgl", 30, 4, 5, 20), findWrittenLocation("  ┌─ v1:2/a.hgl:30:4\n"))
    }

    fun testPathOutsideTheProjectIsPlainTextWithoutAnError() {
        val directory = Files.createTempDirectory("outside-project")
        try {
            val outside = directory.resolve("elsewhere.hgl")
            Files.writeString(outside, "module elsewhere\n")
            assertFalse("the temporary directory is inside the project", outside.startsWith(base))
            val escaping = base.relativize(outside)
            for (line in listOf("  ┌─ $outside:1:1\n", "  ┌─ $escaping:1:1\n", "  ┌─ /no/such/place.hgl:1:1\n")) {
                assertTrue(line, apply(filter("console links/lib"), line).isEmpty())
            }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    fun testUnmatchedLocationsAreLeftAlone() {
        source("console links/plain.hgl")
        for (line in listOf(
            "<core>/core/core.hgl:1:1\n", "  ┌─ <core>/core/core.hgl:3:9\n", "  ┌─ console links/plain.hgl\n",
            "  ┌─ console links/plain.hgl:3\n", "  ┌─ console links/plain.hgl:99999999999:1\n", "  ┌─ console links/plain.hgl:3:9 more\n",
            "  │   ^^^ console links/plain.hgl:3:9\n", "2 │ let x = 1\n", "  ┌─ \u0000:1:1\n", "",
        )) {
            assertTrue(line, apply(filter(), line).isEmpty())
        }
    }

    fun testHglTestFailureDetailsLink() {
        val file = source("console links/cases/rolling.hgl")
        val written = "console links/cases/rolling.hgl"
        assertLink("    reported type/rolling_window.size_kind at $written:9:3, not expected: bad size\n", "$written:9:3", file, 9, 3)
        assertLink("    expected type/rolling_window.size_kind on line 9 of $written: not reported\n", written, file, 9, 1)
        assertLink("    $written:31:5: the assertion does not hold\n", "$written:31:5", file, 31, 5)
        // A message that happens to hold a position after the real one does not move the link.
        assertLink("    $written:31:5: see a.hgl:1:2: here\n", "$written:31:5", file, 31, 5)
        // Only the indented detail form: a top-level line with a path is not an assertion location.
        assertTrue(links("$written:31:5: the assertion does not hold\n").isEmpty())
    }

    fun testSeverityWordOfAHeadingIsStyled() {
        fun styled(line: String) = apply(filter(), line).singleOrNull()
        val error = styled("error[type/type.mismatch]: an `assert` takes a `bool`\n")!!
        assertEquals(0 + 40, error.highlightStartOffset)
        assertEquals("error[type/type.mismatch]".length + 40, error.highlightEndOffset)
        assertNull(error.hyperlinkInfo)
        assertEquals(ConsoleViewContentType.ERROR_OUTPUT.attributes, error.highlightAttributes)
        val warning = styled("warning[operator.sequence_reading]: reads a sequence\n")!!
        assertEquals("warning[operator.sequence_reading]".length + 40, warning.highlightEndOffset)
        assertEquals(ConsoleViewContentType.LOG_WARNING_OUTPUT.attributes, warning.highlightAttributes)
        for (other in listOf(
            "error[E0308]: mismatched types\n", "error: could not compile\n", "warning: unused variable\n", "  error[type/x]: indented\n",
            "note: something\n",
        )) {
            assertNull(other, styled(other))
        }
    }

    fun testProviderIsRegisteredAndBuildsAWorkingFilter() {
        assertEquals(1, ConsoleFilterProvider.FILTER_PROVIDERS.extensionList.count { it is HglConsoleFilterProvider })
        val file = source("console links/provided.hgl")
        val provided = HglConsoleFilterProvider().getDefaultFilters(project).single()
        assertTrue(provided.isDumbAware)
        assertLink("  ┌─ console links/provided.hgl:2:4\n", "console links/provided.hgl:2:4", file, 2, 4, provided)
    }

    fun testLinkOpensTheSourceAtTheCompilersScalarColumn() {
        val text = "module demo\ntest broken { let s = \"🙂\"; assert 1 }\n"
        val file = source("console links/emoji.hgl", text)
        val virtual = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file)!!
        val prefix = "test broken { let s = \"🙂\"; assert "
        // The compiler counts Unicode scalars from 1; the document counts UTF-16 units.
        val link = HglSourceLink(file, 2, prefix.codePointCount(0, prefix.length) + 1)
        link.navigate(project)
        val offset = text.indexOf("assert 1") + "assert ".length
        PlatformTestUtil.waitWithEventsDispatching("link did not open the file", {
            val editor = FileEditorManager.getInstance(project).selectedTextEditor ?: return@waitWithEventsDispatching false
            FileDocumentManager.getInstance().getFile(editor.document) == virtual && editor.caretModel.offset == offset
        }, 10)
        assertEquals('1', FileEditorManager.getInstance(project).selectedTextEditor!!.document.charsSequence[offset])
    }

    fun testLinkToAChangedFileStaysInsideIt() {
        val file = source("console links/short.hgl", "module demo\n")
        val virtual = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file)!!
        HglSourceLink(file, 400, 400).navigate(project)
        PlatformTestUtil.waitWithEventsDispatching("link did not open the file", {
            val editor = FileEditorManager.getInstance(project).selectedTextEditor ?: return@waitWithEventsDispatching false
            FileDocumentManager.getInstance().getFile(editor.document) == virtual
        }, 10)
        assertEquals(FileEditorManager.getInstance(project).selectedTextEditor!!.document.textLength,
            FileEditorManager.getInstance(project).selectedTextEditor!!.caretModel.offset)
    }
}
