package io.github.hhenson.hgl.debug

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.execution.ExecutionException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

internal data class HglDebugLaunch(
    val arguments: Map<String, Any>,
    val module: String? = null,
    val tests: List<String> = emptyList(),
    val resultsFile: Path? = null,
    val graphInspection: Boolean = false,
)

internal data class HglDebugPlan(
    val launches: List<HglDebugLaunch>,
    val skipped: List<String>,
    val failed: List<String>,
) {
    companion object {
        fun fromBuild(exitCode: Int, stdout: String, stderr: String, testRun: Boolean): HglDebugPlan {
            if (exitCode == 0) return parse(stdout, testRun)
            if (testRun && exitCode == 1 && stdout.isNotBlank()) {
                val plan = parse(stdout, true)
                if (plan.failed.isNotEmpty()) return plan
                throw ExecutionException(stderr.trim().ifEmpty { "HGL test debug build exited 1 without a failed case." })
            }
            val message = if (testRun) stderr else stderr.ifBlank { stdout }
            val diagnostic = message.trim().ifEmpty { "HGL debug build exited with code $exitCode." }
            if (testRun && "unexpected argument '--debug-build'" in diagnostic) {
                throw ExecutionException("Debug Tests requires a compiler with hgl test --debug-build.\n$diagnostic")
            }
            throw ExecutionException(diagnostic)
        }

        fun parse(report: String, testRun: Boolean): HglDebugPlan {
            try {
                val data = JsonParser.parseString(report).asJsonObject
                if (data["version"]?.asInt != 1) throw ExecutionException("Unsupported HGL debug launch version.")
                if (!testRun) return HglDebugPlan(listOf(launch(data, false)), emptyList(), emptyList())
                val launches = data["launches"].asJsonArray.map {
                    launch(it.asJsonObject, true)
                }
                val skipped = mutableListOf<String>()
                val failed = mutableListOf<String>()
                for (entry in data["skipped"].asJsonArray) {
                    val item = entry.asJsonObject
                    val outcomes = if (item["status"]?.asString == "failed") failed else skipped
                    outcomes.add("${item["name"].asString}: ${item["reason"].asString}")
                }
                return HglDebugPlan(launches, skipped, failed)
            } catch (error: RuntimeException) {
                throw ExecutionException("Invalid debug launch description from the HGL compiler.", error)
            }
        }

        private fun launch(data: JsonObject, test: Boolean): HglDebugLaunch {
            val scripts = debuggerScripts(data)
            val args = arguments(data, scripts)
            val graph = scripts.any { it.fileName.toString() == "hgraph_lldb_graph.py" }
            if (!test) return HglDebugLaunch(args, graphInspection = graph)
            return HglDebugLaunch(args, data["module"].asString, data["tests"].asJsonArray.map { it.asString },
                Path.of(data["resultsFile"].asString), graph)
        }

        private fun arguments(launch: JsonObject, scripts: List<Path>): Map<String, Any> = buildMap {
            put("program", launch["executable"].asString)
            put("args", launch["arguments"].asJsonArray.map { it.asString })
            put("cwd", launch["workingDirectory"].asString)
            put("env", launch["environment"].asJsonObject.entrySet().associate { it.key to it.value.asString })
            if (scripts.isNotEmpty()) put("initCommands", scripts.map { script ->
                val path = script.toString().replace("\\", "\\\\").replace("\"", "\\\"")
                "command script import \"$path\""
            })
            launch["sourceMap"]?.let { mappings ->
                // lldb-dap expects ordered [build root, installed root] pairs.
                put("sourceMap", mappings.asJsonObject.entrySet().map { (from, to) ->
                    require(to.isJsonPrimitive && to.asJsonPrimitive.isString) { "Expected a source map path." }
                    listOf(from, to.asString)
                })
            }
        }

        private fun debuggerScripts(launch: JsonObject): List<Path> {
            val sdk = launch.get("hgraph")?.takeIf { it.isJsonObject }?.asJsonObject
                ?.get("sdk")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: return emptyList()
            if (sdk.any { it.isISOControl() || it == '`' }) return emptyList()
            val root = try { Path.of(sdk) } catch (_: InvalidPathException) { return emptyList() }
            if (!root.isAbsolute) return emptyList()
            val directory = root.resolve("share/hgraph/debugger")
            val script = directory.resolve("hgraph_lldb.py")
            // Older SDKs have a printer but cannot resolve passive scalar inputs.
            val files = listOf(script, directory.resolve("hgraph_lldb_endpoints.py"), directory.resolve("hgraph_debug_common.py"))
            if (!files.all { Files.isRegularFile(it) }) return emptyList()
            return listOf(script, directory.resolve("hgraph_lldb_graph.py")).filter { Files.isRegularFile(it) }
        }
    }
}

/** A stopped or crashed test host can leave a partial results file. */
internal class HglDebugResults(tests: List<String>, lines: List<String>) {
    private val outcomes = arrayOfNulls<String>(tests.size)
    init {
        for (line in lines) {
            val fields = line.split(' ', limit = 3)
            // toIntOrNull alone also accepts -0 and non-ASCII digits.
            val i = fields.getOrNull(1)?.takeIf(INDEX::matches)?.toIntOrNull() ?: continue
            if (i !in tests.indices) continue
            when (fields[0]) {
                "", "start", "eval", "cell", "ended", "broke" -> continue
                "passed" -> outcomes[i] = ""
                "failed", "difference", "unloaded" -> {
                    val detail = unescape(fields.getOrElse(2) { "" })
                    outcomes[i] = "${tests[i]}: ${fields[0]} $detail".trimEnd()
                }
                // Keep a newer host's outcome visible without guessing its format.
                else -> outcomes[i] = "${tests[i]}: $line"
            }
        }
    }
    // The native test host escapes backslashes, newlines and carriage returns in one record.
    private fun unescape(value: String): String = buildString {
        val chars = value.iterator()
        while (chars.hasNext()) {
            val c = chars.nextChar()
            if (c != '\\' || !chars.hasNext()) append(c)
            else append(when (val escaped = chars.nextChar()) {
                'n' -> '\n'
                'r' -> '\r'
                else -> escaped
            })
        }
    }

    val complete get() = outcomes.all { it != null }
    val failures get() = outcomes.filterNotNull().filter(String::isNotEmpty)

    companion object {
        private val INDEX = Regex("\\+?[0-9]+")

        /** Reads newline-terminated records. Drops an unfinished last record and any that is not valid UTF-8. */
        fun read(tests: List<String>, bytes: ByteArray): HglDebugResults {
            val lines = mutableListOf<String>()
            var start = 0
            for (end in bytes.indices) {
                if (bytes[end] != '\n'.code.toByte()) continue
                try {
                    // The host escapes carriage returns, so a raw one before the newline is a CRLF ending.
                    lines.add(bytes.decodeToString(start, end, throwOnInvalidSequence = true).removeSuffix("\r"))
                } catch (_: CharacterCodingException) { }
                start = end + 1
            }
            return HglDebugResults(tests, lines)
        }
    }
}
