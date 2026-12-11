package io.github.hhenson.hgl

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.components.service
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.IncorrectOperationException
import io.github.hhenson.hgl.project.HglFileTemplate
import io.github.hhenson.hgl.project.HglNewFile
import io.github.hhenson.hgl.psi.HglFile
import io.github.hhenson.hgl.psi.HglTestDecl
import io.github.hhenson.hgl.run.HglTestSettings
import java.nio.file.Path

class HglNewFileTest : HglEditorFixture() {
    private val settings get() = project.service<HglTestSettings>()
    private lateinit var before: HglTestSettings.Options

    override fun setUp() {
        super.setUp()
        before = settings.state
        settings.loadState(HglTestSettings.Options(roots = "hgl"))
    }

    override fun tearDown() {
        try {
            settings.loadState(before)
        } finally {
            super.tearDown()
        }
    }

    private fun directory(path: String): PsiDirectory {
        val file = myFixture.tempDirFixture.findOrCreateDir(path)
        return PsiManager.getInstance(project).findDirectory(file)!!
    }

    private fun base() = Path.of(myFixture.tempDirFixture.getFile("")!!.path)

    private fun create(path: String, name: String, template: HglFileTemplate): HglFile {
        var created: HglFile? = null
        com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction(project) {
            created = HglNewFile.create(project, directory(path), name, template, base()) as HglFile
        }
        return created!!
    }

    private fun assertParses(file: HglFile) {
        assertEmpty(PsiTreeUtil.findChildrenOfType(file, com.intellij.psi.PsiErrorElement::class.java))
    }

    fun testActionIsInTheNewMenu() {
        assertNotNull(ActionManager.getInstance().getAction("HGL.NewFile"))
        val group = ActionManager.getInstance().getAction("NewGroup") as com.intellij.openapi.actionSystem.DefaultActionGroup
        assertTrue(group.getChildren(null).any { ActionManager.getInstance().getId(it) == "HGL.NewFile" })
    }

    fun testModuleAtSourceRoot() {
        val file = create("hgl", "prices", HglFileTemplate.MODULE)
        assertEquals("prices.hgl", file.name)
        assertTrue(file.text, file.text.startsWith("module prices\n"))
        assertParses(file)
    }

    fun testModuleInNestedDirectory() {
        val file = create("hgl/market/feeds", "prices.hgl", HglFileTemplate.MODULE)
        assertTrue(file.text, file.text.startsWith("module market.feeds.prices\n"))
        assertParses(file)
    }

    fun testTestFileAtSourceRootAndNested() {
        val root = create("hgl", "prices", HglFileTemplate.TEST)
        assertTrue(root.text, root.text.startsWith("module prices\n"))
        assertParses(root)
        assertEquals("prices_works", PsiTreeUtil.findChildOfType(root, HglTestDecl::class.java)?.name)
        val nested = create("hgl/market", "prices", HglFileTemplate.TEST)
        assertTrue(nested.text, nested.text.startsWith("module market.prices\n"))
        assertParses(nested)
    }

    fun testNameThatIsNotAnIdentifierIsRefused() {
        for (name in listOf("1prices", "my-prices", "a b", "if", "")) {
            assertThrows(IncorrectOperationException::class.java) {
                HglNewFile.create(project, directory("hgl"), name, HglFileTemplate.MODULE, base())
            }
        }
        assertNull(directory("hgl").findFile("my-prices.hgl"))
    }

    fun testDirectoryThatIsNotAnIdentifierIsRefused() {
        assertThrows(IncorrectOperationException::class.java) {
            HglNewFile.create(project, directory("hgl/my-dir"), "prices", HglFileTemplate.MODULE, base())
        }
    }

    fun testExistingFileIsNotOverwritten() {
        create("hgl", "prices", HglFileTemplate.MODULE)
        assertThrows(IncorrectOperationException::class.java) {
            HglNewFile.create(project, directory("hgl"), "prices", HglFileTemplate.TEST, base())
        }
    }
}
