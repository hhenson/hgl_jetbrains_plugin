package io.github.hhenson.hgl

import com.intellij.diagnostic.PluginException
import com.intellij.openapi.project.impl.ProjectImpl
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.util.ThrowableRunnable
import kotlinx.coroutines.isActive
import java.util.EnumSet

/**
 * For tests that import a compilation database into CLion.
 *
 * The platform queues an import until its own start-up activity has made the external project manager ready. In a test
 * a logged error throws, so one failed start-up activity cancels all the others. Some of CLion's plugins do fail there:
 * they want a content root on disk, for example, and a light project has temp:///src. A manager cancelled halfway
 * leaves every import in the queue for good (#303). So here another plugin's failed start-up is logged, as in the IDE.
 */
abstract class HglImportFixture : HglEditorFixture() {
    override fun runBare(testRunnable: ThrowableRunnable<Throwable>) {
        val logStartupErrors = object : LoggedErrorProcessor() {
            override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
                val plugin = (t as? PluginException)?.pluginId?.idString
                return if (category.endsWith(".StartupManagerImpl") && plugin != null && plugin != "io.github.hhenson.hgl") {
                    EnumSet.of(Action.LOG)
                } else super.processError(category, message, details, t)
            }
        }
        LoggedErrorProcessor.executeWith<Throwable>(logStartupErrors) { super.runBare(testRunnable) }
    }

    protected fun enableImports() {
        assertTrue("A failed start-up activity cancelled the others, imports among them; idea.log names it",
            (project as ProjectImpl).activityScope.isActive)
        Registry.get("external.system.auto.import.disabled").setValue(false, testRootDisposable)
    }
}
