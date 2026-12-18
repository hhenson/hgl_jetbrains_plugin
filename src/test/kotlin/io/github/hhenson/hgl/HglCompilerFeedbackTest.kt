package io.github.hhenson.hgl

import com.intellij.build.BuildViewManager
import com.intellij.build.events.BuildEvent
import com.intellij.build.events.FailureResult
import com.intellij.build.events.FinishBuildEvent
import com.intellij.build.events.OutputBuildEvent
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.components.service
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.util.ProgressIndicatorBase
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.replaceService
import io.github.hhenson.hgl.project.HglBuild
import io.github.hhenson.hgl.project.HglBuildAction
import io.github.hhenson.hgl.project.HglBuildFile
import io.github.hhenson.hgl.project.HglBuildOutput
import io.github.hhenson.hgl.project.HglBuildView
import io.github.hhenson.hgl.run.HglCompatibility
import io.github.hhenson.hgl.run.HglCompilerVersion
import io.github.hhenson.hgl.run.HglRelease
import io.github.hhenson.hgl.run.appendHomebrewBin
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** A light project whose HGL compiler is a shell script the test writes. */
abstract class HglFakeCompilerFixture : HglEditorFixture() {
    private val descriptor = LightProjectDescriptor()
    override fun getProjectDescriptor() = descriptor

    protected val base get() = File(project.basePath!!)
    protected val tested get() = "hgl ${HglCompatibility.tested} (hgraph ${HglCompatibility.testedHgraph})"
    private var drivers = 0

    internal class Recorder : HglBuildOutput {
        private val parts = CopyOnWriteArrayList<String>()
        val text get() = parts.joinToString("")
        override fun text(text: String, stderr: Boolean) { parts.add(text) }
        override fun progress(message: String) { parts.add("$message\n") }
    }

    /** A compiler that answers `--version` with [version] and runs [body] for anything else. */
    protected fun compiler(version: String, body: String): File {
        val driver = base.resolve("hgl-driver-${drivers++}")
        driver.writeText("#!/bin/sh\nif [ \"\$1\" = --version ]; then echo '$version'; exit 0; fi\n$body\n")
        driver.setExecutable(true)
        use(driver.path)
        return driver
    }

    protected fun use(compiler: String) {
        val settings = project.service<HglBuildFile>()
        settings.save(HglBuild(compiler = compiler, sourceRoots = listOf("src")), settings.read())
    }

    internal fun failure(output: HglBuildOutput = Recorder()): String = try {
        HglBuildAction.build(project, null, ProgressIndicatorBase().apply { start() }, output = output)
        error("The build should have failed")
    } catch (error: ExecutionException) {
        error.message.orEmpty()
    }
}

/**
 * Build with compilers that fail at once, are missing or disagree with the plugin's versions (#249).
 * Every compiler here ends by itself; HglCompilerProcessTest runs the ones that do not.
 */
class HglCompilerFeedbackTest : HglFakeCompilerFixture() {
    fun testFailingCompilerShowsItsFailureAsItHappens() {
        if (SystemInfo.isWindows) return
        compiler(tested, "echo 'compiling 2 modules'\necho 'error: the hgraph SDK is missing' >&2\nexit 3")
        val output = Recorder()
        val message = failure(output)
        assertTrue(message, "error: the hgraph SDK is missing" in message)
        assertFalse(message, "Version mismatch" in message)
        assertTrue(output.text, "Compiler: " in output.text && tested in output.text)
        assertTrue(output.text, "compiling 2 modules" in output.text && "error: the hgraph SDK is missing" in output.text)
    }

    fun testCancelledBuildStartsNoCompiler() {
        if (SystemInfo.isWindows) return
        compiler(tested, "touch ran")
        val indicator = ProgressIndicatorBase().apply { start(); cancel() }
        try {
            HglBuildAction.build(project, null, indicator)
            fail("A cancelled build should not run")
        } catch (_: ProcessCanceledException) {
        }
        assertFalse(base.resolve("ran").exists())
    }

    fun testMissingCompilerIsNamed() {
        use("hgl-not-installed-249")
        val message = failure()
        assertTrue(message, "The HGL compiler \"hgl-not-installed-249\" was not found on PATH" in message)
        assertTrue(message, "Settings | Build, Execution, Deployment | HGL" in message)
    }

    fun testOlderCompilerNamesTheVersionsAndStopsBeforeBuilding() {
        if (SystemInfo.isWindows) return
        assertFalse("unknown" == HglCompatibility.plugin)
        val driver = compiler("hgl 2026.11.1 (hgraph 0.9.30)", "touch ran")
        val message = failure()
        for (part in listOf("Version mismatch", "HGL plugin ${HglCompatibility.plugin}",
            "needs hgl ${HglCompatibility.minimum} or later", "tested with $tested",
            "${driver.path} is hgl 2026.11.1 (hgraph 0.9.30)", "Update the compiler")) {
            assertTrue("$part\n$message", part in message)
        }
        assertFalse(base.resolve("ran").exists())
    }

    fun testNewerCompilerFailureNamesTheVersions() {
        if (SystemInfo.isWindows) return
        val driver = compiler("hgl 2099.1.1 (hgraph 9.9.9)", "echo \"error: unexpected argument '--frobnicate' found\" >&2\nexit 2")
        val output = Recorder()
        val message = failure(output)
        assertTrue(message, "unexpected argument '--frobnicate'" in message)
        for (part in listOf("HGL plugin ${HglCompatibility.plugin}", "tested with $tested",
            "${driver.path} is hgl 2099.1.1 (hgraph 9.9.9), newer than tested", "update the HGL plugin")) {
            assertTrue("$part\n$message", part in message)
        }
        assertTrue(output.text, "newer than tested" in output.text)
    }

    fun testOnlyAVersionThatWasReadIsKept() {
        if (SystemInfo.isWindows) return
        // The same file answers once it is ready, as a compiler does after a slow first start.
        val driver = base.resolve("hgl-warming").apply {
            writeText("#!/bin/sh\nif [ -e ready ]; then echo '$tested'; else echo 'starting' >&2; exit 1; fi\n")
            setExecutable(true)
        }
        val command = GeneralCommandLine(driver.path).withWorkDirectory(base)
        assertNull(HglCompilerVersion.of(command).release)
        base.resolve("ready").writeText("")
        assertEquals(HglCompatibility.tested, HglCompilerVersion.of(command).release)
        base.resolve("ready").delete()
        assertEquals(HglCompatibility.tested, HglCompilerVersion.of(command).release)
    }

    fun testDesktopPathWithoutHomebrewFindsTheCompilerThere() {
        if (SystemInfo.isWindows) return
        // A Finder-launched IDE has no shell PATH; the command builder appends Homebrew's bin.
        val brew = base.resolve("brew-bin").apply { mkdirs() }
        val empty = base.resolve("empty-bin").apply { mkdirs() }
        brew.resolve("hgl").apply { writeText("#!/bin/sh\necho '$tested'\n"); setExecutable(true) }
        val bare = GeneralCommandLine("hgl").withEnvironment("PATH", empty.path)
        val message = try {
            HglCompilerVersion.locate(bare)
            error("hgl should not be found")
        } catch (error: ExecutionException) { error.message.orEmpty() }
        assertTrue(message, "was not found on PATH (${empty.path})" in message)
        val desktop = GeneralCommandLine("hgl").withEnvironment("PATH", empty.path).apply { appendHomebrewBin(brew.path) }
        assertEquals(brew.resolve("hgl"), HglCompilerVersion.locate(desktop))
        assertEquals(HglCompatibility.tested, HglCompilerVersion.of(desktop).release)
    }

    fun testWindowsLookupAddsExecutableExtensions() {
        val first = base.resolve("win-first").apply { mkdirs() }
        val second = base.resolve("win-second").apply { mkdirs() }
        val exe = second.resolve("hgl.exe").apply { writeText("") }
        val path = "${first.path};${second.path}"
        assertEquals(exe, HglCompilerVersion.findInPath("hgl", path, ".COM;.EXE;.BAT;.CMD"))
        assertEquals(exe, HglCompilerVersion.findInPath("hgl.exe", path, ".COM;.EXE"))
        assertNull(HglCompilerVersion.findInPath("hgl", path, ".BAT;.CMD"))
        assertNull(HglCompilerVersion.findInPath("hgl", second.path, null))
    }

    fun testBuildToolWindowShowsOutputAndFailure() {
        val events = CopyOnWriteArrayList<BuildEvent>()
        // Tests get a build view that drops events; record what the real one would show.
        val recorder = object : BuildViewManager(project) {
            override fun onEvent(buildId: Any, event: BuildEvent) { events.add(event) }
        }
        project.replaceService(BuildViewManager::class.java, recorder, testRootDisposable)
        val view = HglBuildView(project, "Build HGL project", base.path, ProgressIndicatorBase().apply { start() })
        view.text("error: boom\n", true)
        view.progress("hgl is still running (10 s)")
        view.failed("error: boom")
        val output = events.filterIsInstance<OutputBuildEvent>().joinToString("") { it.message }
        assertTrue(output, "error: boom" in output && "still running" in output)
        assertInstanceOf(events.filterIsInstance<FinishBuildEvent>().single().result, FailureResult::class.java)
    }

    fun testVersionParsing() {
        val reported = HglCompilerVersion.parse("/bin/hgl", "hgl 2026.12.5 (hgraph 0.9.36)\n")
        assertEquals(HglRelease(listOf(2026, 12, 5)), reported.release)
        assertEquals("0.9.36", reported.hgraph)
        assertEquals("hgl 0.2.13", HglCompilerVersion.parse("/bin/hgl", "hgl 0.2.13").described)
        assertNull(HglCompilerVersion.parse("/bin/hgl", "hgl ${HglCompatibility.tested}").mismatch())
        assertTrue(HglRelease.parse("0.2.13")!! < HglRelease.parse("2026.12.2")!!)
        assertTrue(HglRelease.parse("2026.12.10")!! > HglRelease.parse("2026.12.9")!!)
        assertNull(HglRelease.parse("20261218193000.1"))
        assertNull(HglCompilerVersion.parse("/bin/hgl", "hgl 20261218193000.1").release)
        assertTrue(HglCompilerVersion.parse("/bin/hgl", "something else").mismatch()!!.contains("did not report its version"))
    }
}
