package io.github.hhenson.hgl

import com.intellij.execution.RunManager
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PlatformTestUtil
import io.github.hhenson.hgl.project.HglBuild
import io.github.hhenson.hgl.project.HglBuildFile
import io.github.hhenson.hgl.run.HglProjectTargets
import io.github.hhenson.hgl.run.HglRunTestsAction
import io.github.hhenson.hgl.run.HglScopedTestConfiguration
import io.github.hhenson.hgl.run.HglScopedTestType
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertThrows
import java.nio.file.Files
import java.nio.file.Path

class HglProjectTargetsTest : HglEditorFixture() {
    private val descriptor = LightProjectDescriptor()
    override fun getProjectDescriptor() = descriptor

    private fun withRefreshGate(targets: HglProjectTargets, action: (release: () -> Unit) -> Unit) {
        val gate = CompletableDeferred<Unit>()
        targets.refreshGate = gate
        try {
            action { gate.complete(Unit) }
        } finally {
            targets.refreshGate = null
            gate.complete(Unit)
        }
    }

    fun testDiscoveryTracksDeclarationsAndPreservesUserConfigurations() {
        val base = Path.of(project.basePath!!)
        val root = Files.createDirectory(base.resolve("src"))
        val source = Files.writeString(root.resolve("prices.hgl"), "module prices\ntest one { assert true }")
        val shared = project.service<HglBuildFile>()
        shared.save(HglBuild(), null)
        val manager = RunManager.getInstance(project)
        val type = ConfigurationTypeUtil.findConfigurationType(HglScopedTestType::class.java)
        val mine = manager.createConfiguration("My tests", type)
        (mine.configuration as HglScopedTestConfiguration).testPath = "src"
        manager.addConfiguration(mine)
        val targets = project.service<HglProjectTargets>()
        targets.start()
        fun named(name: String) = manager.allSettings.find { it.name == name }
        val file = VfsUtil.findFileByIoFile(source.toFile(), true)!!
        PlatformTestUtil.waitWithEventsDispatching("Module was not discovered", {
            named("prices — Tests") != null && targets.isCurrent
        }, 10)
        val previous = named("prices — Tests")!!.configuration as HglScopedTestConfiguration
        withRefreshGate(targets) { release ->
            WriteCommandAction.runWriteCommandAction(project) { VfsUtil.saveText(file, "application demo.feed") }
            assertFalse("The save must invalidate target discovery", targets.isCurrent)
            try {
                previous.commandLine()
                fail("A renamed module must not run its former source")
            } catch (error: RuntimeConfigurationError) {
                assertTrue(error.message.orEmpty().contains("prices"))
            }
            release()
            PlatformTestUtil.waitWithEventsDispatching("Renamed declaration still listed", {
                named("demo.feed") != null && named("prices — Tests") == null && targets.isCurrent
            }, 10)
        }
        assertSame(mine, named("My tests"))
        try {
            previous.commandLine()
            fail("A stale module selection must not run the whole project")
        } catch (error: RuntimeConfigurationError) {
            assertTrue(error.message.orEmpty().contains("prices"))
        }

        val external = FileUtil.createTempDirectory("hgl extra roots", null, true).toPath()
        Files.writeString(external.resolve("another.hgl"), "module other")
        val settings = requireNotNull(shared.read())
        shared.save(settings.copy(sourceRoots = listOf(external.toString())), settings)
        PlatformTestUtil.waitWithEventsDispatching("Source-root change did not replace targets", {
            named("other — Tests") != null && named("demo.feed") == null
        }, 10)
        val all = named("All HGL Tests")!!.configuration as HglScopedTestConfiguration
        val args = all.commandLine().parametersList.list
        assertEquals(listOf(external.toString()), args.drop(args.indexOf("--") + 1))
        assertFalse("--test-path" in args)
        val context = HglRunTestsAction().settingsFor(project, VfsUtil.findFileByIoFile(base.toFile(), true)!!)
        assertFalse((context.configuration as HglScopedTestConfiguration).allModules)
        assertSame(mine, named("My tests"))
    }

    fun testModuleSuiteSkipsExcludedPartsBeforeAndAfterRefresh() {
        val base = Path.of(project.basePath!!)
        fun part(path: String, test: String): Path {
            val file = base.resolve(path)
            Files.createDirectories(file.parent)
            return Files.writeString(file, "module rates\ntest $test { assert true }")
        }
        fun known(path: Path) = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path))
        val indexed = part("indexed/rates.hgl", "one")
        val excluded = part("excluded/rates.hgl", "two")
        val baseDirectory = known(base)
        val excludedDirectory = known(excluded.parent)
        val indexedFile = known(indexed)
        known(excluded)
        ModuleRootModificationUtil.updateModel(module) {
            it.addContentEntry(baseDirectory).addExcludeFolder(excludedDirectory)
        }
        project.service<HglBuildFile>().save(HglBuild(sourceRoots = emptyList()), null)
        val targets = project.service<HglProjectTargets>()
        targets.start()
        val manager = RunManager.getInstance(project)
        fun suite() = manager.allSettings.find { it.name == "rates — Tests" }
        PlatformTestUtil.waitWithEventsDispatching("Module was not discovered", { suite() != null && targets.isCurrent }, 10)
        val configuration = suite()!!.configuration as HglScopedTestConfiguration
        fun testPaths() = configuration.commandLine().parametersList.list.zipWithNext()
            .filter { it.first == "--test-path" }.map { it.second }.toSet()

        withRefreshGate(targets) { release ->
            WriteCommandAction.runWriteCommandAction(project) {
                VfsUtil.saveText(indexedFile, "module rates\ntest changed { assert true }")
            }
            assertFalse("The save must invalidate target discovery", targets.isCurrent)
            // Parts written outside the IDE are on disk only until the next VFS refresh.
            val added = part("indexed/new/rates.hgl", "three")
            part("excluded/new/rates.hgl", "four")
            // A Run builds its command on the UI thread; filesUnder checks that the walk leaves it.
            assertTrue(ApplicationManager.getApplication().isDispatchThread)
            assertEquals(setOf(indexed.toString(), added.toString()), testPaths())

            known(added)
            release()
            PlatformTestUtil.waitWithEventsDispatching("Targets were not refreshed", { targets.isCurrent }, 10)
            // The original stale assertion must throw once the edited revision is current.
            assertThrows(AssertionError::class.java) { assertFalse(targets.isCurrent) }
            assertEquals(setOf(indexed.toString(), added.toString()), testPaths())
        }
    }

    fun testModuleSuiteBeforeRefreshKeepsPartFiles() {
        val base = Path.of(project.basePath!!)
        fun write(path: String, text: String): Path {
            val file = base.resolve(path)
            Files.createDirectories(file.parent)
            return Files.writeString(file, text)
        }
        val whole = write("parts/rates.hgl", "module rates\ntest one { assert true }")
        val part = write("parts/more/rates_prices.hgl", "module rates part prices\ntest two { assert true }")
        val only = write("parts/solo/solo.hgl", "module solo part alone\ntest three { assert true }")
        // A catalog that has not been started is behind the files, the state before startup or just after a save,
        // so the fallback scan answers.
        val targets = HglProjectTargets(project, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()))
        assertFalse(targets.isCurrent)
        val roots = listOf(base.resolve("parts"))
        assertEquals(listOf(whole.toString(), part.toString()).sorted(), targets.moduleSources("rates", roots))
        assertEquals(listOf(only.toString()), targets.moduleSources("solo", roots))
        // The debug runner asks from a background thread.
        assertEquals(listOf(only.toString()),
            ApplicationManager.getApplication().executeOnPooledThread<List<String>> { targets.moduleSources("solo", roots) }.get())
    }

    fun testDiscoveryRescansAfterSettingsThatCouldNotBeRead() {
        val base = Path.of(project.basePath!!)
        fun known(path: Path) = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path))
        val source = Files.createDirectory(base.resolve("src")).resolve("prices.hgl")
        Files.writeString(source, "module prices\ntest one { assert true }")
        val config = base.resolve(HglBuildFile.NAME)
        val text = HglBuildFile.encode(HglBuild())
        Files.writeString(config, text)
        val sourceFile = known(source)
        known(config)
        // The IDE has not noticed that the file is gone and never read it, so reading it fails.
        Files.delete(config)
        val targets = project.service<HglProjectTargets>()
        targets.start()
        PlatformTestUtil.waitWithEventsDispatching("The unreadable settings were not reported", { targets.failedReads > 0 }, 10)
        Files.writeString(config, text)
        // Only an edited body: discovery reads everything again only because the failed scan is still pending.
        WriteCommandAction.runWriteCommandAction(project) { VfsUtil.saveText(sourceFile, "module rates\ntest one { assert true }") }
        PlatformTestUtil.waitWithEventsDispatching("Discovery stopped after the failed read", {
            RunManager.getInstance(project).allSettings.any { it.name == "rates — Tests" }
        }, 10)
    }
}
