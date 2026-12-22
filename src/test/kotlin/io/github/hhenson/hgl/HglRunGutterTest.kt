package io.github.hhenson.hgl

import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.RunConfigurationProducer
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.lineMarker.RunLineMarkerContributor
import com.intellij.execution.runners.ProgramRunner
import com.intellij.openapi.components.service
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.ui.UIUtil
import io.github.hhenson.hgl.debug.HglDebugRunner
import io.github.hhenson.hgl.debug.HglLineBreakpoint
import io.github.hhenson.hgl.psi.HglFile
import io.github.hhenson.hgl.reference.HglModuleIndex
import io.github.hhenson.hgl.run.HglApplicationProducer
import io.github.hhenson.hgl.run.HglRunConfiguration
import io.github.hhenson.hgl.run.HglRunGutter
import io.github.hhenson.hgl.run.HglTestProducer
import io.github.hhenson.hgl.run.HglTestSettings
import org.jdom.Element
import javax.swing.JTextField

class HglRunGutterTest : HglEditorFixture() {
    private fun atCaret(source: String): PsiElement {
        myFixture.configureByText("checks.hgl", source)
        return myFixture.file.findElementAt(myFixture.caretOffset)!!
    }

    private val marker get() = RunLineMarkerContributor.EXTENSION.allForLanguage(HglLanguage).filterIsInstance<HglRunGutter>().single()

    /** Types [selector] into the configuration's editor and applies it. */
    private fun edit(configuration: HglRunConfiguration, selector: String) {
        @Suppress("UNCHECKED_CAST")
        val editor = configuration.configurationEditor as SettingsEditor<HglRunConfiguration>
        try {
            val component = editor.component
            editor.resetFrom(configuration)
            UIUtil.findComponentsOfType(component, JTextField::class.java).single { it.text == configuration.selector }.text = selector
            editor.applyTo(configuration)
        } finally {
            Disposer.dispose(editor)
        }
    }

    fun testAnEditedSelectorLeavesTheRecordedFileBehind() {
        val test = runConfigurationAt(atCaret("module m\ntest <caret>a {}"))
        val application = runConfigurationAt(atCaret("application demo.<caret>one"))
        val settings = project.service<HglTestSettings>()
        val before = settings.state
        try {
            settings.loadState(HglTestSettings.Options("hgl", "lib"))
            val recorded = test.sourcePath
            edit(test, "m::a")
            assertEquals("an unchanged name keeps its file", recorded, test.sourcePath)
            assertTrue("--test-path" in test.commandLine().parametersList.list)
            edit(test, "n::b")
            assertEquals(listOf("test", "--test", "n::b", "--target", "hgraph", "--", "lib"), test.commandLine().parametersList.list)
            // An application's old file would still decide which folder the run adds.
            edit(application, "demo.two")
            assertEquals("", application.sourcePath)
        } finally {
            settings.loadState(before)
        }
    }

    fun testAnEditedSelectorWithNoRootsStillPassesTheProgram() {
        val configuration = runConfigurationAt(atCaret("module m\ntest <caret>a {}"))
        val recorded = configuration.sourcePath
        edit(configuration, "m::b")
        assertEquals(listOf("test", "--test", "m::b", "--target", "hgraph", "--", recorded),
            configuration.commandLine().parametersList.list)
    }

    fun testDebuggerCopyUsesHglWithoutBecomingAProjectModuleOrTest() {
        val copy = myFixture.addFileToProject("build/debug-sources/core.hgl.source", "module bundled\ntest example { assert true }")
        assertInstanceOf(copy, HglFile::class.java)
        assertSame(HglDebugSourceFileType, copy.fileType)
        assertSame(HglDebugSourceFileType, copy.virtualFile.fileType)
        assertFalse(myFixture.addFileToProject("notes.source", "notes").fileType == HglDebugSourceFileType)
        assertSame(HglLanguage, copy.language)
        assertTrue(HglLineBreakpoint().canPutAt(copy.virtualFile, 1, project))
        val source = myFixture.addFileToProject("src/bundled.hgl", "module bundled")
        assertEquals(listOf(source), HglModuleIndex.findFiles(project, "bundled"))
        assertEmpty(PsiTreeUtil.collectElements(copy) { marker.getInfo(it) != null })
        val name = copy.findElementAt(copy.text.indexOf("example"))!!
        val context = ConfigurationContext(name)
        assertNull(HglTestProducer().createConfigurationFromContext(context))
    }

    fun testOneActionOnEachNamedDeclaration() {
        for (declaration in listOf("test selected {}", "test { test selected {} }", "@timeout(1s)\nintegration_test selected {}")) {
            val leaf = atCaret("module market.quotes part fixtures\n" + declaration.replace("selected", "<caret>selected"))
            assertNotNull(marker.getInfo(leaf))
            assertNull(marker.getInfo(leaf.parent))
            val configuration = runConfigurationAt(leaf)
            assertEquals("HglSingleTest", configuration.type.id)
            assertTrue(ProgramRunner.getRunner(DefaultDebugExecutor.EXECUTOR_ID, configuration) is HglDebugRunner)
            assertEquals(listOf("test", "--test", configuration.selector, "--target", "hgraph", "--debug-build", "session", "--",
                configuration.sourcePath), configuration.commandLine(java.nio.file.Path.of("session")).parametersList.list)
            assertEquals("market.quotes::selected", configuration.selector)
            assertEquals(listOf("test", "--test", "market.quotes::selected", "--target", "hgraph", "--", configuration.sourcePath),
                configuration.commandLine().parametersList.list)
        }
    }

    fun testPrintedDocumentationExampleSelectorsAreSingleArguments() {
        val config = runConfigurationAt(atCaret("module demo\ntest <caret>named { assert true }"))
        for (owner in listOf("[module]", "[part prices]", "Box.value", "choose~2")) {
            config.selector = "demo::$owner#example-3"
            assertEquals(listOf("test", "--test", config.selector, "--target", "hgraph", "--", config.sourcePath),
                config.commandLine().parametersList.list)
        }
        for (invalid in listOf("demo::#example-1", "demo::choose#example-0", "demo::[part prices]")) {
            config.selector = invalid
            assertThrows(RuntimeConfigurationError::class.java) { config.checkConfiguration() }
        }
    }

    fun testApplicationHeaderHasOneActionAndUsesTheDeclaredPath() {
        val leaf = atCaret("<caret>application demo.east\n.backtest\neval ticks()")
        val marked = PsiTreeUtil.collectElements(myFixture.file) { marker.getInfo(it) != null }
        assertEquals(listOf(leaf), marked.toList())
        val configuration = runConfigurationAt(leaf)
        assertEquals("HglApplication", configuration.type.id)
        assertTrue(ProgramRunner.getRunner(DefaultDebugExecutor.EXECUTOR_ID, configuration) is HglDebugRunner)
        assertEquals("demo.east.backtest", configuration.name)
        assertEquals(listOf("run", "--application", "demo.east.backtest", "--target", "hgraph", "--",
            myFixture.file.virtualFile.path), configuration.commandLine().parametersList.list)
    }

    fun testApplicationActionRequiresANamedHeader() {
        val producer = RunConfigurationProducer.getInstance(HglApplicationProducer::class.java)
        for (source in listOf("<caret>application", "<caret>application demo.", "<caret>application demo # path\n.",
                "<caret>module demo",
                "module demo\nfn <caret>application() {}", "application demo\nuse <caret>demo.lib",
                "application demo\n<caret>eval ticks()")) {
            val leaf = atCaret(source)
            assertNull(source, marker.getInfo(leaf))
            assertNull(source, producer.createConfigurationFromContext(ConfigurationContext(leaf)))
        }
    }

    fun testApplicationRerunUsesSharedSettingsAndMatchesTheSameDeclaration() {
        val leaf = atCaret("application demo.<caret>backtest")
        val configuration = runConfigurationAt(leaf)
        val settings = project.service<HglTestSettings>()
        val before = settings.state
        try {
            settings.loadState(HglTestSettings.Options("tools/my compiler", "app sources\nlib"))
            val external = Element("configuration")
            configuration.writeExternal(external)
            val restored = configuration.factory!!.createTemplateConfiguration(project) as HglRunConfiguration
            restored.readExternal(external)
            val producer = RunConfigurationProducer.getInstance(HglApplicationProducer::class.java)
            assertTrue(producer.isConfigurationFromContext(restored, ConfigurationContext(leaf)))
            val command = restored.commandLine()
            assertEquals("tools/my compiler", command.exePath)
            assertEquals(listOf("run", "--application", "demo.backtest", "--target", "hgraph", "--", "app sources", "lib"), command.parametersList.list)
            val other = atCaret("application other.<caret>backtest")
            assertFalse(producer.isConfigurationFromContext(restored, ConfigurationContext(other)))
            restored.selector = "demo::backtest"
            assertThrows(RuntimeConfigurationError::class.java) { restored.commandLine() }
        } finally {
            settings.loadState(before)
        }
    }

    fun testHelpersAndAnonymousContextsHaveNoAction() {
        for (source in listOf("module m\n<caret>test {}", "module m\ntest { fn <caret>helper() {} }",
                "module m\ntest example { assert <caret>true }", "test <caret>missing_module {}")) {
            assertNull(marker.getInfo(atCaret(source)))
        }
    }

    fun testRunAndRerunUseProjectSettingsAndPreserveArguments() {
        val leaf = atCaret("module m\ntest <caret>selected {}")
        val configuration = runConfigurationAt(leaf)
        val settings = project.service<HglTestSettings>()
        val before = settings.state
        try {
            settings.loadState(HglTestSettings.Options("tools/my compiler", "core sources\nchecks"))
            val external = Element("configuration")
            configuration.writeExternal(external)
            val restored = configuration.factory!!.createTemplateConfiguration(project) as HglRunConfiguration
            restored.readExternal(external)
            val cmd = restored.commandLine()
            assertEquals("tools/my compiler", cmd.exePath)
            assertEquals(listOf("test", "--test", "m::selected", "--target", "hgraph",
                "--test-path", restored.sourcePath, "--", "core sources", "checks", restored.sourcePath), cmd.parametersList.list)
            assertEquals(configuration.sourcePath, restored.sourcePath)
            restored.selector = ""
            assertThrows(RuntimeConfigurationError::class.java) { restored.commandLine() }
        } finally {
            settings.loadState(before)
        }
    }
}
