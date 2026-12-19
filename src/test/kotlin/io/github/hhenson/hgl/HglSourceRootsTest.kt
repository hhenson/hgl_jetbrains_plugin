package io.github.hhenson.hgl

import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.projectView.ViewSettings
import com.intellij.ide.projectView.impl.nodes.PsiDirectoryNode
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.components.service
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.testFramework.LightProjectDescriptor
import io.github.hhenson.hgl.project.HglBuild
import io.github.hhenson.hgl.project.HglBuildFile
import io.github.hhenson.hgl.project.HglBuildFileListener
import io.github.hhenson.hgl.project.HglSourceRootAction
import io.github.hhenson.hgl.project.HglSourceRootDecorator
import io.github.hhenson.hgl.run.buildSettings
import java.io.File

/** Mark Directory as > HGL Source Root edits `build.sourceRoots` in hgl.json, which Run, Build and the check read. */
class HglSourceRootsTest : HglEditorFixture() {
    private val descriptor = LightProjectDescriptor()
    override fun getProjectDescriptor() = descriptor

    private val manager get() = ActionManager.getInstance()
    private val buildFile get() = project.service<HglBuildFile>()
    private val base get() = File(project.basePath!!)

    private fun directory(path: String): VirtualFile =
        VfsUtil.findFileByIoFile(base.resolve(path).apply { mkdirs() }, true)!!

    private fun file(path: String): VirtualFile {
        val file = base.resolve(path).apply { parentFile.mkdirs(); writeText("module m") }
        return VfsUtil.findFileByIoFile(file, true)!!
    }

    private fun roots(vararg roots: String) = buildFile.save(HglBuild(sourceRoots = roots.toList()), buildFile.read())

    private fun event(id: String, vararg selection: VirtualFile): AnActionEvent {
        val action = manager.getAction(id)
        val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project)
            .add(CommonDataKeys.VIRTUAL_FILE_ARRAY, arrayOf(*selection)).build()
        return AnActionEvent.createEvent(action, context, null, "ProjectViewPopup", ActionUiKind.POPUP, null)
    }

    private fun visible(id: String, vararg selection: VirtualFile): Boolean =
        event(id, *selection).also { manager.getAction(id).update(it) }.presentation.isVisible

    private fun perform(id: String, vararg selection: VirtualFile) = manager.getAction(id).actionPerformed(event(id, *selection))

    private fun iconOf(directory: VirtualFile): javax.swing.Icon? {
        val node = PsiDirectoryNode(project, PsiManager.getInstance(project).findDirectory(directory)!!, ViewSettings.DEFAULT)
        return PresentationData().also { HglSourceRootDecorator().decorate(node, it) }.getIcon(false)
    }

    fun testBothActionsSitUnderMarkDirectoryAs() {
        val group = manager.getAction("MarkRootGroup") as DefaultActionGroup
        for ((id, text) in mapOf("HGL.MarkSourceRoot" to "HGL Source Root", "HGL.UnmarkSourceRoot" to "Unmark HGL Source Root")) {
            val action = manager.getAction(id)
            assertTrue(id, action is HglSourceRootAction)
            assertEquals(text, action.templatePresentation.text)
            assertTrue(id, action in group.getChildren(null))
        }
        assertNotNull(manager.getAction("HGL.MarkSourceRoot").templatePresentation.icon)
    }

    fun testMarkAndUnmarkEditTheSettingRunBuildAndCheckRead() {
        roots("src")
        val examples = directory("examples")
        assertTrue(visible("HGL.MarkSourceRoot", examples))
        assertFalse(visible("HGL.UnmarkSourceRoot", examples))
        perform("HGL.MarkSourceRoot", examples)
        assertEquals(listOf("src", "examples"), buildFile.read()!!.sourceRoots)
        assertEquals(listOf("src", "examples"), project.buildSettings().sourceRoots)
        assertFalse(visible("HGL.MarkSourceRoot", examples))
        assertTrue(visible("HGL.UnmarkSourceRoot", examples))
        perform("HGL.MarkSourceRoot", examples)
        assertEquals(listOf("src", "examples"), buildFile.read()!!.sourceRoots)
        perform("HGL.UnmarkSourceRoot", examples)
        assertEquals(listOf("src"), project.buildSettings().sourceRoots)
        assertTrue(visible("HGL.MarkSourceRoot", examples))
        assertFalse(visible("HGL.UnmarkSourceRoot", examples))
    }

    fun testMarkingKeepsTheOtherFieldsAndSpellsTheProjectItself() {
        roots("src")
        val text = VfsUtil.loadText(buildFile.file()!!).replace("\"build\": {", "\"tool\": {\"keep\": 1},\n  \"build\": {")
        com.intellij.openapi.application.runWriteAction { VfsUtil.saveText(buildFile.file()!!, text) }
        perform("HGL.MarkSourceRoot", directory("lib/deep"))
        perform("HGL.MarkSourceRoot", VfsUtil.findFileByIoFile(base, true)!!)
        val written = VfsUtil.loadText(buildFile.file()!!)
        assertTrue(written, "\"keep\": 1" in written)
        assertEquals(listOf("src", "lib/deep", "."), buildFile.read()!!.sourceRoots)
        perform("HGL.UnmarkSourceRoot", VfsUtil.findFileByIoFile(base, true)!!)
        assertEquals(listOf("src", "lib/deep"), buildFile.read()!!.sourceRoots)
    }

    fun testMarkingSeveralFoldersAndOnlyFolders() {
        roots("src")
        val one = directory("one")
        val two = directory("two")
        val plain = file("plain/notes.hgl")
        assertTrue(visible("HGL.MarkSourceRoot", one, two))
        assertFalse(visible("HGL.MarkSourceRoot", plain))
        assertFalse(visible("HGL.MarkSourceRoot", one, plain))
        assertFalse(visible("HGL.UnmarkSourceRoot", plain))
        perform("HGL.MarkSourceRoot", one, two)
        assertEquals(listOf("src", "one", "two"), buildFile.read()!!.sourceRoots)
        // A selection holding a marked and an unmarked folder offers each action and changes only the folders it applies to.
        val three = directory("three")
        assertTrue(visible("HGL.MarkSourceRoot", one, three))
        assertTrue(visible("HGL.UnmarkSourceRoot", one, three))
        perform("HGL.MarkSourceRoot", one, three)
        assertEquals(listOf("src", "one", "two", "three"), buildFile.read()!!.sourceRoots)
        perform("HGL.UnmarkSourceRoot", one, two, three)
        assertEquals(listOf("src"), buildFile.read()!!.sourceRoots)
    }

    fun testWithoutHglJsonMarkingCreatesTheSharedFile() {
        buildFile.file()?.let { file -> com.intellij.openapi.application.runWriteAction { file.delete(this) } }
        assertNull(buildFile.file())
        perform("HGL.MarkSourceRoot", directory("examples"))
        assertEquals(listOf("examples"), buildFile.read()!!.sourceRoots)
    }

    fun testTheProjectViewIconFollowsMarkAndUnmark() {
        roots("src")
        val examples = directory("examples")
        val src = directory("src")
        assertNull(iconOf(examples))
        assertSame(HglIcons.SOURCE_ROOT, iconOf(src))
        perform("HGL.MarkSourceRoot", examples)
        assertSame(HglIcons.SOURCE_ROOT, iconOf(examples))
        assertSame(HglIcons.SOURCE_ROOT, iconOf(src))
        perform("HGL.UnmarkSourceRoot", src)
        assertNull(iconOf(src))
        assertSame(HglIcons.SOURCE_ROOT, iconOf(examples))
        // Roots written differently still mark the same folder.
        roots("./examples/../examples")
        assertSame(HglIcons.SOURCE_ROOT, iconOf(examples))
        // A folder inside a root is not itself marked, and a file is never decorated.
        roots("src")
        assertNull(iconOf(directory("src/inner")))
    }

    fun testTheListenerSeesAnHglJsonCreatedRenamedOrMoved() {
        roots("src")
        val expected = java.nio.file.Path.of(base.path, "hgl.json")
        val seen = mutableListOf<com.intellij.openapi.vfs.newvfs.events.VFileEvent>()
        com.intellij.openapi.application.ApplicationManager.getApplication().messageBus.connect(testRootDisposable)
            .subscribe(com.intellij.openapi.vfs.VirtualFileManager.VFS_CHANGES, object : com.intellij.openapi.vfs.newvfs.BulkFileListener {
                override fun after(events: List<com.intellij.openapi.vfs.newvfs.events.VFileEvent>) { seen += events }
            })
        fun touched(change: () -> Unit): Boolean {
            seen.clear()
            com.intellij.openapi.application.runWriteAction(change)
            return HglBuildFileListener.touches(seen.toList(), expected)
        }
        // After a rename or move the event's path is the new one, so only the old path names hgl.json.
        fun onlyThroughTheOldPath() = seen.none { java.nio.file.Path.of(it.path) == expected }
        val json = buildFile.file()!!
        val root = VfsUtil.findFileByIoFile(base, true)!!
        assertTrue(touched { json.rename(this, "old.json") })
        assertTrue(onlyThroughTheOldPath())
        assertTrue(touched { json.rename(this, "hgl.json") })
        val moved = directory("moved")
        assertTrue(touched { json.move(this, moved) })
        assertTrue(onlyThroughTheOldPath())
        assertTrue(touched { json.move(this, root) })
        assertTrue(touched { json.delete(this) })
        assertTrue(touched { root.createChildData(this, "hgl.json") })
        assertFalse(touched { root.createChildData(this, "other.json") })
        assertFalse(touched { directory("moved").findChild("elsewhere")?.delete(this) })
    }
}
