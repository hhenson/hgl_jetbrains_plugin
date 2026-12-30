package io.github.hhenson.hgl

import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.RunConfigurationProducer
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.components.service
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.psi.PsiElement
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.UIUtil
import io.github.hhenson.hgl.run.HglRunConfiguration
import io.github.hhenson.hgl.run.HglRunProducer
import io.github.hhenson.hgl.run.HglTestSettings
import java.io.File
import javax.swing.JTextField

abstract class HglEditorFixture : BasePlatformTestCase() {
    protected fun setUpCollectionOperators(): String {
        myFixture.addFileToProject("core/core.hgl", File("src/test/testData/parser/core/hgl_core_core.hgl").readText())
        myFixture.addFileToProject(
            "core/collection_operations.hgl",
            File("src/test/testData/parser/core/hgl_native_collection_operations.hgl").readText(),
        )
        return """
            module collections
            const fn check(var limits: dict<str, i64>, holidays: set<date>, day: date) -> bool {
                let count = len(limits)
                let present = has(limits, "bid")
                let holiday = has(holidays, day)
                remove(limits, "bid")
                remove(values: limits, key: "ask")
                return count >= 0 && present && holiday
            }
        """.trimIndent()
    }

    /** The leaf at [marker] in the open file, once the indexes are ready and highlighting has finished. */
    protected fun highlightedLeaf(marker: String): PsiElement {
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        myFixture.doHighlighting()
        val psi = myFixture.file
        return psi.findElementAt(psi.text.indexOf(marker))!!
    }

    /**
     * Delivers events until [ready]. Use it for a state that a completion event always brings: it has no
     * deadline, so a busy server cannot fail it, and the Gradle test timeout bounds a hang.
     */
    protected fun dispatchUntil(ready: () -> Boolean) {
        while (true) {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            if (ready()) return
            Thread.sleep(5)
        }
    }

    protected fun runConfigurationAt(leaf: PsiElement): HglRunConfiguration {
        val context = ConfigurationContext(leaf)
        val producers = RunConfigurationProducer.getProducers(project).filterIsInstance<HglRunProducer<*>>()
        val matches = producers.mapNotNull { it.createConfigurationFromContext(context) }
        check(matches.isNotEmpty()) {
            val location = if (leaf.isValid) {
                "${leaf.containingFile.name}:${leaf.textOffset} (${leaf.node.elementType}, parent ${leaf.parent})"
            } else "invalid PSI leaf"
            "No run configuration at $location, producers=${producers.map { it.javaClass.simpleName }}"
        }
        return matches.single().configuration as HglRunConfiguration
    }

    /** A case of one module part, and how a run that selects it ends. */
    protected data class SelectedCase(val name: String, val passed: Boolean, val exitCode: Int) {
        val selector get() = "checkout.suite::$name"
    }

    /** Writes the module part to [folder] and gives [run] the gutter configuration of each of its cases. */
    protected fun forEachSelectedCase(folder: String, compiler: String, run: (SelectedCase, HglRunConfiguration) -> Unit) {
        val root = File(project.basePath!!, folder).apply { mkdirs() }
        val checks = root.resolve("checks.hgl")
        checks.writeText("""
            module checkout.suite part checks
            test ordinary { assert true }
            integration_test live { assert true }
            test broken { assert false }
        """.trimIndent())
        val settings = project.service<HglTestSettings>()
        val before = settings.state
        try {
            settings.loadState(HglTestSettings.Options(compiler, root.path))
            myFixture.configureFromExistingVirtualFile(VfsUtil.findFileByIoFile(checks, true)!!)
            for (case in listOf(SelectedCase("ordinary", true, 0), SelectedCase("live", true, 0), SelectedCase("broken", false, 1))) {
                run(case, runConfigurationAt(highlightedLeaf("${case.name} {")))
            }
        } finally {
            settings.loadState(before)
        }
    }

    /** The results tree holds [case] alone, with its outcome. */
    protected fun assertSelectedCase(case: SelectedCase, results: List<SMTestProxy>) {
        val result = results.single()
        assertEquals(case.selector, result.name)
        assertEquals(case.passed, result.isPassed)
        assertEquals(!case.passed, result.isDefect)
    }

    /** Types into the configuration's editor, [selector] first and then [extraRoot], and applies it. */
    protected fun edit(configuration: HglRunConfiguration, selector: String, extraRoot: String? = null) {
        @Suppress("UNCHECKED_CAST")
        val editor = configuration.configurationEditor as SettingsEditor<HglRunConfiguration>
        try {
            val component = editor.component
            editor.resetFrom(configuration)
            val (name, root) = UIUtil.findComponentsOfType(component, JTextField::class.java)
            name.text = selector
            if (extraRoot != null) root.text = extraRoot
            editor.applyTo(configuration)
        } finally {
            Disposer.dispose(editor)
        }
    }

    override fun setUp() {
        super.setUp()
        // The light project is closed between tests and shared by the class. A project service first
        // requested while it is closed (a lookup request around a tear-down) fails to subscribe to the
        // project's message bus, and the platform keeps that failure: every later completion on the
        // project rethrows it (#268, #273). Make LookupManager while the project is open, so the order
        // of the tests does not matter.
        LookupManager.getInstance(project)
    }

    override fun tearDown() {
        try {
            // A CLion component turns this on during the first test of the
            // process; the fixture's tear-down otherwise reports the code
            // insight settings as damaged.
            CodeInsightSettings.getInstance().AUTO_POPUP_JAVADOC_INFO = false
        } finally {
            super.tearDown()
        }
    }
}
