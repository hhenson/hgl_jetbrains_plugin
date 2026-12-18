package io.github.hhenson.hgl.run

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessOutputType
import com.intellij.openapi.util.Key
import com.intellij.util.concurrency.AppExecutorUtil
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Says what a quiet compiler is doing, so Build, Run and Test never only spin. The compiler prints
 * nothing while its native build runs, so the IDE reports the time and the build tools it runs, and
 * says when the compiler neither uses CPU nor runs a tool, as it does while it waits for a lock.
 */
internal class HglProcessWatch(private val process: Process, private val started: Long = System.nanoTime()) {
    @Volatile private var lastOutput = started
    private var lastReport = started
    private var lastCpu: Duration? = null
    private var activeAt = started

    /** The compiler wrote something. */
    fun output() { lastOutput = System.nanoTime() }

    /** The message to show now, or null. Call it about once a second while the process runs. */
    fun poll(now: Long = System.nanoTime()): String? {
        val handle = process.toHandle()
        val children = handle.descendants().toList()
        val cpu = (listOf(handle) + children).mapNotNull { it.info().totalCpuDuration().orElse(null) }
            .fold(Duration.ZERO, Duration::plus)
        if (children.isNotEmpty() || lastCpu.let { it == null || cpu > it }) activeAt = now
        lastCpu = cpu
        val first = lastReport == started
        if (now - maxOf(lastOutput, lastReport) < if (first) timing.first else timing.repeat) return null
        lastReport = now
        val elapsed = describe(now - started)
        if (now - activeAt >= timing.stall) {
            return "hgl has run for $elapsed without using CPU or running a build tool. It may be waiting for another " +
                "HGL build or run of this project, which holds its build directory's lock. Stop that one, or stop this one."
        }
        val tools = children.mapNotNull { it.info().command().orElse(null)?.substringAfterLast('/')?.substringAfterLast('\\') }
            .filter { it.isNotBlank() }.groupingBy { it }.eachCount()
            .entries.joinToString(", ") { (name, count) -> if (count > 1) "$name ×$count" else name }
        val running = "hgl is still running ($elapsed)" + if (tools.isEmpty()) "." else ": $tools."
        return if (first) "$running It prints its results when it ends. The first build of a project, or the first " +
            "after a compiler update, compiles C++ and can take several minutes." else running
    }

    internal data class Timing(val first: Long, val repeat: Long, val stall: Long)

    companion object {
        private val defaultTiming = Timing(TimeUnit.SECONDS.toNanos(10), TimeUnit.SECONDS.toNanos(30), TimeUnit.SECONDS.toNanos(60))

        /** Tests shorten these. */
        @Volatile internal var timing = defaultTiming

        internal fun resetTiming() { timing = defaultTiming }

        internal fun describe(nanos: Long): String {
            val seconds = TimeUnit.NANOSECONDS.toSeconds(nanos)
            return if (seconds < 60) "$seconds s" else "${seconds / 60} min ${seconds % 60} s"
        }

        /** How long a stopped compiler and its build tools have to end before they are killed. */
        @Volatile internal var stopGraceMs = 5_000L

        /**
         * Kills, after [graceMs], whatever is still alive of [process] and the processes it runs now.
         * The list is taken first: a build tool whose parent has ended is no longer its descendant,
         * and one left running keeps the build directory locked.
         */
        fun killTree(process: Process, graceMs: Long) {
            val handle = process.toHandle()
            val tree = handle.descendants().toList() + handle
            val kill = { tree.filter(ProcessHandle::isAlive).forEach { it.destroyForcibly() } }
            if (graceMs <= 0) kill() else AppExecutorUtil.getAppScheduledExecutorService().schedule(kill, graceMs, TimeUnit.MILLISECONDS)
        }

        /**
         * Reports progress for a Run or Test console as system text, and names the parts and versions
         * when a compiler that disagrees with this plugin fails.
         */
        fun attach(handler: ProcessHandler, process: Process, command: GeneralCommandLine) {
            val watch = HglProcessWatch(process)
            val task = AppExecutorUtil.getAppScheduledExecutorService().scheduleWithFixedDelay({
                // An exception would end the schedule; a process that ends while it is read is not one to report.
                if (!handler.isProcessTerminating && !handler.isProcessTerminated) {
                    runCatching { watch.poll() }.getOrNull()?.let { handler.notifyTextAvailable("$it\n", ProcessOutputType.SYSTEM) }
                }
            }, 1, 1, TimeUnit.SECONDS)
            handler.addProcessListener(object : ProcessListener {
                override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
                    if (outputType != ProcessOutputType.SYSTEM) watch.output()
                }

                override fun processWillTerminate(event: ProcessEvent, willBeDestroyed: Boolean) {
                    task.cancel(false)
                    // Stop first asks the compiler to end; it then waits for its build tools.
                    if (willBeDestroyed) killTree(process, stopGraceMs)
                }

                override fun processTerminated(event: ProcessEvent) {
                    task.cancel(false)
                    if (event.exitCode == 0 || handler.getUserData(ProcessHandler.TERMINATION_REQUESTED) == true) return
                    val note = try { HglCompilerVersion.of(command).mismatch() } catch (error: Exception) { error.message }
                    if (note != null) handler.notifyTextAvailable("\n$note\n", ProcessOutputType.SYSTEM)
                }
            })
        }
    }
}
