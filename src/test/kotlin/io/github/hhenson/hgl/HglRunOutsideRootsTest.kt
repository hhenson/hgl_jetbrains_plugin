package io.github.hhenson.hgl

import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.notification.Notification
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LightProjectDescriptor
import io.github.hhenson.hgl.project.HglBuild
import io.github.hhenson.hgl.project.HglBuildFile
import io.github.hhenson.hgl.run.HglEnclosingRoot
import io.github.hhenson.hgl.run.HglExtraRootNotice
import io.github.hhenson.hgl.run.HglRunConfiguration
import io.github.hhenson.hgl.run.HglScopedTestConfiguration
import io.github.hhenson.hgl.run.HglTestScopeAction
import org.jdom.Element
import java.io.File
import java.nio.file.Path

/** A run from a file the HGL source roots do not reach passes the folder of its module tree, or is refused. */
class HglRunOutsideRootsTest : HglEditorFixture() {
    private val descriptor = LightProjectDescriptor()
    override fun getProjectDescriptor() = descriptor

    private val base get() = File(project.basePath!!)
    private val buildFile get() = project.service<HglBuildFile>()

    private fun source(path: String, text: String): VirtualFile {
        val file = base.resolve(path).apply { parentFile.mkdirs(); writeText(text) }
        return VfsUtil.findFileByIoFile(file, true)!!
    }

    private fun roots(vararg roots: String, tests: List<String> = emptyList()) {
        buildFile.save(HglBuild(sourceRoots = roots.toList(), testRoots = tests), buildFile.read())
    }

    private fun leaf(file: VirtualFile, marker: String): PsiElement {
        myFixture.configureFromExistingVirtualFile(file)
        return highlightedLeaf(marker)
    }

    private fun highlightedLeaf(marker: String): PsiElement {
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        myFixture.doHighlighting()
        val psi = myFixture.file
        return psi.findElementAt(psi.text.indexOf(marker))!!
    }

    private fun restored(configuration: HglRunConfiguration): HglRunConfiguration {
        val external = Element("configuration")
        configuration.writeExternal(external)
        return (configuration.factory!!.createTemplateConfiguration(project) as HglRunConfiguration).also { it.readExternal(external) }
    }

    private fun refusal(block: () -> Unit): String = try {
        block()
        fail("Expected the run to be refused")
        ""
    } catch (error: RuntimeConfigurationError) {
        error.localizedMessage
    }

    private val keep = listOf("--keep", "build")

    fun testApplicationOutsideTheRootsPassesTheFolderItsModulePathIsRelativeTo() {
        source("src/lib.hgl", "module lib")
        source("examples/demo/feed.hgl", "module demo.feed")
        val file = source("examples/demo/backtest.hgl", "application demo.backtest\nuse demo.feed\n")
        roots("src")
        val configuration = runConfigurationAt(leaf(file, "application"))
        assertEquals("examples", configuration.extraRoot)
        assertEquals("examples", configuration.addedRoot())
        assertEquals(listOf("run", "--application", "demo.backtest", "--target", "hgraph") + keep + listOf("--", "src", "examples"),
            configuration.commandLine().parametersList.list)
        // The debug launch reads the same roots.
        assertEquals(listOf("run", "--application", "demo.backtest", "--target", "hgraph", "--debug-build", "session",
            "--", "src", "examples"), configuration.commandLine(Path.of("session")).parametersList.list)
    }

    fun testARerunKeepsTheRecordedRootAndStopsAddingItOnceTheRootsReachTheFile() {
        val file = source("examples/demo/backtest.hgl", "application demo.backtest\n")
        roots("src")
        val configuration = runConfigurationAt(leaf(file, "application"))
        val again = restored(configuration)
        assertEquals("examples", again.extraRoot)
        assertEquals(configuration.commandLine().parametersList.list, again.commandLine().parametersList.list)
        // The recorded folder wins over a fresh guess while it still holds the file.
        again.extraRoot = "examples/demo"
        assertEquals(listOf("--", "src", "examples/demo"), again.commandLine().parametersList.list.takeLast(3))
        // A folder that no longer holds the file is replaced by the one found now.
        again.extraRoot = "elsewhere"
        assertEquals("examples", again.addedRoot())
        // Marking the folder, from the notification or the Project view, makes the extra root unnecessary.
        roots("src", "examples")
        assertNull(restored(configuration).addedRoot())
        assertEquals(listOf("--", "src", "examples"), restored(configuration).commandLine().parametersList.list.takeLast(3))
    }

    fun testStarterApplicationNamesItsModuleAndIsFoundBesideIt() {
        source("starter/hello.hgl", "module hello")
        val file = source("starter/main.hgl", "application hello.main\nuse hello::{greeting}\n")
        roots("lib")
        val configuration = runConfigurationAt(leaf(file, "application"))
        assertEquals("starter", configuration.extraRoot)
        assertEquals("lib", configuration.commandLine().parametersList.list.dropWhile { it != "--" }[1])
    }

    fun testTestOutsideTheRootsPassesTheFolderAndNotJustItsFile() {
        val file = source("examples/demo/feed/checks.hgl", "module demo.feed part checks\ntest quotes_ok { assert true }\n")
        roots("src", tests = listOf("cases"))
        val configuration = runConfigurationAt(leaf(file, "quotes_ok"))
        assertEquals("examples", configuration.extraRoot)
        assertEquals(listOf("test", "--test", "demo.feed::quotes_ok", "--target", "hgraph", "--test-path", file.path) + keep +
            listOf("--", "src", "cases", "examples"), configuration.commandLine().parametersList.list)
    }

    fun testATestNamedWithoutItsFileIsNotRestrictedToTheTestRoots() {
        val file = source("src/m.hgl", "module m\ntest a { assert true }\ntest b { assert true }\n")
        roots("src", tests = listOf("cases"))
        val configuration = runConfigurationAt(leaf(file, "a {"))
        // As the editor leaves it for another name: an inline test of a source root must still be selected.
        configuration.selector = "m::b"
        configuration.sourcePath = ""
        assertEquals(listOf("test", "--test", "m::b", "--target", "hgraph") + keep + listOf("--", "src", "cases"),
            configuration.commandLine().parametersList.list)
    }

    fun testAnEditedSelectorDropsTheRootFoundForTheOldFileAndKeepsAWrittenOne() {
        val file = source("examples/demo/feed/checks.hgl", "module demo.feed part checks\ntest quotes_ok { assert true }\n")
        roots("src")
        val configuration = runConfigurationAt(leaf(file, "quotes_ok"))
        val byGutter = configuration.commandLine().parametersList.list
        assertEquals("examples", configuration.extraRoot)

        edit(configuration, "other::b")
        val byName = listOf("test", "--test", "other::b", "--target", "hgraph") + keep + listOf("--", "src")
        assertEquals("", configuration.extraRoot)
        assertEquals(byName, configuration.commandLine().parametersList.list)
        // The declaration's gutter run is no longer this configuration's.
        assertFalse(configuration.runsFrom(file.path))
        // Back under its own name, the file and its folder are found again.
        edit(configuration, "demo.feed::quotes_ok")
        assertEquals(byGutter, configuration.commandLine().parametersList.list)
        assertTrue(configuration.runsFrom(file.path))

        // The same folder, written for the new name, is the user's and stays through later edits.
        val again = runConfigurationAt(leaf(file, "quotes_ok"))
        edit(again, "other::b", "examples")
        edit(again, "other::c")
        assertEquals("examples", again.extraRoot)
        assertEquals(listOf("--", "src", "examples"), again.commandLine().parametersList.list.takeLast(3))
        // So is one written without changing the name.
        val written = runConfigurationAt(leaf(file, "quotes_ok"))
        edit(written, written.selector, "examples/demo")
        edit(written, "other::b")
        assertEquals("examples/demo", written.extraRoot)
    }

    fun testASelectorEditedWhileTheSettingsAreInvalidStillLeavesTheOldFile() {
        val file = source("examples/demo/feed/checks.hgl", "module demo.feed part checks\ntest quotes_ok { assert true }\n")
        roots("src")
        val configuration = runConfigurationAt(leaf(file, "quotes_ok"))
        val settings = base.resolve("hgl.json")
        val valid = settings.readText()
        try {
            settings.writeText("{")
            VfsUtil.markDirtyAndRefresh(false, false, false, settings)
            assertThrows(RuntimeConfigurationError::class.java) { configuration.checkConfiguration() }
            edit(configuration, "other::b")
        } finally {
            settings.writeText(valid)
            VfsUtil.markDirtyAndRefresh(false, false, false, settings)
        }
        assertEquals(listOf("test", "--test", "other::b", "--target", "hgraph") + keep + listOf("--", "src"),
            configuration.commandLine().parametersList.list)
    }

    fun testWithNoEnclosingRootTheRunIsRefusedWithAMessage() {
        val file = source("scratch/notes.hgl", "module unrelated.name\ntest lonely { assert true }\n")
        roots("src")
        val configuration = runConfigurationAt(leaf(file, "lonely"))
        assertEquals("", configuration.extraRoot)
        assertNull(configuration.addedRoot())
        for (refused in listOf(configuration, restored(configuration))) {
            val message = refusal { refused.checkConfiguration() }
            assertTrue(message, message.contains("scratch/notes.hgl is outside the HGL source roots"))
            assertTrue(message, message.contains("no enclosing folder"))
            assertThrows(RuntimeConfigurationError::class.java) { refused.commandLine() }
        }
    }

    fun testAFileInsideTheRootsOrWithNoRootsRunsAsBefore() {
        val inside = source("src/demo/inside.hgl", "module wrong.name\ntest ok { assert true }\n")
        roots("src")
        val configuration = runConfigurationAt(leaf(inside, "ok"))
        assertEquals("", configuration.extraRoot)
        assertEquals(listOf("--", "src"), configuration.commandLine().parametersList.list.takeLast(2))
        // With no roots configured, the file itself is the program, as the design says.
        roots()
        val alone = source("alone/one.hgl", "module another\ntest ok { assert true }\n")
        val bare = runConfigurationAt(leaf(alone, "ok"))
        assertEquals("", bare.extraRoot)
        assertEquals(listOf("--", alone.path), bare.commandLine().parametersList.list.takeLast(2))
    }

    fun testAnUnsavedHeaderIsReadFromTheEditor() {
        val file = source("examples/demo/live.hgl", "module wrong")
        roots("src")
        myFixture.configureFromExistingVirtualFile(file)
        val document = myFixture.editor.document
        com.intellij.openapi.application.runWriteAction { document.setText("module demo.live\ntest edited { assert true }") }
        val configuration = runConfigurationAt(highlightedLeaf("edited"))
        assertTrue(FileDocumentManager.getInstance().isDocumentUnsaved(document))
        assertEquals("examples", configuration.extraRoot)
    }

    fun testAnExtraRootWrittenByTheUserAppliesToRunsThatNameNoFile() {
        source("examples/x.hgl", "module x")
        roots("src")
        val configuration = runConfigurationAt(leaf(source("src/demo.hgl", "application demo\n"), "application"))
        // A discovered application names the project, not a file.
        configuration.sourcePath = "."
        assertNull(configuration.addedRoot())
        configuration.extraRoot = "examples"
        assertEquals("examples", configuration.addedRoot())
        assertEquals(listOf("--", "src", "examples"), configuration.commandLine().parametersList.list.takeLast(3))
        configuration.sourcePath = ""
        assertEquals(listOf("--", "src", "examples"), configuration.commandLine().parametersList.list.takeLast(3))
        // A root that already holds it, a folder outside the project and a missing folder add nothing.
        for (ignored in listOf("src", "../", "..", "missing")) {
            configuration.extraRoot = ignored
            assertNull(ignored, configuration.addedRoot())
            assertEquals(ignored, listOf("--", "src"), configuration.commandLine().parametersList.list.takeLast(2))
        }
        // A folder suite keeps its folder and takes the extra root as well.
        val folder = (ActionManager.getInstance().getAction("HGL.RunTests") as HglTestScopeAction)
            .settingsFor(project, VfsUtil.findFileByIoFile(base.resolve("examples"), true)!!).configuration as HglScopedTestConfiguration
        folder.extraRoot = "examples"
        assertEquals(listOf("--", "src", "examples"), folder.commandLine().parametersList.list.takeLast(3))
        folder.extraRoot = ""
        assertEquals(listOf("--", "src", "examples"), folder.commandLine().parametersList.list.takeLast(3))
        // A file the roots miss is not helped by an extra root that does not hold it.
        val file = source("examples/demo/backtest.hgl", "application demo.backtest\n")
        val outside = runConfigurationAt(leaf(file, "application"))
        outside.extraRoot = "scratch"
        assertEquals("examples", outside.addedRoot())
        outside.extraRoot = ".."
        assertEquals("examples", outside.addedRoot())
    }

    fun testOnlyFoldersUnderTheProjectAreMatchedAgainstTheModulePath() {
        // The project folder is named like the module, and the compiler's roots start under it.
        val project = base.toPath().resolve("hello")
        fun write(path: String, text: String): java.nio.file.Path = project.resolve(path).also {
            java.nio.file.Files.createDirectories(it.parent); java.nio.file.Files.writeString(it, text)
        }
        write("hello.hgl", "module hello")
        assertEquals(project, HglEnclosingRoot.find(project, write("main.hgl", "application hello.main")))
        assertEquals(project, HglEnclosingRoot.find(project, write("sub/main.hgl", "application hello.main")))
        val core = base.toPath().resolve("core")
        assertEquals(core, HglEnclosingRoot.find(core, core.resolve("core.hgl").also {
            java.nio.file.Files.createDirectories(it.parent); java.nio.file.Files.writeString(it, "module core part calendar")
        }))
        // A wrapped header keeps its part: a backslash continuation joins the lines.
        assertEquals(project, HglEnclosingRoot.find(project, write("hello/wrapped.hgl", "module hello \\\n    part wrapped")))
        // A comment that spans lines with a lone CR ends the line.
        assertNull(HglEnclosingRoot.find(project, write("hello/cr.hgl", "module nothing.here /* a\rb */ part cr")))
    }

    fun testTheNotificationNamesTheFolderAndItsActionAddsItToTheSourceRoots() {
        roots("src")
        val notification: Notification = HglExtraRootNotice.create(project, "examples")
        assertEquals("examples/ added to this run. Add it to the project's HGL source roots?", notification.content)
        assertEquals("./ added to this run. Add it to the project's HGL source roots?", HglExtraRootNotice.create(project, ".").content)
        val action = notification.actions.single()
        val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project)
            .add(Notification.KEY, notification).build()
        action.actionPerformed(AnActionEvent.createEvent(action, context, null, "test", ActionUiKind.POPUP, null))
        assertEquals(listOf("src", "examples"), buildFile.read()!!.sourceRoots)
        assertTrue(notification.isExpired)
    }

    fun testAScopedFileOutsideTheRootsPassesItsFolderAndAFolderPassesItself() {
        val file = source("examples/demo/feed/checks.hgl", "module demo.feed part checks")
        roots("src")
        val action = ActionManager.getInstance().getAction("HGL.RunTests") as HglTestScopeAction
        val configuration = action.settingsFor(project, file).configuration as HglScopedTestConfiguration
        assertEquals("examples", configuration.extraRoot)
        assertEquals(listOf("test", "--target", "hgraph", "--test-path", "examples/demo/feed/checks.hgl") + keep + listOf("--", "src", "examples"),
            configuration.commandLine().parametersList.list)
        // A folder is its own tree, as before.
        val folder = action.settingsFor(project, file.parent).configuration as HglScopedTestConfiguration
        assertEquals("", folder.extraRoot)
        assertEquals(listOf("--", "src", "examples/demo/feed"), folder.commandLine().parametersList.list.takeLast(3))
        val lonely = source("scratch/other.hgl", "module nothing.here")
        val refused = action.settingsFor(project, lonely).configuration as HglScopedTestConfiguration
        assertThrows(RuntimeConfigurationError::class.java) { refused.commandLine() }
    }

    fun testTheEnclosingFolderFollowsTheLayoutNewFileWrites() {
        val project = base.toPath()
        fun find(path: String, text: String): String? {
            val file = source(path, text).toNioPath()
            return HglEnclosingRoot.find(project, file)?.let { project.relativize(it).toString().ifEmpty { "." } }
        }
        assertEquals("a", find("a/b/c.hgl", "module b.c"))
        assertEquals("a/b", find("a/b/c.hgl", "# lead\nmodule c"))
        assertEquals(".", find("b/c.hgl", "module b.c"))
        // A part sits in its module's directory under any name.
        assertEquals("hgl", find("hgl/core/calendar.hgl", "module core part calendar"))
        assertEquals("tests", find("tests/conformance/language/accepted/balance.hgl", "module conformance.language.accepted part balance"))
        // The part belongs on the header's line.
        assertNull(find("x/y/z.hgl", "module q.r\npart z"))
        // A comment that spans lines breaks the line too, and an application takes no part.
        assertNull(find("x/y/z.hgl", "module q.r /* one\ntwo */ part z"))
        assertEquals("x", find("x/y/z.hgl", "application y.z part other"))
        assertEquals("x/y", find("x/y/z.hgl", "module z part other"))
        assertEquals("x", find("x/y/z.hgl", "application y.z"))
        assertNull(find("x/y/w.hgl", "module nothing.like.it"))
        assertNull(find("x/y/empty.hgl", ""))
        assertNull(find("x/y/odd.hgl", "# only a comment"))
        // A folder beyond the project is no root, whatever its layout says. It lives in a directory of its own, under TMPDIR when set.
        val scratch = System.getenv("TMPDIR")?.takeIf { it.isNotBlank() }?.let { java.nio.file.Files.createDirectories(Path.of(it)) }
        val beyond = if (scratch != null) java.nio.file.Files.createTempDirectory(scratch, "hgl-outside")
            else java.nio.file.Files.createTempDirectory("hgl-outside")
        try {
            val outside = beyond.resolve("outside/m.hgl").also { java.nio.file.Files.createDirectories(it.parent); java.nio.file.Files.writeString(it, "module m") }
            assertNull(HglEnclosingRoot.find(project, outside))
        } finally {
            beyond.toFile().deleteRecursively()
        }
    }
}
