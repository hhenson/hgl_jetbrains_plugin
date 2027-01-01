package io.github.hhenson.hgl

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.intellij.execution.ExecutionResult
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.execution.ui.RunContentManager
import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import com.intellij.platform.dap.DebugAdapterDescriptor
import com.intellij.platform.dap.DebugAdapterSupportProvider
import com.intellij.platform.dap.connection.DebugAdapterHandle
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.xdebugger.XDebuggerManager
import io.github.hhenson.hgl.debug.DapFraming
import io.github.hhenson.hgl.debug.HglAdapterId
import io.github.hhenson.hgl.debug.HglAdapterProvider
import io.github.hhenson.hgl.debug.HglDebugAdapterHandle
import io.github.hhenson.hgl.debug.HglDebugRunner
import io.github.hhenson.hgl.debug.HglNaming
import io.github.hhenson.hgl.run.HglScopedTestConfiguration
import io.github.hhenson.hgl.run.HglScopedTestType
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue

/**
 * Runs the debug runner's module sequence in the IDE: the session stops, the runner reads the results
 * file and starts the next module or not. The compiler is a script, and the debug adapter writes the
 * results in place of LLDB and a test host. HglDebugTestSuiteTest covers the same sequence with both.
 */
class HglDebugSequenceTest : HglFakeCompilerFixture() {
    private val launched = CopyOnWriteArrayList<String>()
    private val notices = CopyOnWriteArrayList<Pair<String, String>>()

    // The compiler is a shell script.
    override fun shouldRunTest() = !SystemInfo.isWindows && super.shouldRunTest()

    fun testCompleteRecordsStartTheNextModule() {
        debug("start 0\npassed 0\n".toByteArray())
        assertEquals(listOf("alpha", "beta"), launched.toList())
        assertEquals(listOf("Passed executable HGL tests in alpha", "Passed executable HGL tests in beta"), notices.map { it.first })
    }

    fun testUnfinishedRecordStopsTheGroup() {
        assertStopped("start 0\npassed 0".toByteArray())
    }

    fun testSignedZeroStopsTheGroup() {
        assertStopped("start 0\npassed -0\n".toByteArray())
    }

    fun testInvalidUtf8RecordStopsTheGroup() {
        assertStopped("start 0\npassed 0 ".toByteArray() + 0xff.toByte() + "\n".toByteArray())
    }

    fun testMissingResultsStopTheGroup() {
        assertStopped(null)
    }

    fun testCutUtf8TailKeepsTheEarlierFailureInTheNotice() {
        val bytes = "failed 0 5 first\nfailed 1 6 \u00e9".toByteArray()
        val detail = assertStopped(bytes.copyOf(bytes.size - 1), alphaTests = 2)
        assertEquals("alpha::t0: failed 5 first", detail)
    }

    /** Returns the notice's text. */
    private fun assertStopped(alpha: ByteArray?, alphaTests: Int = 1): String {
        debug(alpha, alphaTests)
        assertEquals(listOf("HGL test debugging stopped in alpha"), notices.map { it.first })
        assertEquals(listOf("alpha"), launched.toList())
        return notices.single().second
    }

    /** Debugs alpha, whose host leaves [alpha] in its results file, with beta queued. Ends when the group does. */
    private fun debug(alpha: ByteArray?, alphaTests: Int = 1) {
        base.resolve("src").mkdirs()
        val launches = listOf("alpha" to alphaTests, "beta" to 1).map { (module, count) ->
            mapOf("module" to module, "executable" to module, "arguments" to emptyList<String>(),
                "workingDirectory" to base.path, "environment" to emptyMap<String, String>(),
                "tests" to List(count) { "$module::t$it" }, "resultsFile" to results(module).path)
        }
        val plan = base.resolve("plan.json")
        plan.writeText(Gson().toJson(mapOf("version" to 1, "launches" to launches, "skipped" to emptyList<String>())))
        compiler(tested, "cat '${plan.path}'")
        val hosts = mapOf("alpha" to alpha, "beta" to "start 0\npassed 0\n".toByteArray())
        ExtensionTestUtil.maskExtensions(DebugAdapterSupportProvider.EP_NAME, listOf(ScriptedProvider { module ->
            launched.add(module)
            hosts.getValue(module)?.let(results(module)::writeBytes)
        }), testRootDisposable)
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                if (notification.groupId == "HGL compiler") notices.add(notification.title to notification.content)
            }
        })
        val config = HglScopedTestConfiguration(project, HglScopedTestType()).apply {
            name = "All HGL Tests"
            allModules = true
            testPath = "."
        }
        val executor = DefaultDebugExecutor.getDebugExecutorInstance()
        val environment = ExecutionEnvironmentBuilder.create(executor, config).build()
        assertInstanceOf(environment.runner, HglDebugRunner::class.java)
        val manager = XDebuggerManager.getInstance(project)
        try {
            environment.runner.execute(environment)
            dispatchUntil { notices.any { (title, _) -> "stopped" in title || title.endsWith("beta") } }
            // A wrongly started module would follow the notice in the same event.
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        } finally {
            manager.debugSessions.forEach { it.stop() }
            val contents = RunContentManager.getInstance(project)
            contents.allDescriptors.forEach { contents.removeRunContent(executor, it) }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        }
    }

    private fun results(module: String): File = base.resolve("$module.results")

    private class ScriptedProvider(private val host: (String) -> Unit) : DebugAdapterSupportProvider<HglAdapterId> {
        override val adapterId = HglAdapterId
        override fun createDebugAdapterDescriptor(project: Project) = object : DebugAdapterDescriptor<HglAdapterId>() {
            override val id = HglAdapterId
            override val breakpointsDescription = HglAdapterProvider().createDebugAdapterDescriptor(project).breakpointsDescription
            override suspend fun launchDebugAdapter(
                environment: ExecutionEnvironment, executionResult: ExecutionResult?, sessionId: String,
            ): DebugAdapterHandle = HglDebugAdapterHandle(ScriptedAdapter(host), HglNaming.WRITTEN)
        }
    }

    /** Accepts every request. The program runs and exits once the IDE has configured the session. */
    private class ScriptedAdapter(private val host: (String) -> Unit) : DebugAdapterHandle {
        private val messages = LinkedBlockingQueue<ByteArray>()
        private var program = ""

        override val input = object : InputStream() {
            private var current = ByteArrayInputStream(ByteArray(0))
            private var ended = false

            override fun read(): Int {
                while (!ended) {
                    val byte = current.read()
                    if (byte >= 0) return byte
                    val next = messages.take()
                    ended = next.isEmpty()
                    current = ByteArrayInputStream(next)
                }
                return -1
            }

            override fun close() = end()
        }

        // HglDebugAdapterHandle writes one whole message at a time.
        override val output = object : OutputStream() {
            override fun write(byte: Int) = error("Expected a whole message")
            override fun write(bytes: ByteArray, offset: Int, length: Int) =
                answer(DapFraming.read(ByteArrayInputStream(bytes, offset, length))!!)
        }

        override suspend fun disconnect() = end()

        private fun end() { messages.add(ByteArray(0)) }

        private fun answer(request: JsonObject) {
            val command = request["command"]?.asString ?: return
            if (command == "launch") program = request["arguments"].asJsonObject["program"].asString
            val body = when (command) {
                "initialize" -> mapOf("supportsConfigurationDoneRequest" to true)
                "threads" -> mapOf("threads" to emptyList<String>())
                "setBreakpoints" -> mapOf("breakpoints" to emptyList<String>())
                else -> emptyMap()
            }
            send("type" to "response", "request_seq" to request["seq"].asInt, "success" to true, "command" to command, "body" to body)
            when (command) {
                "launch" -> send("type" to "event", "event" to "initialized")
                "configurationDone" -> {
                    host(program)
                    send("type" to "event", "event" to "exited", "body" to mapOf("exitCode" to 0))
                    send("type" to "event", "event" to "terminated", "body" to emptyMap<String, Any>())
                }
            }
        }

        private fun send(vararg fields: Pair<String, Any>) {
            messages.add(DapFraming.frame(Gson().toJsonTree(mapOf("seq" to 0, *fields)).asJsonObject))
        }
    }
}
