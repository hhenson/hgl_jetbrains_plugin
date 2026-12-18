package io.github.hhenson.hgl.run

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessOutputType
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.util.concurrency.AppExecutorUtil
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Says what a quiet compiler is doing, so Build, Run and Test never only spin. The compiler prints
 * nothing while its native build runs, so the IDE reports the time and the build tools it runs, and
 * says when the compiler neither writes, uses CPU nor runs a tool, as it does while it waits for a lock.
 *
 * [sample] reads the process tree and [clock] gives nanoseconds; tests script both.
 */
internal class HglProcessWatch(
    private val sample: () -> Sample,
    private val timing: Timing = Timing.DEFAULT,
    private val clock: () -> Long = System::nanoTime,
) {
    /** The build tools running under the compiler, by command name, and the tree's total CPU time, if the OS reports it. */
    internal data class Sample(val tools: List<String>, val cpu: Duration?)

    /** When to report: after [first] quiet nanoseconds, then every [repeat]; a stall after [stall] without work. */
    internal data class Timing(val first: Long, val repeat: Long, val stall: Long) {
        companion object {
            val DEFAULT = Timing(TimeUnit.SECONDS.toNanos(10), TimeUnit.SECONDS.toNanos(30), TimeUnit.SECONDS.toNanos(60))
        }
    }

    private val started = clock()
    @Volatile private var lastOutput = started
    private var lastReport = started
    private var lastCpu: Duration? = null
    private var activeAt = started

    /** The compiler wrote something. */
    fun output() { lastOutput = clock() }

    /** The message to show now, or null. Call it about once a second while the process runs. */
    fun poll(now: Long = clock()): String? {
        val current = sample()
        val cpu = current.cpu
        // Without CPU figures the IDE cannot tell a wait from work, so it never reports a stall.
        if (current.tools.isNotEmpty() || cpu == null || lastCpu.let { it == null || cpu > it }) activeAt = now
        lastCpu = cpu
        val first = lastReport == started
        if (now - maxOf(lastOutput, lastReport) < if (first) timing.first else timing.repeat) return null
        lastReport = now
        val elapsed = describe(now - started)
        val idle = now - maxOf(activeAt, lastOutput)
        if (idle >= timing.stall) {
            return "hgl has had no output, CPU use or build tool for ${describe(idle)} (running $elapsed). It may be waiting " +
                "for another HGL build or run of this project, which holds its build directory's lock. Stop that one, or stop this one."
        }
        val tools = current.tools.filter { it.isNotBlank() }.groupingBy { it }.eachCount()
            .entries.joinToString(", ") { (name, count) -> if (count > 1) "$name ×$count" else name }
        val running = "hgl is still running ($elapsed)" + if (tools.isEmpty()) "." else ": $tools."
        return if (first) "$running It prints its results when it ends. The first build of a project, or the first " +
            "after a compiler update, compiles C++ and can take several minutes." else running
    }

    companion object {
        /** How long a stopped Run or Test compiler and its build tools have to end before they are killed. */
        const val STOP_GRACE_MS = 5_000L

        /** How long a failed Run or Test waits for the version probe started with it. */
        private const val NOTE_WAIT_MS = 500L

        /** A watch of [process] and the tools it runs. */
        fun of(process: Process, timing: Timing = Timing.DEFAULT) = HglProcessWatch({ sampleOf(process) }, timing)

        private fun sampleOf(process: Process): Sample {
            val handle = process.toHandle()
            val children = handle.descendants().toList()
            val times = (listOf(handle) + children).map { it.info().totalCpuDuration().orElse(null) }
            val cpu = if (times.any { it == null }) null else times.fold(Duration.ZERO) { sum, time -> sum + time!! }
            val tools = children.mapNotNull { it.info().command().orElse(null)?.substringAfterLast('/')?.substringAfterLast('\\') }
            return Sample(tools, cpu)
        }

        internal fun describe(nanos: Long): String {
            val seconds = TimeUnit.NANOSECONDS.toSeconds(nanos)
            return if (seconds < 60) "$seconds s" else "${seconds / 60} min ${seconds % 60} s"
        }

        /**
         * Kills, after [graceMs], whatever is still alive of [process] and the processes it runs.
         * The tree is read now and again at the kill: a build tool whose parent has ended is no longer
         * its descendant, and one left running keeps the build directory locked.
         */
        fun killTree(process: Process, graceMs: Long) {
            val handle = process.toHandle()
            val saved = handle.descendants().toList()
            val kill = { treeToKill(handle, saved).filter(ProcessHandle::isAlive).forEach { it.destroyForcibly() } }
            if (graceMs <= 0) kill() else AppExecutorUtil.getAppScheduledExecutorService().schedule(kill, graceMs, TimeUnit.MILLISECONDS)
        }

        /**
         * [root], the processes [saved] when the stop began, and what each of them and [root] runs now:
         * a tool that outlived the compiler can have started a worker the root no longer reaches.
         */
        internal fun treeToKill(root: ProcessHandle, saved: List<ProcessHandle>): List<ProcessHandle> =
            (saved + (saved + root).filter(ProcessHandle::isAlive).flatMap { it.descendants().toList() } + root).distinct()

        /**
         * Reports progress for a Run or Test console as system text, and names the parts and versions
         * when a compiler that disagrees with this plugin fails. Reports and the version probe start with
         * the process; Stop cancels the probe. A probe that answers after the failure is reported in a
         * notification for [project], as is one that cannot run. [onProbe] hears how the probe ended, so a
         * test can tell a cancelled probe from one that ran out of time.
         */
        fun attach(
            handler: ProcessHandler, process: Process, command: GeneralCommandLine, project: Project?,
            timing: Timing = Timing.DEFAULT, graceMs: Long = STOP_GRACE_MS, onProbe: (Result<HglCompilerVersion>) -> Unit = {},
        ) {
            val watch = of(process, timing)
            val lock = Any()
            // Stop cancels the probe.
            val probing = AtomicBoolean()
            var task: ScheduledFuture<*>? = null
            var version: CompletableFuture<Result<HglCompilerVersion>>? = null
            fun start() = synchronized(lock) {
                if (task != null) return@synchronized
                version = HglCompilerVersion.cached(command)?.let { CompletableFuture.completedFuture(Result.success(it)) }
                    ?: CompletableFuture.supplyAsync({
                        if (probing.get()) Result.failure(ProcessCanceledException())
                        else runCatching { HglCompilerVersion.of(command) { probing.get() } }
                    }, AppExecutorUtil.getAppExecutorService())
                version?.thenAccept(onProbe)
                task = AppExecutorUtil.getAppScheduledExecutorService().scheduleWithFixedDelay({
                    if (!process.isAlive || handler.isProcessTerminating || handler.isProcessTerminated) {
                        synchronized(lock) { task?.cancel(false) }
                    } else {
                        // An exception would end the schedule; a process that ends while it is read is not one to report.
                        runCatching { watch.poll() }.getOrNull()?.let { handler.notifyTextAvailable("$it\n", ProcessOutputType.SYSTEM) }
                    }
                }, 1, 1, TimeUnit.SECONDS)
            }
            handler.addProcessListener(object : ProcessListener {
                override fun startNotified(event: ProcessEvent) = start()

                override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
                    if (outputType != ProcessOutputType.SYSTEM) watch.output()
                }

                override fun processWillTerminate(event: ProcessEvent, willBeDestroyed: Boolean) {
                    synchronized(lock) { task?.cancel(false) }
                    // The platform reports a process that ended by itself as one to be destroyed too; only a live one is a Stop.
                    if (willBeDestroyed && process.isAlive) {
                        // Stop owns the probe too; it first asks the compiler to end, which then waits for its build tools.
                        probing.set(true)
                        killTree(process, graceMs)
                    }
                }

                override fun processTerminated(event: ProcessEvent) {
                    val probe = synchronized(lock) { task?.cancel(false); version }
                    if (event.exitCode == 0 || handler.getUserData(ProcessHandler.TERMINATION_REQUESTED) == true) {
                        probing.set(true)
                        return
                    }
                    probe ?: return
                    // A probe that answers at once goes to the console; a slower one, to a notification.
                    val answer = try { probe.get(NOTE_WAIT_MS, TimeUnit.MILLISECONDS) } catch (_: TimeoutException) { null }
                    if (answer != null) {
                        note(answer)?.let { handler.notifyTextAvailable("\n$it\n", ProcessOutputType.SYSTEM) }
                    } else {
                        probe.thenAccept { late -> note(late)?.let { notify(project, it) } }
                    }
                }
            })
            if (handler.isStartNotified) start()
        }

        /** What a failed run says of the compiler's version: a mismatch, a known Core skew, or why it could not be read. */
        private fun note(answer: Result<HglCompilerVersion>): String? = answer.fold(
            onSuccess = { it.compatibilityNote() },
            onFailure = { if (it is ProcessCanceledException) null else "The compiler's version could not be read: ${it.message}" },
        )

        private fun notify(project: Project?, text: String) {
            if (project == null || project.isDisposed) return
            NotificationGroupManager.getInstance().getNotificationGroup("HGL compiler")
                .createNotification("HGL compiler version", text, NotificationType.WARNING).notify(project)
        }
    }
}
