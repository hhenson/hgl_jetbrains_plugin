package io.github.hhenson.hgl

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.KillableColoredProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessOutputType
import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.util.ProgressIndicatorBase
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.SystemInfo
import io.github.hhenson.hgl.project.HglBuildAction
import io.github.hhenson.hgl.project.HglBuildFailure
import io.github.hhenson.hgl.project.HglBuildOutput
import io.github.hhenson.hgl.run.HglCompatibility
import io.github.hhenson.hgl.run.HglCompilerVersion
import io.github.hhenson.hgl.run.HglProcessWatch
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Build, Run and Test with real compiler processes (#249): streamed output, progress, stall reports,
 * Cancel and Stop killing the process tree, and version notes. Fake compilers block on FIFOs and the
 * test waits for their output, progress and exit events, so no step sleeps or has its own deadline;
 * the Gradle test timeout bounds a hang. They run in the compiler-backed tier (HGL_TEST_CLI set).
 * HglProcessWatchTest covers the reporting rules on a scripted clock.
 */
class HglCompilerProcessTest : HglFakeCompilerFixture() {
    // The test thread blocks on events, which the EDT must stay free to deliver.
    override fun runInDispatchThread() = false

    /** Reports at every poll; a stall only after 60 s of no work. */
    private val eager = HglProcessWatch.Timing(0, 0, TimeUnit.SECONDS.toNanos(60))

    /** Runs until killed: it prints its pid and that of one build tool, which waits on a FIFO nobody opens. */
    private val endless = "echo \"hgl \$\$\"\ncat hold.fifo > /dev/null &\necho \"tool \$!\"\nwait"

    private val started = mutableListOf<Long>()

    override fun tearDown() {
        try {
            // A failed assertion leaves no fake compiler running.
            started.mapNotNull { ProcessHandle.of(it).orElse(null) }.forEach { it.destroyForcibly() }
        } finally {
            super.tearDown()
        }
    }

    private fun fifo(name: String): File {
        val file = base.resolve(name)
        file.delete()
        assertEquals(0, ProcessBuilder("mkfifo", file.path).start().waitFor())
        return file
    }

    private fun startBuild(indicator: ProgressIndicatorBase, output: HglBuildOutput, clean: Boolean = false): Future<Throwable?> =
        ApplicationManager.getApplication().executeOnPooledThread<Throwable?> {
            try {
                HglBuildAction.build(project, null, indicator, clean = clean, output = output, timing = eager)
                null
            } catch (error: Throwable) {
                error
            }
        }

    /** The pid the compiler printed after [label], once it has printed it. */
    private fun pid(output: Recorder, label: String): Long {
        val pattern = Regex("(?m)^$label (\\d+)$")
        output.await { pattern.containsMatchIn(it) }
        return pattern.find(output.text)!!.groupValues[1].toLong().also { started.add(it) }
    }

    private fun awaitExit(pid: Long) {
        ProcessHandle.of(pid).ifPresent { it.onExit().get() }
    }

    private fun buildFailure(output: Recorder): HglBuildFailure = try {
        HglBuildAction.build(project, null, ProgressIndicatorBase().apply { start() }, output = output)
        error("The build should have failed")
    } catch (error: HglBuildFailure) {
        error
    }

    private fun console(handler: KillableColoredProcessHandler): Pair<Recorder, Recorder> {
        val stdout = Recorder()
        val system = Recorder()
        handler.addProcessListener(object : ProcessListener {
            override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
                (if (outputType == ProcessOutputType.SYSTEM) system else stdout).add(event.text)
            }
        })
        return stdout to system
    }

    fun testFailingCompilerOutputArrivesBeforeItExits() {
        if (SystemInfo.isWindows) return
        val gate = fifo("gate.fifo")
        compiler(tested, "echo 'compiling 2 modules'\nread go < gate.fifo\necho 'error: the hgraph SDK is missing' >&2\nexit 3")
        val output = Recorder()
        val build = startBuild(ProgressIndicatorBase().apply { start() }, output)
        output.await { "compiling 2 modules" in it }
        assertFalse("The build ended before the compiler was let go", build.isDone)
        gate.writeText("go\n")
        val failure = build.get() as HglBuildFailure
        assertTrue(failure.message, "error: the hgraph SDK is missing" in failure.message.orEmpty())
        // The Build view streamed the compiler's output; its summary does not repeat it.
        assertTrue(failure.summary, "exited with code 3" in failure.summary)
        assertFalse(failure.summary, "the hgraph SDK is missing" in failure.summary)
        assertTrue(output.text, "Compiler: " in output.text && tested in output.text && "hgl_core" in output.text)
    }

    fun testCancelDuringTheVersionProbeStartsNoBuild() {
        if (SystemInfo.isWindows) return
        val probing = fifo("probing.fifo")
        fifo("probe.fifo")
        script("if [ \"\$1\" = --version ]; then echo started > probing.fifo; read go < probe.fifo; echo '$tested'; exit 0; fi\ntouch ran")
        val indicator = ProgressIndicatorBase().apply { start() }
        val build = startBuild(indicator, Recorder(), clean = true)
        // Opening the FIFO waits for the probe to write to it.
        assertEquals("started", probing.readText().trim())
        indicator.cancel()
        assertInstanceOf(build.get(), ProcessCanceledException::class.java)
        assertFalse(base.resolve("ran").exists())
    }

    fun testCancelAfterTheVersionProbeStartsNoBuild() {
        if (SystemInfo.isWindows) return
        compiler(tested, "touch ran")
        val indicator = ProgressIndicatorBase().apply { start() }
        val recorder = Recorder()
        // Cancel from the progress line that follows a successful probe: only the checks after the probe can stop the build.
        val output = object : HglBuildOutput {
            override fun text(text: String, stderr: Boolean) = recorder.text(text, stderr)
            override fun progress(message: String) {
                recorder.progress(message)
                if (message.startsWith("Compiler: ")) indicator.cancel()
            }
        }
        val build = startBuild(indicator, output, clean = true)
        assertInstanceOf(build.get(), ProcessCanceledException::class.java)
        assertTrue(recorder.text, "Compiler: " in recorder.text)
        assertFalse(base.resolve("ran").exists())
    }

    fun testEndlessCompilerShowsProgressAndCancelKillsItsTree() {
        if (SystemInfo.isWindows) return
        fifo("hold.fifo")
        compiler(tested, endless)
        val output = Recorder()
        val indicator = ProgressIndicatorBase().apply { start() }
        val build = startBuild(indicator, output)
        val hgl = pid(output, "hgl")
        val tool = pid(output, "tool")
        output.await { Regex("hgl is still running \\(\\d+ s\\): cat\\.").containsMatchIn(it) }
        assertTrue(output.text, "can take several minutes" in output.text)
        indicator.cancel()
        assertInstanceOf(build.get(), ProcessCanceledException::class.java)
        awaitExit(hgl)
        awaitExit(tool)
    }

    fun testCompilerWaitingWithoutWorkIsReported() {
        if (SystemInfo.isWindows) return
        fifo("never.fifo")
        // Opens a FIFO nobody writes: no CPU, no tool, no output, as a compiler waiting for a lock.
        compiler(tested, "echo \"hgl \$\$\"\nread line < never.fifo")
        val output = Recorder()
        val indicator = ProgressIndicatorBase().apply { start() }
        val build = ApplicationManager.getApplication().executeOnPooledThread<Throwable?> {
            try {
                HglBuildAction.build(project, null, indicator, output = output, timing = HglProcessWatch.Timing(0, 0, 1))
                null
            } catch (error: Throwable) {
                error
            }
        }
        val hgl = pid(output, "hgl")
        output.await { "no output, CPU use or build tool" in it }
        indicator.cancel()
        assertInstanceOf(build.get(), ProcessCanceledException::class.java)
        awaitExit(hgl)
    }

    fun testOlderCompilerStopsBeforeBuilding() {
        if (SystemInfo.isWindows) return
        val driver = compiler("hgl 2026.11.1 (hgraph 0.9.30)", "touch ran")
        val message = failure()
        assertTrue(message, "Version mismatch" in message && "${driver.path} is hgl 2026.11.1 (hgraph 0.9.30)" in message)
        assertTrue(message, "Core: " in message)
        assertFalse(base.resolve("ran").exists())
    }

    fun testNewerCompilerFailureNamesTheVersionsOnce() {
        if (SystemInfo.isWindows) return
        val driver = compiler("hgl 2099.1.1 (hgraph 9.9.9)", "echo \"error: unexpected argument '--frobnicate' found\" >&2\nexit 2")
        val output = Recorder()
        val failure = buildFailure(output)
        val message = failure.message.orEmpty()
        assertTrue(message, "unexpected argument '--frobnicate'" in message)
        assertTrue(message, "${driver.path} is hgl 2099.1.1 (hgraph 9.9.9), newer than tested" in message)
        // The view shows the note once, before the compiler's output; the summary holds the exit code only.
        assertEquals(output.text, 1, Regex("newer than tested").findAll(output.text).count())
        assertEquals(output.text, 1, Regex("Core:").findAll(output.text).count())
        assertTrue(output.text, output.text.indexOf("newer than tested") < output.text.indexOf("unexpected argument '--frobnicate'"))
        assertEquals("hgl build exited with code 2.", failure.summary)
        // The notification carries the output and the note.
        assertEquals(message, 1, Regex("newer than tested").findAll(message).count())
    }

    fun testGuidanceFailureSummaryKeepsTheExitCode() {
        if (SystemInfo.isWindows) return
        compiler(tested, "echo \"error: unexpected argument '--compile-commands' found\" >&2\nexit 2")
        val failure = buildFailure(Recorder())
        assertTrue(failure.summary, failure.summary.startsWith("hgl build exited with code 2.\n") &&
            "must support hgl build --compile-commands" in failure.summary)
        assertFalse(failure.summary, "unexpected argument" in failure.summary)
    }

    fun testTestedCompilerBuildReportsCoreSkewOnlyWhenPinsDiffer() {
        if (SystemInfo.isWindows) return
        compiler(tested, "echo 'error: type mismatch' >&2\nexit 1")
        val output = Recorder()
        val failure = buildFailure(output)
        val message = failure.message.orEmpty()
        assertFalse(message, "Version mismatch" in message)
        assertEquals("hgl build exited with code 1.", failure.summary)
        if (HglCompatibility.core == HglCompatibility.testedCore) {
            assertFalse(output.text, "Core skew" in output.text)
            assertFalse(message, "Core skew" in message)
            return
        }
        val core = "bundles hgl_core ${HglCompatibility.testedCore.take(7)}"
        // Once in the view, once in the notification, and not again in the summary.
        assertEquals(output.text, 1, Regex("Core skew").findAll(output.text).count())
        assertEquals(output.text, 1, Regex(Regex.escape(core)).findAll(output.text).count())
        assertTrue(output.text, "which hgl ${HglCompatibility.tested} (hgraph ${HglCompatibility.testedHgraph}) does not report" in output.text)
        assertEquals(message, 1, Regex("Core skew").findAll(message).count())
    }

    fun testOnlyAVersionThatWasReadIsKept() {
        if (SystemInfo.isWindows) return
        // The same file answers once it is ready, as a compiler does after a slow first start.
        val driver = script("if [ -e ready ]; then echo '$tested'; else echo 'starting' >&2; exit 1; fi")
        val command = GeneralCommandLine(driver.path).withWorkDirectory(base)
        assertNull(HglCompilerVersion.of(command).release)
        assertNull(HglCompilerVersion.cached(command))
        base.resolve("ready").writeText("")
        assertEquals(HglCompatibility.tested, HglCompilerVersion.of(command).release)
        base.resolve("ready").delete()
        assertEquals(HglCompatibility.tested, HglCompilerVersion.of(command).release)
    }

    fun testRunConsoleShowsProgressAndStopKillsTheTree() {
        if (SystemInfo.isWindows) return
        fifo("hold.fifo")
        val driver = compiler(tested, endless)
        val command = GeneralCommandLine(driver.path, "run", "--application", "hello.main").withWorkDirectory(base)
        val handler = KillableColoredProcessHandler(command)
        val (stdout, system) = console(handler)
        HglProcessWatch.attach(handler, handler.process, command, project, eager, graceMs = 200)
        handler.startNotify()
        val hgl = pid(stdout, "hgl")
        val tool = pid(stdout, "tool")
        system.await { "hgl is still running" in it && "cat" in it }
        handler.destroyProcess()
        awaitExit(hgl)
        // A background tool ignores the Stop's interrupt; the tree kill after the grace ends it.
        awaitExit(tool)
    }

    fun testFailedRunNamesAVersionMismatchInTheConsole() {
        if (SystemInfo.isWindows) return
        val driver = compiler("hgl 2099.1.1 (hgraph 9.9.9)", "echo 'error: unknown flag' >&2\nexit 2")
        val command = GeneralCommandLine(driver.path, "run").withWorkDirectory(base)
        assertNotNull(HglCompilerVersion.of(command).release)
        val handler = KillableColoredProcessHandler(command)
        val (_, system) = console(handler)
        HglProcessWatch.attach(handler, handler.process, command, project)
        handler.startNotify()
        system.await { "hgl 2099.1.1 (hgraph 9.9.9), newer than tested" in it }
    }

    fun testFailedRunWithTheTestedCompilerReportsCoreSkewOnlyWhenPinsDiffer() {
        if (SystemInfo.isWindows) return
        val driver = compiler(tested, "echo 'error: type mismatch' >&2\nexit 1")
        val command = GeneralCommandLine(driver.path, "run").withWorkDirectory(base)
        assertNotNull(HglCompilerVersion.of(command).release)
        val handler = KillableColoredProcessHandler(command)
        val (_, system) = console(handler)
        HglProcessWatch.attach(handler, handler.process, command, project)
        handler.startNotify()
        handler.waitFor()
        assertEquals(system.text, HglCompatibility.core != HglCompatibility.testedCore, "Core skew" in system.text)
        assertFalse(system.text, "Version mismatch" in system.text)
    }

    fun testStopCancelsTheVersionProbeOfARun() {
        if (SystemInfo.isWindows) return
        val probing = fifo("probing.fifo")
        fifo("probe.fifo")
        fifo("hold.fifo")
        // The probe prints its pid, then waits on a FIFO nobody writes; the run waits on another.
        val driver = script("if [ \"\$1\" = --version ]; then echo \"\$\$\" > probing.fifo; read go < probe.fifo; echo '$tested'; exit 0; fi\n" +
            "echo run\nread go < hold.fifo")
        val command = GeneralCommandLine(driver.path, "run").withWorkDirectory(base)
        val handler = KillableColoredProcessHandler(command)
        val (stdout, system) = console(handler)
        val probed = CompletableFuture<Result<HglCompilerVersion>>()
        HglProcessWatch.attach(handler, handler.process, command, project, eager, graceMs = 200, onProbe = { probed.complete(it) })
        handler.startNotify()
        // Opening the FIFO waits for the probe to write to it.
        val probe = probing.readText().trim().toLong().also { started.add(it) }
        stdout.await { "run" in it }
        handler.destroyProcess()
        // The probe ends because Stop cancelled it, not because its own time ran out (that is a version with no answer).
        assertInstanceOf(probed.get().exceptionOrNull(), ProcessCanceledException::class.java)
        awaitExit(probe)
        handler.waitFor()
        assertFalse(system.text, "version could not be read" in system.text)
    }

    fun testSlowProbeAfterAFailedRunIsANotification() {
        if (SystemInfo.isWindows) return
        val probe = fifo("probe.fifo")
        val driver = script("if [ \"\$1\" = --version ]; then read go < probe.fifo; echo 'hgl 2099.1.1 (hgraph 9.9.9)'; exit 0; fi\n" +
            "echo 'error: unknown flag' >&2\nexit 2")
        val notified = Recorder()
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) = notified.add(notification.content + "\n")
        })
        val command = GeneralCommandLine(driver.path, "run").withWorkDirectory(base)
        val handler = KillableColoredProcessHandler(command)
        val (_, system) = console(handler)
        HglProcessWatch.attach(handler, handler.process, command, project)
        handler.startNotify()
        handler.waitFor()
        assertFalse(system.text, "newer than tested" in system.text)
        // The probe answers only now, after the run's failure was reported.
        probe.writeText("go\n")
        notified.await { "hgl 2099.1.1 (hgraph 9.9.9), newer than tested" in it }
    }
}
