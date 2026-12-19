package io.github.hhenson.hgl

import com.google.gson.JsonObject
import com.intellij.execution.ExecutionException
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ApplicationNamesInfo
import com.intellij.openapi.components.service
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.externalSystem.service.project.manage.ExternalProjectsManagerImpl
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PlatformTestUtil
import com.jetbrains.cidr.cpp.external.system.model.ExternalModule
import io.github.hhenson.hgl.project.HglBuild
import io.github.hhenson.hgl.project.HglBuildAction
import io.github.hhenson.hgl.project.HglBuildFile
import io.github.hhenson.hgl.project.HglBuildOutput
import io.github.hhenson.hgl.project.HglCompilationDatabaseImporter
import io.github.hhenson.hgl.run.HglCompatibility
import java.io.File

class HglBuildActionTest : HglEditorFixture() {
    private val descriptor = LightProjectDescriptor()
    override fun getProjectDescriptor() = descriptor

    fun testBuildIsAvailableInMenuAndToolbar() {
        val actions = ActionManager.getInstance()
        val modes = actions.getAction("HGL.BuildModes") as DefaultActionGroup
        for (id in listOf("BuildMenu", "MainToolbarRight")) {
            assertTrue(modes in (actions.getAction(id) as DefaultActionGroup).getChildren(null))
        }
        assertEquals(listOf("HGL.Build", "HGL.BuildDebug", "HGL.Rebuild", "HGL.RebuildDebug"),
            modes.getChildren(null).mapNotNull { actions.getId(it) })
    }

    fun testBuildArgumentsAndUnsuccessfulBuild() {
        val base = File(project.basePath!!)
        val output = base.resolve("native output").apply { mkdirs() }
        val database = output.resolve("compile_commands.json")
        val driver = base.resolve(if (SystemInfo.isWindows) "driver.cmd" else "driver")
        val capture = base.resolve("arguments.txt")
        // Each driver answers the IDE's version probe as the tested compiler does.
        val version = "hgl ${HglCompatibility.tested} (hgraph ${HglCompatibility.testedHgraph})"
        // cmd.exe ends an if-block at an unescaped ")", so the version's parentheses are escaped.
        val escaped = version.replace("(", "^(").replace(")", "^)")
        val windows = "@echo off\r\nif \"%~1\"==\"--version\" (echo $escaped& exit /b 0)\r\n"
        val unix = "#!/bin/sh\nif [ \"\$1\" = --version ]; then echo '$version'; exit 0; fi\n"
        val script = if (SystemInfo.isWindows) {
            "$windows:args\r\nif \"%~1\"==\"\" goto done\r\necho %~1>>arguments.txt\r\nshift\r\ngoto args\r\n:done\r\n"
        } else "${unix}printf '%s\\n' \"\$@\" > arguments.txt\n"
        driver.writeText(script)
        driver.setExecutable(true)
        val settings = HglBuild(compiler = driver.path, sourceRoots = listOf("src one", "src two"), buildDir = output.name)
        project.service<HglBuildFile>().save(settings, null)
        fun failure(clean: Boolean = false): String = try {
            HglBuildAction.build(project, null, EmptyProgressIndicator(), clean = clean)
            error("Build should have failed")
        } catch (e: ExecutionException) { e.message.orEmpty() }
        assertTrue(failure().contains("did not produce"))
        assertEquals(listOf("build", "--target", "hgraph", "--compile-commands", "--out", output.path, "--", "src one", "src two"),
            capture.readLines())
        database.writeText("[]")
        val generated = output.resolve("module.cpp").apply { writeText("int initial;") }
        val first = HglBuildAction.build(project, null, EmptyProgressIndicator())
        assertEquals(database.toPath(), first.toNioPath())
        val unit = first.parent.findChild("module.cpp")!!
        assertEquals("int initial;", unit.contentsToByteArray().decodeToString())
        generated.writeText("int updated_module;")
        HglBuildAction.build(project, null, EmptyProgressIndicator())
        assertEquals("int updated_module;", unit.contentsToByteArray().decodeToString())
        val diagnostic = "error: unexpected argument '--compile-commands' found"
        driver.appendText(if (SystemInfo.isWindows) "echo $diagnostic 1>&2\r\nexit /b 2\r\n"
            else "echo \"$diagnostic\" >&2\nexit 2\n")
        val message = failure()
        assertTrue(message, message.contains("The configured compiler must support hgl build --compile-commands"))
        assertTrue(message, message.contains(diagnostic))
        driver.writeText(if (SystemInfo.isWindows) "${windows}echo unexpected argument '--clean' found 1>&2\r\nexit /b 2\r\n"
            else "${unix}echo \"unexpected argument '--clean' found\" >&2\nexit 2\n")
        val cleanFailure = failure(clean = true)
        assertTrue(cleanFailure, cleanFailure.contains("Clean and Rebuild requires hgl build --clean (hgl ${HglCompatibility.minimum} or later)"))
        assertEquals("int updated_module;", generated.readText())

        driver.writeText(if (SystemInfo.isWindows) "${windows}del \"native output\\module.cpp\"\r\nexit /b 1\r\n"
            else "${unix}rm 'native output/module.cpp'\nexit 1\n")
        val failedClean = failure(clean = true)
        assertTrue(failedClean, failedClean.contains("exited with code 1"))
        assertFalse(failedClean, failedClean.contains("Version mismatch"))
        assertNull(first.parent.findChild("module.cpp"))
    }

    fun testBuildNamesLibrarySourcesAndLeavesOutTheTestRootsBelowThem() {
        val base = File(project.basePath!!)
        val output = base.resolve("native output").apply { mkdirs() }
        output.resolve("compile_commands.json").writeText("[]")
        base.resolve("arguments.txt").delete()
        val driver = base.resolve(if (SystemInfo.isWindows) "driver.cmd" else "driver")
        val version = "hgl ${HglCompatibility.tested} (hgraph ${HglCompatibility.testedHgraph})"
        driver.writeText(
            if (SystemInfo.isWindows) {
                val escaped = version.replace("(", "^(").replace(")", "^)")
                "@echo off\r\nif \"%~1\"==\"--version\" (echo $escaped& exit /b 0)\r\n" +
                    ":args\r\nif \"%~1\"==\"\" goto done\r\necho %~1>>arguments.txt\r\nshift\r\ngoto args\r\n:done\r\n"
            } else "#!/bin/sh\nif [ \"\$1\" = --version ]; then echo '$version'; exit 0; fi\nprintf '%s\\n' \"\$@\" > arguments.txt\n")
        driver.setExecutable(true)
        for (file in listOf("core/hgl/ops.hgl", "core/hgl/nested/more.hgl", "core/tests/rejected/bad.hgl", "core/tests/accepted/ok.hgl")) {
            base.resolve(file).apply { parentFile.mkdirs(); writeText("module m\n") }
        }
        project.service<HglBuildFile>().save(HglBuild(compiler = driver.path, sourceRoots = listOf("core"),
            testRoots = listOf("core/tests"), buildDir = output.name), null)
        val progress = mutableListOf<String>()
        val recorder = object : HglBuildOutput {
            override fun text(text: String, stderr: Boolean) {}
            override fun progress(message: String) { progress += message }
        }
        HglBuildAction.build(project, null, EmptyProgressIndicator(), output = recorder)
        assertEquals(listOf("build", "--target", "hgraph", "--compile-commands", "--out", output.path, "--", "core/hgl"),
            base.resolve("arguments.txt").readLines())
        assertTrue(progress.toString(), "Test roots left out of the build: core/tests. Run them with HGL Test." in progress)
        // The test tree is still the compiler's input for HGL Test.
        assertEquals(listOf("core", "core/tests"), project.service<HglBuildFile>().read()!!.programRootsForTests)

        val library = base.resolve("only").apply { resolve("tests").mkdirs() }
        library.resolve("tests/case.hgl").writeText("module only\n")
        project.service<HglBuildFile>().save(HglBuild(compiler = driver.path, sourceRoots = listOf("only"),
            testRoots = listOf("only/tests"), buildDir = output.name), project.service<HglBuildFile>().read())
        val failure = try {
            HglBuildAction.build(project, null, EmptyProgressIndicator())
            error("Build should have found nothing to build")
        } catch (e: ExecutionException) { e.message.orEmpty() }
        assertTrue(failure, failure.startsWith("Nothing to build") && "only/tests" in failure && "HGL Test" in failure)
    }

    fun testNativeDatabaseIsImportedIntoCurrentProject() {
        val importer = project.getService(HglCompilationDatabaseImporter::class.java)
        if (ApplicationNamesInfo.getInstance().fullProductName.contains("RustRover")) {
            assertNull(importer)
            return
        }
        assertNotNull(importer)
        val base = File(project.basePath!!)
        fun writeDatabase(name: String, directory: String = "native output"): VirtualFile {
            val root = base.resolve(directory).apply { mkdirs() }
            val db = root.resolve("compile_commands.json")
            root.resolve(name).writeText("int answer() { return 42; }\n")
            val entry = JsonObject().apply {
                addProperty("directory", root.path)
                addProperty("command", "c++ -std=c++23 -c $name")
                addProperty("file", name)
            }
            db.writeText("[$entry]")
            return LocalFileSystem.getInstance().refreshAndFindFileByIoFile(db)!!.also { it.refresh(false, false) }
        }
        val file = writeDatabase("unit.cpp")
        // Light projects skip the external project manager's normal startup.
        Registry.get("external.system.auto.import.disabled").setValue(false, testRootDisposable)
        ExternalProjectsManagerImpl.getInstance(project).init()
        importer!!.load(file)
        val id = ProjectSystemId.findById("CompDB")!!
        PlatformTestUtil.waitWithEventsDispatching("CLion did not import unit.cpp", { "unit.cpp" in importedCppFiles(project, file) }, 45)
        importer.load(file)
        importer.load(writeDatabase("updated.cpp"))
        PlatformTestUtil.waitWithEventsDispatching("CLion did not replace unit.cpp with updated.cpp", {
            importedCppFiles(project, file) == setOf("updated.cpp")
        }, 45)
        fun linkedPaths() = ExternalSystemApiUtil.getSettings(project, id).linkedProjectsSettings.map { it.externalProjectPath }
        assertEquals(listOf(file.path), linkedPaths())

        val moved = writeDatabase("moved.cpp", "new workspace")
        importer.load(moved)
        PlatformTestUtil.waitWithEventsDispatching("CLion did not import the new build directory", {
            importedCppFiles(project, moved) == setOf("moved.cpp")
        }, 45)
        assertEquals(listOf(moved.path), linkedPaths())
    }
}

internal fun importedCppFiles(project: Project, database: VirtualFile): Set<String> {
    val id = ProjectSystemId.findById("CompDB") ?: return emptySet()
    val data = ProjectDataManager.getInstance().getExternalProjectData(project, id, database.path)?.externalProjectStructure
        ?: return emptySet()
    return ExternalSystemApiUtil.findAllRecursively(data, ExternalModule.OC_MODULE_KEY)
        .flatMap { it.data.resolveConfigurations }.flatMap { it.fileConfigurations }.map { it.file.name }.toSet()
}
