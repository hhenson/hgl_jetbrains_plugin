package io.github.hhenson.hgl

import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.KillableColoredProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessOutputType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.util.ProgressIndicatorBase
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.replaceService
import io.github.hhenson.hgl.project.HglBuild
import io.github.hhenson.hgl.project.HglBuildAction
import io.github.hhenson.hgl.project.HglBuildFile
import io.github.hhenson.hgl.project.HglBuildOutput
import io.github.hhenson.hgl.project.HglBuildView
import com.intellij.build.BuildViewManager
import com.intellij.build.events.BuildEvent
import com.intellij.build.events.FinishBuildEvent
import com.intellij.build.events.OutputBuildEvent
import com.intellij.build.events.FailureResult
import io.github.hhenson.hgl.run.HglCompatibility
import io.github.hhenson.hgl.run.HglCompilerVersion
import io.github.hhenson.hgl.run.HglProcessWatch
import io.github.hhenson.hgl.run.HglRelease
import io.github.hhenson.hgl.run.appendHomebrewBin
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/** Build and Run with compilers that hang, fail at once or disagree with the plugin's versions (#249). */
class HglCompilerFeedbackTest : HglEditorFixture() {
    private val descriptor = LightProjectDescriptor()
    override fun getProjectDescriptor() = descriptor

    private val base get() = File(project.basePath!!)
    private val tested get() = "hgl ${HglCompatibility.tested} (hgraph ${HglCompatibility.testedHgraph})"
    private var drivers = 0

    override fun setUp() {
        super.setUp()
        HglProcessWatch.timing = HglProcessWatch.Timing(ms(300), ms(300), TimeUnit.SECONDS.toNanos(60))
    }

    override fun tearDown() {
        try {
            HglProcessWatch.resetTiming()
            HglProcessWatch.stopGraceMs = 5_000L
        } finally {
            super.tearDown()
        }
    }

    private fun ms(value: Long) = TimeUnit.MILLISECONDS.toNanos(value)

    private class Recorder : HglBuildOutput {
        private val parts = CopyOnWriteArrayList<String>()
        val text get() = parts.joinToString("")
        override fun text(text: String, stderr: Boolean) { parts.add(text) }
        override fun progress(message: String) { parts.add("$message\n") }
    }

    /** A compiler that answers `--version` with [version] and runs [body] for anything else. */
    private fun compiler(version: String, body: String): File {
        val driver = base.resolve("hgl-driver-${drivers++}")
        driver.writeText("#!/bin/sh\nif [ \"\$1\" = --version ]; then echo '$version'; exit 0; fi\n$body\n")
        driver.setExecutable(true)
        use(driver.path)
        return driver
    }

    private fun use(compiler: String) {
        val settings = project.service<HglBuildFile>()
        settings.save(HglBuild(compiler = compiler, sourceRoots = listOf("src")), settings.read())
    }

    private fun startBuild(indicator: ProgressIndicatorBase, output: HglBuildOutput): Future<Throwable?> =
        ApplicationManager.getApplication().executeOnPooledThread<Throwable?> {
            try {
                HglBuildAction.build(project, null, indicator, output = output)
                null
            } catch (error: Throwable) {
                error
            }
        }

    private fun failure(output: HglBuildOutput = Recorder()): String = try {
        HglBuildAction.build(project, null, ProgressIndicatorBase().apply { start() }, output = output)
        error("The build should have failed")
    } catch (error: ExecutionException) {
        error.message.orEmpty()
    }

    private fun pid(name: String): Long {
        PlatformTestUtil.waitWithEventsDispatching("The compiler did not record $name", { base.resolve(name).length() > 0 }, 30)
        return base.resolve(name).readText().trim().toLong()
    }

    private fun assertEnds(pid: Long, what: String) {
        PlatformTestUtil.waitWithEventsDispatching("$what $pid is still running", {
            ProcessHandle.of(pid).map { !it.isAlive }.orElse(true)
        }, 30)
    }

    fun testQuietCompilerShowsProgressAndCancelKillsItsTree() {
        if (SystemInfo.isWindows) return
        compiler(tested, "echo \$\$ > hgl.pid\nsleep 600 &\necho \$! > tool.pid\nwait")
        val output = Recorder()
        val indicator = ProgressIndicatorBase().apply { start() }
        val build = startBuild(indicator, output)
        PlatformTestUtil.waitWithEventsDispatching("Build showed no progress: ${output.text}", {
            "hgl is still running" in output.text && "sleep" in output.text
        }, 30)
        assertTrue(output.text, "Compiler: " in output.text && tested in output.text)
        assertTrue(output.text, "can take several minutes" in output.text)
        val hgl = pid("hgl.pid")
        val tool = pid("tool.pid")
        indicator.cancel()
        PlatformTestUtil.waitWithEventsDispatching("Cancel did not end the build", { build.isDone }, 30)
        assertInstanceOf(build.get(), ProcessCanceledException::class.java)
        assertEnds(hgl, "The compiler")
        assertEnds(tool, "Its build tool")
    }

    fun testCompilerWaitingWithoutWorkIsReported() {
        if (SystemInfo.isWindows) return
        HglProcessWatch.timing = HglProcessWatch.Timing(ms(300), ms(300), ms(1500))
        // Waits on its open stdin, using no CPU and running no tool, as a compiler waiting for a lock does.
        compiler(tested, "read line")
        val output = Recorder()
        val indicator = ProgressIndicatorBase().apply { start() }
        val build = startBuild(indicator, output)
        PlatformTestUtil.waitWithEventsDispatching("No stall was reported: ${output.text}", {
            "without using CPU or running a build tool" in output.text
        }, 30)
        assertTrue(output.text, "lock" in output.text)
        indicator.cancel()
        PlatformTestUtil.waitWithEventsDispatching("Cancel did not end the build", { build.isDone }, 30)
        assertInstanceOf(build.get(), ProcessCanceledException::class.java)
    }

    fun testFailingCompilerShowsItsFailureAsItHappens() {
        if (SystemInfo.isWindows) return
        compiler(tested, "echo 'compiling 2 modules'\necho 'error: the hgraph SDK is missing' >&2\nexit 3")
        val output = Recorder()
        val message = failure(output)
        assertTrue(message, "error: the hgraph SDK is missing" in message)
        assertFalse(message, "Version mismatch" in message)
        assertTrue(output.text, "compiling 2 modules" in output.text && "error: the hgraph SDK is missing" in output.text)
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
        PlatformTestUtil.waitWithEventsDispatching("The Build tool window got no result: $events", {
            events.any { it is FinishBuildEvent }
        }, 30)
        val output = events.filterIsInstance<OutputBuildEvent>().joinToString("") { it.message }
        assertTrue(output, "error: boom" in output && "still running" in output)
        assertInstanceOf(events.filterIsInstance<FinishBuildEvent>().single().result, FailureResult::class.java)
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
        assertEquals(HglRelease.parse("${HglCompatibility.tested}"), HglCompilerVersion.of(desktop).release)
    }

    fun testVersionParsing() {
        val reported = HglCompilerVersion.parse("/bin/hgl", "hgl 2026.12.5 (hgraph 0.9.36)\n")
        assertEquals(HglRelease(listOf(2026, 12, 5)), reported.release)
        assertEquals("0.9.36", reported.hgraph)
        assertEquals("hgl 0.2.13", HglCompilerVersion.parse("/bin/hgl", "hgl 0.2.13").described)
        assertNull(HglCompilerVersion.parse("/bin/hgl", "hgl ${HglCompatibility.tested}").mismatch())
        assertTrue(HglRelease.parse("0.2.13")!! < HglRelease.parse("2026.12.2")!!)
        assertTrue(HglRelease.parse("2026.12.10")!! > HglRelease.parse("2026.12.9")!!)
        assertTrue(HglCompilerVersion.parse("/bin/hgl", "something else").mismatch()!!.contains("did not report its version"))
    }

    fun testRunConsoleShowsProgressAndStopKillsTheTree() {
        if (SystemInfo.isWindows) return
        HglProcessWatch.stopGraceMs = 500L
        val driver = compiler(tested, "echo \$\$ > hgl.pid\nsleep 600 &\necho \$! > tool.pid\nwait")
        val command = GeneralCommandLine(driver.path, "run", "--application", "hello.main").withWorkDirectory(base)
        val handler = KillableColoredProcessHandler(command)
        val system = CopyOnWriteArrayList<String>()
        handler.addProcessListener(object : ProcessListener {
            override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
                if (outputType == ProcessOutputType.SYSTEM) system.add(event.text)
            }
        })
        HglProcessWatch.attach(handler, handler.process, command)
        handler.startNotify()
        PlatformTestUtil.waitWithEventsDispatching("Run showed no progress: $system", {
            system.any { "hgl is still running" in it }
        }, 30)
        val hgl = pid("hgl.pid")
        val tool = pid("tool.pid")
        handler.destroyProcess()
        assertEnds(hgl, "The compiler")
        // A background tool ignores the Stop's interrupt; it is killed after the grace period.
        assertEnds(tool, "Its build tool")
    }

    fun testFailedRunNamesAVersionMismatch() {
        if (SystemInfo.isWindows) return
        val driver = compiler("hgl 2099.1.1 (hgraph 9.9.9)", "echo 'error: unknown flag' >&2\nexit 2")
        val command = GeneralCommandLine(driver.path, "run").withWorkDirectory(base)
        val handler = KillableColoredProcessHandler(command)
        val system = CopyOnWriteArrayList<String>()
        handler.addProcessListener(object : ProcessListener {
            override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
                if (outputType == ProcessOutputType.SYSTEM) system.add(event.text)
            }
        })
        HglProcessWatch.attach(handler, handler.process, command)
        handler.startNotify()
        assertTrue(handler.waitFor(30_000))
        PlatformTestUtil.waitWithEventsDispatching("No mismatch note: $system", {
            system.any { "hgl 2099.1.1 (hgraph 9.9.9), newer than tested" in it }
        }, 30)
    }
}
