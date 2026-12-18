package io.github.hhenson.hgl

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.KillableColoredProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessOutputType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.util.ProgressIndicatorBase
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.PlatformTestUtil
import io.github.hhenson.hgl.project.HglBuildAction
import io.github.hhenson.hgl.run.HglCompilerVersion
import io.github.hhenson.hgl.run.HglProcessWatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Build, Run and Test with real compiler processes that do not end by themselves (#249): progress,
 * stall reports and Cancel or Stop killing the process tree. They wait on real time, so they run in
 * the compiler-backed tier (HGL_TEST_CLI set); HglProcessWatchTest covers the rules on a scripted clock.
 */
class HglCompilerProcessTest : HglFakeCompilerFixture() {
    private val quick = HglProcessWatch.Timing(TimeUnit.MILLISECONDS.toNanos(300), TimeUnit.MILLISECONDS.toNanos(300),
        TimeUnit.SECONDS.toNanos(60))

    /** Runs until killed, with one build tool. */
    private val endless = "echo \$\$ > hgl.pid\nsleep 600 &\necho \$! > tool.pid\nwait"

    private fun startBuild(indicator: ProgressIndicatorBase, output: Recorder, timing: HglProcessWatch.Timing): Future<Throwable?> =
        ApplicationManager.getApplication().executeOnPooledThread<Throwable?> {
            try {
                HglBuildAction.build(project, null, indicator, output = output, timing = timing)
                null
            } catch (error: Throwable) {
                error
            }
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

    private fun systemText(handler: KillableColoredProcessHandler) = CopyOnWriteArrayList<String>().also { text ->
        handler.addProcessListener(object : ProcessListener {
            override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
                if (outputType == ProcessOutputType.SYSTEM) text.add(event.text)
            }
        })
    }

    fun testEndlessCompilerShowsProgressAndCancelKillsItsTree() {
        if (SystemInfo.isWindows) return
        compiler(tested, endless)
        val output = Recorder()
        val indicator = ProgressIndicatorBase().apply { start() }
        val build = startBuild(indicator, output, quick)
        PlatformTestUtil.waitWithEventsDispatching("Build showed no progress: ${output.text}", {
            "hgl is still running" in output.text && "sleep" in output.text
        }, 30)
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
        // Waits on its open stdin, using no CPU and running no tool, as a compiler waiting for a lock does.
        compiler(tested, "read line")
        val output = Recorder()
        val indicator = ProgressIndicatorBase().apply { start() }
        val build = startBuild(indicator, output, quick.copy(stall = TimeUnit.MILLISECONDS.toNanos(1500)))
        PlatformTestUtil.waitWithEventsDispatching("No stall was reported: ${output.text}", {
            "without output, CPU use or a build tool" in output.text
        }, 30)
        indicator.cancel()
        PlatformTestUtil.waitWithEventsDispatching("Cancel did not end the build", { build.isDone }, 30)
        assertInstanceOf(build.get(), ProcessCanceledException::class.java)
    }

    fun testRunConsoleShowsProgressAndStopKillsTheTree() {
        if (SystemInfo.isWindows) return
        val driver = compiler(tested, endless)
        val command = GeneralCommandLine(driver.path, "run", "--application", "hello.main").withWorkDirectory(base)
        val handler = KillableColoredProcessHandler(command)
        val system = systemText(handler)
        HglProcessWatch.attach(handler, handler.process, command, quick, graceMs = 0)
        handler.startNotify()
        PlatformTestUtil.waitWithEventsDispatching("Run showed no progress: $system", {
            system.any { "hgl is still running" in it }
        }, 30)
        val hgl = pid("hgl.pid")
        val tool = pid("tool.pid")
        handler.destroyProcess()
        assertEnds(hgl, "The compiler")
        // A background tool ignores the Stop's interrupt; the tree kill ends it.
        assertEnds(tool, "Its build tool")
    }

    fun testFailedRunNamesAVersionMismatch() {
        if (SystemInfo.isWindows) return
        val driver = compiler("hgl 2099.1.1 (hgraph 9.9.9)", "echo 'error: unknown flag' >&2\nexit 2")
        val command = GeneralCommandLine(driver.path, "run").withWorkDirectory(base)
        // A version read before keeps the probe the run starts within the note's wait.
        assertNotNull(HglCompilerVersion.of(command).release)
        val handler = KillableColoredProcessHandler(command)
        val system = systemText(handler)
        HglProcessWatch.attach(handler, handler.process, command)
        handler.startNotify()
        assertTrue(handler.waitFor(30_000))
        PlatformTestUtil.waitWithEventsDispatching("No mismatch note: $system", {
            system.any { "hgl 2099.1.1 (hgraph 9.9.9), newer than tested" in it }
        }, 30)
    }
}
