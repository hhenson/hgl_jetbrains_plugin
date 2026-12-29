package io.github.hhenson.hgl

import com.google.gson.JsonParser
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.io.NioFiles
import io.github.hhenson.hgl.debug.lldbCommandLine
import io.github.hhenson.hgl.run.hglCommandLine
import java.nio.file.Files
import java.nio.file.Path

/** Isolate native launch and source lookup from DAP and the IDE breakpoint manager. */
class HglLldbTest : HglEditorFixture() {
    override fun runInDispatchThread() = false

    fun testBundledLldbStopsInApplication() {
        if (!SystemInfo.isLinux) return
        val lldb = Path.of(lldbCommandLine().exePath).resolveSibling("lldb")
        check(Files.isExecutable(lldb)) { "No executable LLDB at $lldb" }
        val root = Files.createTempDirectory("hgl-lldb-")
        try {
            val sources = Files.createDirectory(root.resolve("debug sources"))
            val line = writeDebugApplication(sources) + 1
            val command = hglCommandLine(System.getenv("HGL_TEST_CLI"))
                .withWorkDirectory(root.toFile())
                .withParameters("run", "--application", "demo.backtest", "--target", "hgraph",
                    "--debug-build", Files.createDirectory(root.resolve("build")).toString(), "--", sources.toString())
            val build = CapturingProcessHandler(command).runProcess()
            assertEquals(build.stderr, 0, build.exitCode)
            val launch = JsonParser.parseString(build.stdout).asJsonObject

            fun probe(runtime: Path?): String? {
                val debugger = GeneralCommandLine(lldb.toString())
                    .withWorkDirectory(launch["workingDirectory"].asString)
                    .withParameters("--no-lldbinit", "--batch", "--no-use-colors",
                        "-o", "breakpoint set --file nodes.hgl --line $line",
                        "-o", "run", "-o", "frame info", "--", launch["executable"].asString)
                for (arg in launch["arguments"].asJsonArray) debugger.addParameter(arg.asString)
                for ((key, value) in launch["environment"].asJsonObject.entrySet()) {
                    debugger.withEnvironment(key, value.asString)
                }
                if (runtime != null) debugger.withEnvironment("XDG_RUNTIME_DIR", runtime.toString())
                val result = CapturingProcessHandler(debugger).runProcess(30_000)
                val mode = if (runtime == null) "inherited" else "private"
                val output = result.stdout + result.stderr
                val hit = !result.isTimeout && result.exitCode == 0 && "stop reason = breakpoint" in output &&
                    Regex("""frame #0:.*nodes\.hgl:$line\b""").containsMatchIn(output)
                val summary = "LLDB XDG_RUNTIME_DIR=$mode exit=${result.exitCode} timeout=${result.isTimeout} hit=$hit"
                println(summary)
                return if (hit) null else "$summary\n${output.takeLast(3000)}"
            }

            // Keep the binary and working directory fixed across the two launches.
            val failures = listOfNotNull(probe(null), probe(Files.createTempDirectory(root, "runtime-")))
            assertTrue(failures.joinToString("\n"), failures.isEmpty())
        } finally {
            NioFiles.deleteRecursively(root)
        }
    }
}
