package io.github.hhenson.hgl

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessOutput
import com.intellij.execution.process.ProcessOutputType
import com.intellij.openapi.util.Key
import com.intellij.testFramework.PlatformTestUtil
import io.github.hhenson.hgl.run.HGL_CONSOLE_DIAGNOSTIC_LIMIT
import java.util.function.BooleanSupplier

private const val STALL_SECONDS = 150
private val phaseSteps = setOf("begin", "advance", "end")

internal class HglCompilerConsoleCapture : ProcessListener {
    private val stdout = OutputTail()
    private val stderr = OutputTail()
    private val progressLine = StringBuilder()
    private var longLine = false
    private var lastPhase: JsonObject? = null
    private var progress = 0L
    private var status = ""
    private var exitCode: Int? = null

    @Synchronized
    override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
        val text = event.text
        when {
            ProcessOutputType.isStdout(outputType) -> stdout.append(text)
            ProcessOutputType.isStderr(outputType) -> {
                stderr.append(text)
                readProgress(text)
            }
            outputType == ProcessOutputType.SYSTEM -> status = text.takeLast(HGL_CONSOLE_DIAGNOSTIC_LIMIT)
        }
    }

    @Synchronized
    override fun processTerminated(event: ProcessEvent) {
        exitCode = event.exitCode
    }

    fun awaitExit(
        name: String,
        wait: (BooleanSupplier, Int) -> Boolean = { ready, seconds ->
            PlatformTestUtil.tryWaitWithEventsDispatching(ready, seconds) {}
        },
    ): ProcessOutput {
        var seen = 0L
        while (true) {
            wait(BooleanSupplier { synchronized(this) { exitCode != null || progress != seen } }, STALL_SECONDS)
            // The platform can report timeout before checking events delivered during the last dispatch.
            synchronized(this) {
                exitCode?.let { code ->
                    if (stdout.truncated) {
                        throw AssertionError("hgl stdout exceeded $HGL_CONSOLE_DIAGNOSTIC_LIMIT characters in $name\n${diagnostics()}")
                    }
                    return ProcessOutput().also {
                        it.appendStdout(stdout.render())
                        it.appendStderr(stderr.render())
                        it.exitCode = code
                    }
                }
                if (progress == seen) {
                    throw AssertionError("hgl made no progress for $STALL_SECONDS seconds in $name\n${diagnostics()}")
                }
                seen = progress
            }
        }
    }

    private fun diagnostics() = "$status\nstdout:\n${stdout.render()}\nstderr:\n${stderr.render()}"

    private fun readProgress(text: String) {
        var start = 0
        while (start < text.length) {
            val newline = text.indexOf('\n', start)
            val end = if (newline < 0) text.length else newline
            longLine = longLine || end - start > HGL_CONSOLE_DIAGNOSTIC_LIMIT - progressLine.length
            if (!longLine) progressLine.append(text, start, end)
            if (newline < 0) return
            if (!longLine && progressLine.startsWith("{")) recordPhase(progressLine.toString())
            progressLine.clear()
            longLine = false
            start = newline + 1
        }
    }

    private fun recordPhase(line: String) {
        val phase = runCatching {
            JsonParser.parseString(line).asJsonObject.takeIf {
                it["version"]?.asInt == 1 && it["event"]?.asString == "phase" &&
                    it["phase"]?.asString != null && it["step"]?.asString in phaseSteps
            }
        }.getOrNull() ?: return
        phase.remove("elapsed")
        if (phase != lastPhase) {
            lastPhase = phase
            progress++
        }
    }

    private class OutputTail {
        private val buffer = StringBuilder()
        var truncated = false
            private set

        fun append(text: String) {
            val start = (text.length - HGL_CONSOLE_DIAGNOSTIC_LIMIT).coerceAtLeast(0)
            val discard = (buffer.length + (text.length - start) - HGL_CONSOLE_DIAGNOSTIC_LIMIT).coerceAtLeast(0)
            truncated = truncated || start > 0 || discard > 0
            buffer.delete(0, discard)
            buffer.append(text, start, text.length)
        }

        fun render() = if (truncated) "[earlier output truncated]\n$buffer" else buffer.toString()
    }
}
