package io.github.hhenson.hgl

import com.intellij.execution.ExecutionException
import io.github.hhenson.hgl.debug.HglDebugPlan
import io.github.hhenson.hgl.debug.HglDebugResults
import io.github.hhenson.hgl.debug.HglNaming
import junit.framework.TestCase
import com.google.gson.Gson
import java.nio.file.Files
import java.nio.file.Path

class HglDebugPlanTest : TestCase() {
    fun testLaunchesPreserveCompilerOrderAndArguments() {
        val data = """{"executable":"/bin/test","arguments":["arg one","--two"],"workingDirectory":"/work","environment":{"K":"V"}}"""
        val app = HglDebugPlan.parse("""{"version":1,${data.drop(1)}""", testRun = false).launches.single()
        val launch = data.dropLast(1) + ""","module":"second","tests":["second::b","second::a"],"resultsFile":"/work/results"}"""
        val plan = HglDebugPlan.parse("""{"version":1,"launches":[$launch],"skipped":[{"name":"first::c","reason":"unavailable"}]}""", true)
        assertFalse(app.arguments.containsKey("sourceMap"))
        assertEquals(app.arguments, plan.launches.single().arguments)
        assertEquals(listOf("arg one", "--two"), app.arguments["args"])
        assertEquals(listOf("second::b", "second::a"), plan.launches.single().tests)
        assertEquals(Path.of("/work/results"), plan.launches.single().resultsFile)
        assertEquals(listOf("first::c: unavailable"), plan.skipped)
        assertTrue(HglDebugPlan.parse("""{"version":1,"launches":[],"skipped":[]}""", true).launches.isEmpty())
        try {
            HglDebugPlan.parse("""{"version":1,"launches":[{}],"skipped":[]}""", true)
            fail("Missing launch fields must fail the build")
        } catch (_: ExecutionException) { }
    }

    fun testSuffixedNativeNamesAreShownAsWritten() {
        val names = mapOf("price_hgl" to "price", "price_hgl_hgl" to "price_hgl", "a_1hgl_hgl" to "a_1hgl",
            "add_1_1hgl" to "add_", "_1kept_1hgl" to "_kept", "a_1_1b_1hgl" to "a__b", "out_" to "out_",
            "price_hgl_place_" to "price_hgl_place_", "_hgl" to "_hgl")
        for ((native, written) in names) assertEquals(native, written, HglNaming.SUFFIXED.hglName(native))
    }

    fun testUnsuffixedCompilerNamesAreKept() {
        for (name in listOf("price", "price_hgl", "a_1hgl", "add_", "out_")) {
            assertEquals(name, HglNaming.WRITTEN.hglName(name))
        }
    }

    fun testCompilerVersionSelectsTheNamingScheme() {
        for (release in listOf("2025.13.9", "2026.9.7", "2026.12.1", "2026.12.2")) {
            assertEquals(release, HglNaming.WRITTEN, HglNaming.fromVersion("hgl $release (hgraph 0.9.35)\n"))
        }
        for (release in listOf("2026.12.3", "2026.12.10", "2027.1.1")) {
            assertEquals(release, HglNaming.SUFFIXED, HglNaming.fromVersion("hgl $release (hgraph 0.9.35)\n"))
        }
        for (output in listOf("", "hgl dev", "other 2027.1.1", "hgl 9999999999.1.1")) {
            assertEquals(output, HglNaming.WRITTEN, HglNaming.fromVersion(output))
        }
    }

    fun testNativeSourceMappingsArePerLaunchAndPreservePathPairs() {
        val program = """
            "executable":"host", "arguments":[], "workingDirectory":".", "environment":{}
        """.trimIndent()
        val roots = """{"/build/src":"/installed engine/src","/build":"/installed engine"}"""
        val pairs = listOf(listOf("/build/src", "/installed engine/src"), listOf("/build", "/installed engine"))
        val app = HglDebugPlan.parse("""{"version":1,$program,"sourceMap":$roots}""", testRun = false)
        assertEquals(pairs, app.launches.single().arguments["sourceMap"])

        val testReport = """
            {"version":1,"skipped":[],"launches":[
              {"module":"first", $program, "sourceMap":$roots, "tests":[], "resultsFile":"first.results"},
              {"module":"second", $program, "tests":[], "resultsFile":"second.results"}
            ]}
        """.trimIndent()
        val tests = HglDebugPlan.parse(testReport, testRun = true)
        assertEquals(pairs, tests.launches.first().arguments["sourceMap"])
        assertFalse(tests.launches.last().arguments.containsKey("sourceMap"))
    }

    fun testFormatterIsLoadedOnlyFromTheSdkSelectedForEachLaunch() {
        val sdk = Files.createTempDirectory("hgl SDK ")
        try {
            val dir = Files.createDirectories(sdk.resolve("share/hgraph/debugger"))
            val script = Files.createFile(dir.resolve("hgraph_lldb.py"))
            Files.createFile(dir.resolve("hgraph_debug_common.py"))
            val program = """"executable":"app","arguments":[],"workingDirectory":".","environment":{}"""
            fun launch(path: String) = """{$program,"hgraph":{"sdk":${Gson().toJson(path)}}}"""
            fun application(path: String) = HglDebugPlan.parse(
                launch(path).replaceFirst("{", """{"version":1,"""), false).launches.single().arguments
            assertNull(application(sdk.toString())["initCommands"])
            Files.createFile(dir.resolve("hgraph_lldb_endpoints.py"))
            val commands = listOf("command script import \"" + script.toString().replace("\\", "\\\\") + "\"")
            assertEquals(commands, application(sdk.toString())["initCommands"])
            assertNull(application(".")["initCommands"])
            val groups = listOf(sdk.toString(), sdk.resolve("missing").toString()).mapIndexed { i, path ->
                launch(path).dropLast(1) + ""","module":"m$i","tests":[],"resultsFile":"r$i"}"""
            }
            val report = """{"version":1,"skipped":[],"launches":[${groups.joinToString(",")}]}"""
            assertEquals(listOf(commands, null), HglDebugPlan.parse(report, true).launches.map { it.arguments["initCommands"] })
            val inspector = Files.createFile(dir.resolve("hgraph_lldb_graph.py"))
            val launches = HglDebugPlan.parse(report, true).launches
            assertEquals(listOf(true, false), launches.map { it.graphInspection })
            val inspectorCommand = "command script import \"" + inspector.toString().replace("\\", "\\\\") + "\""
            assertEquals(commands + inspectorCommand, launches.first().arguments["initCommands"])
            assertNull(launches.last().arguments["initCommands"])
        } finally {
            sdk.toFile().deleteRecursively()
        }
    }

    fun testMalformedNativeSourceMapIsReportedAsAnInvalidLaunch() {
        for (map in listOf("[]", """{"/build":12}""")) {
            val report = """{"version":1,"executable":"app","arguments":[],"workingDirectory":".","environment":{},"sourceMap":$map}"""
            try {
                HglDebugPlan.parse(report, testRun = false)
                fail("Accepted invalid sourceMap $map")
            } catch (e: ExecutionException) {
                assertTrue(e.message.orEmpty().contains("Invalid debug launch"))
            }
        }
    }

    fun testFailedCompilerChecksPreserveDiagnosticsAndOtherLaunches() {
        val skipped = """{"name":"demo::skipped","reason":"unavailable"}"""
        val failed = """{"name":"demo::missing","reason":"line 8\nexpected type.mismatch","status":"failed"}"""
        val launch = """{"module":"demo","executable":"host","arguments":[],"workingDirectory":".","environment":{},"tests":["demo::ok"],"resultsFile":"results"}"""
        for (launches in listOf("", launch)) {
            val report = """{"version":1,"launches":[$launches],"skipped":[$skipped,$failed]}"""
            val plan = HglDebugPlan.fromBuild(1, report, "", true)
            assertEquals(listOf("demo::missing: line 8\nexpected type.mismatch"), plan.failed)
            assertEquals(listOf("demo::skipped: unavailable"), plan.skipped)
            assertEquals(if (launches.isEmpty()) emptyList() else listOf("demo::ok"), plan.launches.flatMap { it.tests })
        }
    }

    fun testUnusableBuildsDoNotLaunch() {
        val empty = """{"version":1,"launches":[],"skipped":[]}"""
        fun error(code: Int, stdout: String, stderr: String, testRun: Boolean = true): String {
            try {
                HglDebugPlan.fromBuild(code, stdout, stderr, testRun)
            } catch (e: ExecutionException) {
                return e.message.orEmpty()
            }
            throw AssertionError("Accepted an unusable build")
        }
        assertEquals("file.hgl:4: source error", error(1, "", "file.hgl:4: source error"))
        assertEquals("native build failed", error(2, empty, "native build failed"))
        assertEquals("application failed", error(1, empty, "application failed", testRun = false))
        assertEquals("old application diagnostic", error(1, "old application diagnostic", "", testRun = false))
        assertTrue(error(1, empty, "").contains("without a failed case"))
        assertTrue(error(1, "invalid", "").contains("Invalid debug launch"))
        assertTrue(error(2, "", "unexpected argument '--debug-build'").contains("requires a compiler"))
    }

    fun testOnlyTerminalResultsAdvanceTheGroup() {
        val tests = listOf("prices::a", "prices::b")
        val partial = listOf("start 0", "passed 0", "start 1", "passed 8", "garbage")
        assertFalse(HglDebugResults(tests, partial).complete)
        val failed = HglDebugResults(tests, partial + "failed 1 12 first\\nsecond")
        assertTrue(failed.complete)
        assertEquals(listOf("prices::b: failed 12 first\nsecond"), failed.failures)
        val unloaded = HglDebugResults(tests, partial + "unloaded 1 missing")
        assertTrue(unloaded.complete)
        assertEquals(listOf("prices::b: unloaded missing"), unloaded.failures)
    }

    fun testTraceDifferenceFailsTheCaseAndAdvancesTheGroup() {
        val detail = "the traces differ at 0s from the start: the eval has 7, and the trace written out has 99"
        val results = HglDebugResults(listOf("alpha::sample"), listOf("start 0", "difference 0 5 $detail"))
        assertTrue(results.complete)
        assertEquals(listOf("alpha::sample: difference 5 $detail"), results.failures)
    }

    fun testUnknownOutcomeReportsTheOriginalLineForItsCase() {
        val line = "mismatch 1 5 first\\nsecond  "
        val results = HglDebugResults(listOf("alpha::a", "alpha::b"), listOf("passed 0", "start 1", line))
        assertTrue(results.complete)
        assertEquals(listOf("alpha::b: $line"), results.failures)
    }

    fun testRunRecordsAndInvalidTestNumbersDoNotCompleteACase() {
        val lines = listOf("start 0", "eval 0 4", "cell 0 0 7 ", "ended 0", "broke 0 -",
            "mismatch -1", "mismatch 1", "mismatch x", " 0")
        val results = HglDebugResults(listOf("alpha::sample"), lines)
        assertFalse(results.complete)
        assertTrue(results.failures.isEmpty())
    }

    fun testOnlyTerminatedRecordsCompleteACase() {
        fun complete(text: String) = HglDebugResults.read(listOf("alpha::sample"), text.toByteArray()).complete
        assertTrue(complete("start 0\npassed 0\n"))
        assertTrue(complete("start 0\r\npassed 0\r\n"))
        for (text in listOf("", "passed 0", "start 0\npassed 0", "start 0\npassed 0\r", "start 0\npassed 0\rrest\n")) {
            assertFalse(text, complete(text))
        }
    }

    fun testCutUtf8TailKeepsEarlierFailures() {
        val bytes = "failed 0 5 caf\u00e9\nfailed 1 6 \u00e9".toByteArray().dropLast(1).toByteArray()
        val results = HglDebugResults.read(listOf("alpha::a", "alpha::b"), bytes)
        assertFalse(results.complete)
        assertEquals(listOf("alpha::a: failed 5 caf\u00e9"), results.failures)
    }

    fun testInvalidUtf8RecordIsIgnoredOnItsOwn() {
        fun read(vararg records: ByteArray) =
            HglDebugResults.read(listOf("alpha::a", "alpha::b"), records.fold(ByteArray(0), ByteArray::plus))
        val invalid = "passed 1 ".toByteArray() + 0xff.toByte() + '\n'.code.toByte()
        val failed = "failed 0 5 first\n".toByteArray()
        for (results in listOf(read(failed, invalid), read(invalid, failed))) {
            assertFalse(results.complete)
            assertEquals(listOf("alpha::a: failed 5 first"), results.failures)
        }
        assertTrue(read(failed, invalid, "passed 1\n".toByteArray()).complete)
    }

    fun testMalformedIndicesAreIgnoredForEveryOutcome() {
        for (index in listOf("-0", "", "0x0", "\u0660", "4294967296")) {
            for (outcome in listOf("passed", "failed", "mismatch")) {
                val record = "$outcome $index"
                val results = HglDebugResults.read(listOf("alpha::sample"), "start 0\n$record\n".toByteArray())
                assertFalse(record, results.complete)
                assertTrue(record, results.failures.isEmpty())
            }
        }
    }
}
