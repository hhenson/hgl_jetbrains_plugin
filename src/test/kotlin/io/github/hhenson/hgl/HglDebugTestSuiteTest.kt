package io.github.hhenson.hgl

import com.intellij.execution.RunManager
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.execution.ui.RunnerLayoutUi
import com.intellij.execution.ui.RunContentManager
import com.intellij.codeInsight.completion.CodeCompletionHandlerBase
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.ui.SimpleColoredComponent
import com.intellij.xdebugger.evaluation.EvaluationMode
import com.intellij.xdebugger.frame.XNamedValue
import com.intellij.xdebugger.frame.XValueContainer
import com.intellij.xdebugger.frame.XValueModifier
import com.intellij.xdebugger.impl.evaluate.XEvaluationOrigin
import com.intellij.xdebugger.impl.ui.tree.nodes.XEvaluationCallbackWithOrigin
import com.intellij.notification.Notification
import com.intellij.notification.NotificationType
import com.intellij.notification.Notifications
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.openapi.wm.impl.IdeGlassPaneImpl
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.ui.content.Content
import com.intellij.ui.content.ContentManagerEvent
import com.intellij.ui.content.ContentManagerListener
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.XDebuggerUtil
import com.intellij.xdebugger.XSourcePosition
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator
import com.intellij.xdebugger.frame.XValue
import com.intellij.xdebugger.frame.XValueChildrenList
import com.intellij.xdebugger.breakpoints.XLineBreakpoint
import com.intellij.xdebugger.impl.XDebugSessionImpl
import com.intellij.xdebugger.impl.XDebuggerUtilImpl
import io.github.hhenson.hgl.debug.HglGraphTab
import io.github.hhenson.hgl.debug.HglLineBreakpoint
import io.github.hhenson.hgl.project.HglBuild
import io.github.hhenson.hgl.project.HglBuildFile
import io.github.hhenson.hgl.run.HglProjectTargets
import io.github.hhenson.hgl.run.HglScopedTestConfiguration
import io.github.hhenson.hgl.run.HglScopedTestType
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JRootPane

class HglDebugTestSuiteTest : HglEditorFixture() {
    private val descriptor = LightProjectDescriptor()
    override fun getProjectDescriptor() = descriptor

    fun testAssertionBreakpointsForNamedModuleAndProjectSelections() {
        VfsRootAccess.allowRootAccess(testRootDisposable, "/usr/include")
        val dir = Files.createDirectory(Path.of(project.basePath!!, "src"))
        // An assertion is on its own line so a stop on the test declaration cannot pass.
        val sources = mapOf("alpha" to "alpha", "beta" to "beta", "extra" to "beta part extra")
        for ((file, header) in sources) Files.writeString(dir.resolve("$file.hgl"), """
            module $header
            test ${file}_unit {
                assert true
            }
            integration_test ${file}_live {
                assert true
            }
        """.trimIndent())
        val root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir)!!
        PsiTestUtil.addContentRoot(module, root)
        project.service<HglBuildFile>().save(HglBuild(compiler = System.getenv("HGL_TEST_CLI")), null)
        project.service<HglProjectTargets>().start()
        val runManager = RunManager.getInstance(project)
        PlatformTestUtil.waitWithEventsDispatching("Missing beta suite configurations", {
            runManager.allSettings.any { it.name == "beta — Integration Tests" }
        }, 15)
        val manager = XDebuggerManager.getInstance(project)
        val type = XDebuggerUtil.getInstance().findBreakpointType(HglLineBreakpoint::class.java)
        val locations = mutableMapOf<Pair<VirtualFile, Int>, String>()
        for (file in sources.keys) {
            val source = root.findChild("$file.hgl")!!
            locations[source to 2] = "${file}_unit"
            locations[source to 5] = "${file}_live"
        }
        val breaks = WriteCommandAction.writeCommandAction(project)
            .compute<Map<String, XLineBreakpoint<*>>, RuntimeException> {
                locations.entries.associate { (position, name) ->
                    name to manager.breakpointManager.addLineBreakpoint(type, position.first.url, position.second, null)
                }
            }
        val outcomes = CopyOnWriteArrayList<String>()
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                if (notification.groupId == "HGL compiler") outcomes.add(notification.title.ifEmpty { notification.content })
            }
        })
        val executor = DefaultDebugExecutor.getDebugExecutorInstance()
        fun verify(config: RunConfiguration, expected: Set<String>, modules: List<String>) {
            outcomes.clear()
            WriteCommandAction.runWriteCommandAction(project) { breaks.values.forEach { it.isEnabled = true } }
            val env = ExecutionEnvironmentBuilder.create(executor, config).build()
            env.runner.execute(env)
            val hits = mutableSetOf<String>()
            val sessions = mutableSetOf<com.intellij.xdebugger.XDebugSession>()
            val expectedReports = modules.map { "Passed executable HGL tests in $it" }
            PlatformTestUtil.waitWithEventsDispatching("Missing assertion stop or result for ${config.name}", {
                for (session in manager.debugSessions.filter { it.isSuspended }) {
                    val pos = session.suspendContext?.activeExecutionStack?.topFrame?.sourcePosition ?: continue
                    val name = locations[pos.file to pos.line] ?: error(
                        "${config.name} suspended at ${pos.file.name}:${pos.line + 1} instead of an HGL assertion")
                    val breakpoint = breaks.getValue(name)
                    if (!breakpoint.isEnabled) continue // Resume may still be in flight.
                    assertTrue("${config.name} reached unselected test $name", name in expected)
                    hits.add(name)
                    sessions.add(session)
                    println("HGL_ASSERTION_BREAKPOINT ${config.name} $name ${pos.file.name}:${pos.line + 1}")
                    WriteCommandAction.runWriteCommandAction(project) { breakpoint.isEnabled = false }
                    session.resume()
                }
                assertTrue("Unexpected outcome for ${config.name}: $outcomes", outcomes.all { it in expectedReports })
                outcomes.contains(expectedReports.last())
            }, 120)
            assertEquals(config.name, expected, hits)
            assertEquals(config.name, expectedReports, outcomes.toList())
            for (session in sessions) RunContentManager.getInstance(project).removeRunContent(executor, session.runContentDescriptor)
        }
        try {
            val source = root.findChild("beta.hgl")!!
            myFixture.configureFromExistingVirtualFile(source)
            for ((kind, suffix) in listOf("Tests" to "unit", "Integration Tests" to "live")) {
                val name = "beta_$suffix"
                val leaf = myFixture.file.findElementAt(myFixture.file.text.indexOf(name))!!
                verify(runConfigurationAt(leaf), setOf(name), listOf("beta"))
                val moduleSuite = runManager.allSettings.single { it.name == "beta — $kind" }.configuration
                verify(moduleSuite, setOf(name, "extra_$suffix"), listOf("beta"))
                val projectSuite = runManager.allSettings.single { it.name == "All HGL $kind" }.configuration
                verify(projectSuite, setOf("alpha_$suffix", name, "extra_$suffix"), listOf("alpha", "beta"))
            }
        } finally {
            manager.debugSessions.forEach { it.stop() }
            WriteCommandAction.runWriteCommandAction(project) { breaks.values.forEach(manager.breakpointManager::removeBreakpoint) }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        }
    }

    fun testStepAcrossAssertionsAfterCompilerCheckedFailure() {
        VfsRootAccess.allowRootAccess(testRootDisposable, "/usr/include")
        val dir = Files.createDirectory(Path.of(project.basePath!!, "src"))
        val path = dir.resolve("verdicts.hgl")
        Files.writeString(path, """
            module verdicts
            integration_test missing_error {
                # expect-error(type, "type.mismatch")
                assert true
            }
            @timeout(100ms)
            integration_test paused {
                assert true
                assert false
            }
            integration_test subsequent { assert true }
        """.trimIndent())
        val source = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
        PsiTestUtil.addContentRoot(module, source.parent)
        project.service<HglBuildFile>().save(HglBuild(compiler = System.getenv("HGL_TEST_CLI")), null)
        val errors = CopyOnWriteArrayList<Notification>()
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                if (notification.groupId == "HGL compiler" && notification.type == NotificationType.ERROR) errors.add(notification)
            }
        })
        val manager = XDebuggerManager.getInstance(project)
        val type = XDebuggerUtil.getInstance().findBreakpointType(HglLineBreakpoint::class.java)
        val breakpoint = WriteCommandAction.writeCommandAction(project).compute<XLineBreakpoint<*>, RuntimeException> {
            manager.breakpointManager.addLineBreakpoint(type, source.url, 7, null)
        }
        val executor = DefaultDebugExecutor.getDebugExecutorInstance()
        try {
            val config = HglScopedTestConfiguration(project, HglScopedTestType()).apply {
                allModules = true
                integrationOnly = true
                testPath = "."
            }
            val env = ExecutionEnvironmentBuilder.create(executor, config).build()
            env.runner.execute(env)
            PlatformTestUtil.waitWithEventsDispatching("Missing assertion breakpoint", {
                manager.debugSessions.any { it.isSuspended && it.currentPosition?.file == source && it.currentPosition?.line == 7 }
            }, 90)
            val session = manager.debugSessions.single { it.isSuspended }
            val rejection = errors.single { it.title == "Failed HGL rejection cases" }.content
            assertTrue(rejection, "verdicts::missing_error" in rejection && "type.mismatch on line 4" in rejection)
            // Hold the first assertion beyond the integration test's wall-clock limit.
            val heldUntil = System.nanoTime() + 250_000_000L
            PlatformTestUtil.waitWithEventsDispatching("Hold integration breakpoint", { System.nanoTime() >= heldUntil }, 3)
            WriteCommandAction.runWriteCommandAction(project) { breakpoint.isEnabled = false }
            session.stepOver(false)
            PlatformTestUtil.waitWithEventsDispatching("Step Over missed the next HGL assertion", {
                val position = session.suspendContext?.activeExecutionStack?.topFrame?.sourcePosition
                if (!session.isSuspended || position == null) false
                else {
                    assertEquals("Step Over left the HGL source", source, position.file)
                    position.line == 8
                }
            }, 15)
            session.resume()
            PlatformTestUtil.waitWithEventsDispatching("Missing completed module result", {
                errors.any { it.title == "HGL test failures in verdicts" }
            }, 15)
            val failure = errors.single { it.title == "HGL test failures in verdicts" }.content
            assertTrue(failure, "verdicts::paused: failed 9 " in failure)
            assertFalse(failure, "timed out" in failure)
            assertFalse(failure, "subsequent" in failure)
            RunContentManager.getInstance(project).removeRunContent(executor, session.runContentDescriptor)
        } finally {
            manager.debugSessions.forEach { it.stop() }
            WriteCommandAction.runWriteCommandAction(project) { manager.breakpointManager.removeBreakpoint(breakpoint) }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        }
    }

    fun testScalarAndNullableValuesInVariablesView() {
        // The compiler pin can precede the first SDK release containing endpoint descriptors.
        val sdk = System.getenv("HGL_HGRAPH_SDK") ?: return
        if (!Files.isRegularFile(Path.of(sdk, "share/hgraph/debugger/hgraph_lldb_endpoints.py"))) return
        // The session tab, and so the Graph tab, comes from the debugger's frontend. A project startup
        // activity starts it in the IDE; a test JVM that sees three processors never runs it (#294).
        project.getService(Class.forName("com.intellij.platform.debugger.impl.frontend.FrontendXDebuggerManager"))
        VfsRootAccess.allowRootAccess(testRootDisposable, "/usr/include")
        val dir = Files.createDirectory(Path.of(project.basePath!!, "src"))
        val path = dir.resolve("states.hgl")
        val code = Files.readString(Path.of("src/test/testData/debug/scalar-endpoints.hgl"))
        Files.writeString(path, code)
        val source = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
        PsiTestUtil.addContentRoot(module, source.parent)
        project.service<HglBuildFile>().save(HglBuild(compiler = System.getenv("HGL_TEST_CLI")), null)
        myFixture.configureFromExistingVirtualFile(source)
        val name = myFixture.file.findElementAt(code.indexOf("test states") + 5)!!
        val line = code.lines().indexOfFirst { "return valid(price)" in it }
        val manager = XDebuggerManager.getInstance(project)
        val type = XDebuggerUtil.getInstance().findBreakpointType(HglLineBreakpoint::class.java)
        val breakpoint = WriteCommandAction.writeCommandAction(project).compute<XLineBreakpoint<*>, RuntimeException> {
            manager.breakpointManager.addLineBreakpoint(type, source.url, line, null)
        }
        val env = ExecutionEnvironmentBuilder.create(DefaultDebugExecutor.getDebugExecutorInstance(), runConfigurationAt(name)).build()
        val invalid = "<invalid>"
        val ticks = listOf(invalid to invalid, "7 [modified]" to "7 [modified]", "7" to "7",
            "0 [modified]" to "null [modified]", "0" to "null", invalid to invalid,
            invalid to invalid, "9 [modified]" to "9 [modified]")
        try {
            env.runner.execute(env)
            var previous: com.intellij.xdebugger.frame.XSuspendContext? = null
            for ((price, maybe) in ticks) {
                PlatformTestUtil.waitWithEventsDispatching("Waiting for states.hgl breakpoint", {
                    manager.debugSessions.any { it.isSuspended && it.suspendContext !== previous && it.currentPosition?.line == line }
                }, 90)
                val session = manager.debugSessions.single { it.isSuspended }
                previous = session.suspendContext
                val expected = mapOf("price" to price, "maybe" to maybe, "widened" to price)
                val locals = DebuggerLocals(expected.keys)
                previous!!.activeExecutionStack!!.topFrame!!.computeChildren(locals)
                PlatformTestUtil.waitWithEventsDispatching("Waiting for scalar variable presentations", {
                    locals.values.keys.containsAll(expected.keys)
                }, 15)
                assertEquals(expected, locals.values)
                assertHglNames(session, locals.children.getValue("price"), source, line, price)
                assertHovers(session, price, maybe)
                if (maybe == "null [modified]" && Files.isRegularFile(Path.of(sdk, "share/hgraph/debugger/hgraph_lldb_graph.py"))) {
                    assertGraphNavigation(session, line)
                }
                session.resume()
            }
            PlatformTestUtil.waitWithEventsDispatching("HGL test did not finish", { manager.debugSessions.isEmpty() }, 30)
        } finally {
            manager.debugSessions.forEach { it.stop() }
            WriteCommandAction.runWriteCommandAction(project) { manager.breakpointManager.removeBreakpoint(breakpoint) }
        }
    }

    // Hover evaluates the source text, and inline values place a variable by its HGL name.
    private fun assertHglNames(session: XDebugSession, local: XValue, source: VirtualFile, line: Int, price: String) {
        var position: XSourcePosition? = null
        local.computeSourcePosition { position = it }
        assertEquals(source to line, position?.let { it.file to it.line })
        assertEquals(price, evaluate(session, "price"))
    }

    // In a node, a hover computes with the values of endpoints, references and constants.
    private fun assertHovers(session: XDebugSession, price: String, maybe: String) {
        fun hover(expression: String) = attempt(session, expression, XEvaluationOrigin.EDITOR)
        fun shown(expression: String) = evaluate(session, expression, XEvaluationOrigin.EDITOR)
        assertEquals("6", shown("seen + 1"))
        assertEquals("9", shown("scale * 3"))
        assertEquals("true", shown("""label + "!" == "a\"b!""""))
        for ((name, presentation) in listOf("price" to price, "maybe" to maybe)) {
            val value = presentation.removeSuffix(" [modified]")
            val expression = "$name * scale + seen"
            val number = value.toLongOrNull()
            if (number != null) assertEquals(expression, "${number * 3 + 5}", shown(expression))
            else {
                val error = hover(expression).second!!
                assertTrue(error, (if (value == "null") "'$name' is null" else "'$name' has no valid value") in error)
            }
        }
        // A watch of the same text changes the state; a hover of it must not.
        for (refused in listOf("seen = 0", "seen++", "seen and_eq 0", "seen + (seen = 0)", "valid(price)")) {
            assertNotNull(refused, hover(refused).second)
            assertEquals(refused, "6", shown("seen + 1"))
        }
        evaluate(session, "seen &= 0")
        assertEquals("1", shown("seen + 1"))
        evaluate(session, "seen = 5")
        assertEquals("6", shown("seen + 1"))
    }

    /** The value shown for a watch, or a hover, of `expression` in the top frame. */
    private fun evaluate(session: XDebugSession, expression: String, origin: XEvaluationOrigin = XEvaluationOrigin.WATCH): String {
        val (result, error) = attempt(session, expression, origin)
        assertNull("$expression: $error", error)
        return presented(expression, result!!).values.getValue(expression)
    }

    private fun attempt(session: XDebugSession, expression: String, origin: XEvaluationOrigin): Pair<XValue?, String?> {
        var result: XValue? = null
        var error: String? = null
        session.suspendContext!!.activeExecutionStack!!.topFrame!!.evaluator!!.evaluate(expression,
            object : XDebuggerEvaluator.XEvaluationCallback, XEvaluationCallbackWithOrigin {
                override fun getOrigin() = origin
                override fun evaluated(value: XValue) { result = value }
                override fun errorOccurred(errorMessage: String) { error = errorMessage }
            }, session.currentPosition)
        PlatformTestUtil.waitWithEventsDispatching("Waiting for evaluation of $expression", { result != null || error != null }, 30)
        return result to error
    }

    private fun presented(name: String, value: XValue): DebuggerLocals {
        val shown = DebuggerLocals(setOf(name))
        shown.addChildren(XValueChildrenList().apply { add(name, value) }, true)
        PlatformTestUtil.waitWithEventsDispatching("Waiting for the value of $name", { shown.values.isNotEmpty() }, 15)
        return shown
    }

    private fun locals(container: XValueContainer, vararg names: String): DebuggerLocals {
        val locals = DebuggerLocals(names.toSet())
        container.computeChildren(locals)
        PlatformTestUtil.waitWithEventsDispatching("Waiting for ${names.toList()}; got ${locals.values}", {
            locals.values.keys.containsAll(names.toList())
        }, 15)
        return locals
    }

    /** What the IDE's completion offers at the end of a watch field. */
    private fun complete(session: XDebugSession, typed: String): List<String> {
        val document = session.debugProcess.editorsProvider.createDocument(project,
            XDebuggerUtil.getInstance().createExpression(typed, PlainTextLanguage.INSTANCE, null, EvaluationMode.EXPRESSION),
            session.currentPosition, EvaluationMode.EXPRESSION)
        val editor = EditorFactory.getInstance().createEditor(document, project)
        try {
            editor.caretModel.moveToOffset(document.textLength)
            CodeCompletionHandlerBase(CompletionType.BASIC).invokeCompletion(project, editor)
            val offered = LookupManager.getActiveLookup(editor)?.items?.map { it.lookupString }.orEmpty()
            LookupManager.getActiveLookup(editor)?.hideLookup(true)
            return offered
        } finally {
            EditorFactory.getInstance().releaseEditor(editor)
        }
    }

    // With either naming scheme the debugger shows, and accepts, names as the HGL source writes them.
    fun testHglNamesInFramesTypesExpressionsAndWatches() {
        VfsRootAccess.allowRootAccess(testRootDisposable, "/usr/include")
        val dir = Files.createDirectory(Path.of(project.basePath!!, "src"))
        val path = dir.resolve("names.hgl")
        val code = """
            module names
            enum Side { buy, sell }
            struct Quote { bid: i64 }
            struct Book { top: Quote
                side: Side }
            const fn twice(v: i64) -> i64 {
                return v + v
            }
            const fn total(price: i64) -> i64 {
                let price_hgl = price + 1
                let quote: Quote = {bid: price}
                let book: Book = {top: quote, side: Side.sell}
                let side = book.side
                let text = "price_hgl"
                let both = twice(price)
                return quote.bid + price_hgl + both
            }
            test names {
                assert total(10) == 41
            }
        """.trimIndent()
        Files.writeString(path, code)
        val source = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
        PsiTestUtil.addContentRoot(module, source.parent)
        project.service<HglBuildFile>().save(HglBuild(compiler = System.getenv("HGL_TEST_CLI")), null)
        myFixture.configureFromExistingVirtualFile(source)
        val name = myFixture.file.findElementAt(code.indexOf("test names") + 5)!!
        val line = code.lines().indexOfFirst { "return quote.bid" in it }
        val manager = XDebuggerManager.getInstance(project)
        val type = XDebuggerUtil.getInstance().findBreakpointType(HglLineBreakpoint::class.java)
        val breakpoint = WriteCommandAction.writeCommandAction(project).compute<XLineBreakpoint<*>, RuntimeException> {
            manager.breakpointManager.addLineBreakpoint(type, source.url, line, null)
        }
        val env = ExecutionEnvironmentBuilder.create(DefaultDebugExecutor.getDebugExecutorInstance(), runConfigurationAt(name)).build()
        try {
            env.runner.execute(env)
            PlatformTestUtil.waitWithEventsDispatching("Missing names.hgl breakpoint", {
                manager.debugSessions.any { it.isSuspended && it.currentPosition?.line == line }
            }, 90)
            val session = manager.debugSessions.single { it.isSuspended }
            val frame = session.suspendContext!!.activeExecutionStack!!.topFrame!!

            val title = SimpleColoredComponent().also(frame::customizePresentation).getCharSequence(false).toString()
            assertTrue(title, title.startsWith("hgl::names::m_::total(long)"))

            val locals = locals(frame, "price", "price_hgl", "quote", "book", "side", "text")
            assertEquals("10", locals.values["price"])
            assertEquals("11", locals.values["price_hgl"])
            assertEquals("sell", locals.values["side"])
            assertTrue(locals.values.toString(), "\"price_hgl\"" in locals.values.getValue("text"))
            assertEquals("const hgl::names::m_::Quote", locals.types["quote"])
            assertEquals("const hgl::names::m_::Book", locals.types["book"])
            assertFalse(locals.values.toString(), "Quote_hgl" in locals.values.getValue("quote"))
            assertEquals("sell", locals.children.getValue("side").modifier!!.initialValueEditorText)

            // Add to Watches labels the watch with this expression, and the watch evaluates it.
            val top = locals(locals.children.getValue("book"), "top")
            val bid = locals(top.children.getValue("top"), "bid").children.getValue("bid")
            val label = (bid as XNamedValue).evaluationExpression!!
            assertEquals("book.top.bid", label)
            assertEquals("10", evaluate(session, label))

            val expressions = mapOf(
                "price + price_hgl" to "21",
                "book.top.bid * 2 + quote.bid" to "30",
                "twice(price_hgl) + twice(price)" to "42",
                "text.size() + price" to "19",
                "'a' + price" to "107",
                "(long)price_hgl" to "11",
            )
            for ((expression, value) in expressions) assertEquals(expression, value, evaluate(session, expression))
            assertTrue(evaluate(session, "text").let { "\"price_hgl\"" in it })
            assertEquals("21", evaluate(session, "price + price_hgl", XEvaluationOrigin.DIALOG))
            // A hover reads paths and computes built-in operators itself, with HGL's meaning.
            val hovered = mapOf(
                "quote.bid" to "10",
                "price_hgl" to "11",
                "price + price_hgl" to "21",
                "book.top.bid * 2 + quote.bid" to "30",
                "(price_hgl - price) / 2" to "0.5",
                "-price // 3" to "-4",
                "price > 3 && side == book.side" to "true",
                "text == \"price_hgl\"" to "true",
                "text + \"!\"" to "\"price_hgl!\"",
            )
            for ((expression, value) in hovered)
                assertEquals(expression, value, evaluate(session, expression, XEvaluationOrigin.EDITOR))

            // Nothing hovered changes the program.
            val state = listOf("price", "price_hgl", "side", "text", "quote.bid", "book.top.bid")
            val before = state.associateWith { evaluate(session, it) }
            for (refused in listOf("price = 1", "price += 1", "price and_eq 0", "price or_eq 1", "price xor_eq 1",
                    "price++", "--price", "price + (price = 1)", "(price = 1) + 1", "twice(price)", "price + twice(price)",
                    "text.clear()", "text += \"x\"", "text.append(\"x\") == text", "`expression price = 1", "p price = 1",
                    "price + 1, price = 1", "side = Side.buy", "quote + 1")) {
                assertNotNull(refused, attempt(session, refused, XEvaluationOrigin.EDITOR).second)
                assertEquals(refused, before, state.associateWith { evaluate(session, it) })
            }
            val reason = attempt(session, "twice(price)", XEvaluationOrigin.EDITOR).second!!
            assertTrue(reason, "Hover does not call functions" in reason)

            val error = attempt(session, "price + quote.nothing", XEvaluationOrigin.WATCH).second!!
            assertTrue(error, "no member named 'nothing' in 'hgl::names::m_::Quote'" in error)
            assertFalse(error, "_hgl" in error)

            assertEquals(listOf("bid"), complete(session, "quote."))
            val offered = complete(session, "pri")
            assertTrue(offered.toString(), offered.containsAll(listOf("price", "price_hgl")))
            assertFalse(offered.toString(), "price_hgl_hgl" in offered)

            // Set Value takes HGL names and literals. The values are restored so that the test still passes.
            fun set(name: String, value: String): String? {
                var changed = false
                var error: String? = null
                locals.children.getValue(name).modifier!!.setValue(
                    XDebuggerUtil.getInstance().createExpression(value, PlainTextLanguage.INSTANCE, null, EvaluationMode.EXPRESSION),
                    object : XValueModifier.XModificationCallback {
                        override fun valueModified() { changed = true }
                        override fun errorOccurred(errorMessage: String) { error = errorMessage }
                    })
                PlatformTestUtil.waitWithEventsDispatching("Set Value $name=$value did not finish", { changed || error != null }, 30)
                return error
            }
            assertNull(set("price", "price_hgl + 1"))
            assertEquals("12", evaluate(session, "price"))
            assertEquals("11", evaluate(session, "price_hgl"))
            assertNull(set("price", "quote.bid"))
            assertEquals("10", evaluate(session, "price"))
            assertNull(set("price_hgl", "12"))
            assertEquals("12", evaluate(session, "price_hgl"))
            assertNull(set("price_hgl", "11"))
            assertNull(set("side", "buy"))
            assertEquals("buy", evaluate(session, "side"))
            assertNull(set("side", "book.side"))
            assertEquals("sell", evaluate(session, "side"))
            for (value in listOf("nothing", "twice", "quote.nothing")) {
                val refusal = set("price", value)!!
                assertFalse(refusal, "_hgl" in refusal)
                assertEquals(value, "10", evaluate(session, "price"))
            }
            assertNotNull(set("side", "nothing"))
            assertEquals("sell", evaluate(session, "side"))

            session.resume()
            PlatformTestUtil.waitWithEventsDispatching("HGL test did not finish", { manager.debugSessions.isEmpty() }, 30)
        } finally {
            manager.debugSessions.forEach { it.stop() }
            WriteCommandAction.runWriteCommandAction(project) { manager.breakpointManager.removeBreakpoint(breakpoint) }
        }
    }

    // Each name keeps its own value whether or not this compiler adds a suffix of the same spelling.
    fun testNamesSpelledLikeCompilerSuffixesStayDistinct() {
        VfsRootAccess.allowRootAccess(testRootDisposable, "/usr/include")
        val dir = Files.createDirectory(Path.of(project.basePath!!, "src"))
        val path = dir.resolve("shadows.hgl")
        Files.writeString(path, """
            module shadows
            const fn total(price: i64, word: str) -> i64 {
                let price_hgl = price + 1
                let fee_1hgl = price + 2
                return price + price_hgl + fee_1hgl
            }
            test names {
                assert total(10, "ab") == 33
            }
        """.trimIndent())
        val source = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
        PsiTestUtil.addContentRoot(module, source.parent)
        project.service<HglBuildFile>().save(HglBuild(compiler = System.getenv("HGL_TEST_CLI")), null)
        myFixture.configureFromExistingVirtualFile(source)
        val name = myFixture.file.findElementAt(myFixture.file.text.indexOf("test names") + 5)!!
        val manager = XDebuggerManager.getInstance(project)
        val type = XDebuggerUtil.getInstance().findBreakpointType(HglLineBreakpoint::class.java)
        val breakpoint = WriteCommandAction.writeCommandAction(project).compute<XLineBreakpoint<*>, RuntimeException> {
            manager.breakpointManager.addLineBreakpoint(type, source.url, 4, null)
        }
        val env = ExecutionEnvironmentBuilder.create(DefaultDebugExecutor.getDebugExecutorInstance(), runConfigurationAt(name)).build()
        try {
            env.runner.execute(env)
            PlatformTestUtil.waitWithEventsDispatching("Missing shadows.hgl breakpoint", {
                manager.debugSessions.any { it.isSuspended && it.currentPosition?.line == 4 }
            }, 90)
            val session = manager.debugSessions.single { it.isSuspended }
            val expected = mapOf("price" to "10", "price_hgl" to "11", "fee_1hgl" to "12")
            val locals = DebuggerLocals(expected.keys)
            session.suspendContext!!.activeExecutionStack!!.topFrame!!.computeChildren(locals)
            PlatformTestUtil.waitWithEventsDispatching("Waiting for shadows.hgl variables", {
                locals.values.keys.containsAll(expected.keys)
            }, 15)
            assertEquals(expected, locals.values)
            for ((written, value) in expected) assertEquals(written, value, evaluate(session, written))
            assertEquals("1011", evaluate(session, "price * 100 + price_hgl"))
            assertEquals("23", evaluate(session, "price_hgl + fee_1hgl"))
            assertEquals("11", evaluate(session, "price_hgl", XEvaluationOrigin.EDITOR))
            // `word` is passed by reference.
            assertEquals("\"ab!\"", evaluate(session, "word + \"!\"", XEvaluationOrigin.EDITOR))
            session.resume()
            PlatformTestUtil.waitWithEventsDispatching("HGL test did not finish", { manager.debugSessions.isEmpty() }, 30)
        } finally {
            manager.debugSessions.forEach { it.stop() }
            WriteCommandAction.runWriteCommandAction(project) { manager.breakpointManager.removeBreakpoint(breakpoint) }
        }
    }

    private fun assertGraphNavigation(session: XDebugSession, line: Int) {
        val stop = session.suspendContext
        var layout: RunnerLayoutUi? = null
        var graph: Content? = null
        session.runWhenUiReady { ui ->
            layout = ui
            graph = ui.findContent(HglGraphTab.ID)
            // The runner attaches Graph in its own UI-ready callback. Both callbacks run on the EDT.
            if (graph == null) {
                ui.addListener(object : ContentManagerListener {
                    override fun contentAdded(event: ContentManagerEvent) {
                        if (ui.findContent(HglGraphTab.ID) === event.content) graph = event.content
                    }
                }, testRootDisposable)
            }
        }
        PlatformTestUtil.waitWithEventsDispatching({
            if (layout == null) "Debugger layout did not become ready" else "Debugger layout did not attach the HGL Graph tab"
        }, { graph != null }, 30)
        val ui = checkNotNull(layout)
        val tab = checkNotNull(graph)
        // The headless IDE builds the session layout without mounting a native window.
        val root = generateSequence<Component>(ui.component) { it.parent }.last()
        val mount = if (root.isDisplayable) null else JPanel(BorderLayout()).apply {
            val pane = JRootPane()
            pane.glassPane = IdeGlassPaneImpl(pane)
            pane.contentPane.add(root)
            add(pane)
            addNotify()
        }
        try {
            ui.selectAndFocus(tab, false, false)
            fun components(root: Container): List<Component> =
                root.components.flatMap { child -> listOf(child) + if (child is Container) components(child) else emptyList() }
            fun labels() = components(tab.component).filterIsInstance<JLabel>().map { it.text }
            fun waitFor(name: String) {
                try {
                    PlatformTestUtil.waitWithEventsDispatching("Waiting for graph node $name", {
                        labels().any { it?.startsWith("$name [") == true }
                    }, 15)
                } catch (failure: AssertionError) {
                    throw AssertionError("$name: displayed=${labels()}", failure)
                }
                assertSame(stop, session.suspendContext)
                assertEquals(line, session.currentPosition?.line)
            }
            fun clickLink(suffix: String) {
                val button = components(tab.component).filterIsInstance<JButton>().single { it.text?.endsWith(suffix) == true }
                button.doClick()
            }
            fun checkPort(name: String, value: String) {
                val label = components(tab.component).filterIsInstance<JLabel>().single { it.text == name }
                assertTrue("$name should show $value", label.parent.components.filterIsInstance<JLabel>().any { it.text == value })
            }
            waitFor("states::watch")
            checkPort("price", "0 [modified]")
            checkPort("maybe", "null [modified]")
            checkPort("widened", "0 [modified]")
            checkPort("out", "true")
            fun followNode(qualifiedName: String) {
                components(tab.component).filterIsInstance<JButton>().single {
                    it.text?.startsWith("$qualifiedName [") == true
                }.doClick()
                waitFor(qualifiedName)
            }
            followNode("states::nullable")
            checkPort("command", "0 [modified]")
            checkPort("out", "null [modified]")
            followNode("core::replay[i64]")
            assertTrue("No time-series inputs" in labels())
            followNode("states::scalar")
            checkPort("out", "0 [modified]")
            assertTrue(components(tab.component).filterIsInstance<JButton>().any { it.text?.endsWith("].price") == true })
            clickLink("].widened")
            waitFor("states::watch")
            followNode("core::record[bool]")
            checkPort("input", "true")
            assertTrue("No output" in labels())
            clickLink("Back")
            waitFor("states::watch")
        } finally {
            mount?.removeNotify()
        }
    }

    fun testStepIntoBundledCoreOpensHglSource() {
        VfsRootAccess.allowRootAccess(testRootDisposable, "/usr/include")
        val dir = Files.createDirectory(Path.of(project.basePath!!, "src"))
        val path = dir.resolve("dates.hgl")
        Files.writeString(path, """
            module dates
            const fn shift(day: date, by: tenor) -> date {
                let next = day + by
                return next
            }
            test friday {
                assert shift(@2026-01-02, 1B) == @2026-01-05
                assert shift(@2026-01-05, 1B) == @2026-01-06
            }
        """.trimIndent())
        val source = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
        PsiTestUtil.addContentRoot(module, source.parent)
        project.service<HglBuildFile>().save(HglBuild(compiler = System.getenv("HGL_TEST_CLI")), null)
        myFixture.configureFromExistingVirtualFile(source)
        val name = myFixture.file.findElementAt(myFixture.file.text.indexOf("friday"))!!
        val executor = DefaultDebugExecutor.getDebugExecutorInstance()
        val env = ExecutionEnvironmentBuilder.create(executor, runConfigurationAt(name)).build()
        val manager = XDebuggerManager.getInstance(project)
        val type = XDebuggerUtil.getInstance().findBreakpointType(HglLineBreakpoint::class.java)
        val breakpoints = WriteCommandAction.writeCommandAction(project).compute<MutableList<XLineBreakpoint<*>>, RuntimeException> {
            listOf(2, 4).mapTo(mutableListOf()) { line -> manager.breakpointManager.addLineBreakpoint(type, source.url, line, null) }
        }
        try {
            env.runner.execute(env)
            PlatformTestUtil.waitWithEventsDispatching("Missing date addition breakpoint", {
                manager.debugSessions.any { it.isSuspended && it.currentPosition?.file == source && it.currentPosition?.line == 2 }
            }, 90)
            val session = manager.debugSessions.single { it.isSuspended }
            val before = session.suspendContext
            session.stepInto()
            PlatformTestUtil.waitWithEventsDispatching("Step Into did not reach date addition", {
                session.isSuspended && session.suspendContext !== before && session.suspendContext?.activeExecutionStack?.topFrame?.sourcePosition != null
            }, 15)
            val position = session.suspendContext!!.activeExecutionStack!!.topFrame!!.sourcePosition!!
            assertEquals("Step Into at ${position.file.path}:${position.line + 1}", "calendar.hgl.source", position.file.name)
            assertSame(HglDebugSourceFileType, position.file.fileType)
            val document = FileDocumentManager.getInstance().getDocument(position.file)!!
            val line = document.text.lineSequence().elementAt(position.line)
            assertTrue(line, "fn add_(lhs: date, rhs: tenor)" in line)
            println("HGL_STEP_INTO ${position.file.name}:${position.line + 1}")
            session.resume()
            PlatformTestUtil.waitWithEventsDispatching("Missing HGL function closing line", {
                session.isSuspended && session.currentPosition?.file == source && session.currentPosition?.line == 4
            }, 15)
            WriteCommandAction.runWriteCommandAction(project) {
                breakpoints.forEach { it.isEnabled = false }
                breakpoints.add(manager.breakpointManager.addLineBreakpoint(type, position.file.url, position.line, null))
            }
            val coreBreakpoint = breakpoints.last()
            PlatformTestUtil.waitWithEventsDispatching("LLDB did not bind the breakpoint in bundled Core", {
                val presentation = (session as XDebugSessionImpl).getBreakpointPresentation(coreBreakpoint)
                assertNull(presentation?.errorMessage)
                presentation?.icon == XDebuggerUtilImpl.getVerifiedIcon(coreBreakpoint)
            }, 15)
            session.resume()
            PlatformTestUtil.waitWithEventsDispatching("Second call missed its bundled Core breakpoint", {
                session.isSuspended && session.currentPosition?.file == position.file && session.currentPosition?.line == position.line
            }, 15)
            WriteCommandAction.runWriteCommandAction(project) { breakpoints.last().isEnabled = false }
            session.resume()
            PlatformTestUtil.waitWithEventsDispatching("Date test did not finish", { session.isStopped }, 20)
            RunContentManager.getInstance(project).removeRunContent(executor, session.runContentDescriptor)
        } finally {
            manager.debugSessions.forEach { it.stop() }
            WriteCommandAction.runWriteCommandAction(project) { breakpoints.forEach(manager.breakpointManager::removeBreakpoint) }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        }
    }

    fun testContinueRunsTheNextModuleAndStopCancelsTheGroup() {
        VfsRootAccess.allowRootAccess(testRootDisposable, "/usr/include")
        val root = Files.createDirectory(Path.of(project.basePath!!, "src"))
        val modules = listOf("alpha", "beta")
        for (name in modules) Files.writeString(root.resolve("$name.hgl"), """
            module $name
            fn ticks() -> i64 {
                yield 0s: 7
            }
            test sample { assert eval ticks() == [${if (name == "alpha") 99 else 7}] }
            integration_test excluded { assert false }
        """.trimIndent())
        val folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root)!!
        PsiTestUtil.addContentRoot(module, folder)
        project.service<HglBuildFile>().save(HglBuild(compiler = System.getenv("HGL_TEST_CLI")), null)
        val manager = XDebuggerManager.getInstance(project)
        val type = XDebuggerUtil.getInstance().findBreakpointType(HglLineBreakpoint::class.java)
        val files = modules.map { folder.findChild("$it.hgl")!! }
        val breaks = WriteCommandAction.writeCommandAction(project).compute<List<XLineBreakpoint<*>>, RuntimeException> {
            files.map { manager.breakpointManager.addLineBreakpoint(type, it.url, 2, null) }
        }
        val messages = CopyOnWriteArrayList<String>()
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                messages.add(notification.title.ifEmpty { notification.content })
                println("HGL_DEBUG_SUITE ${messages.last()} ${notification.content}")
            }
        })
        val executor = DefaultDebugExecutor.getDebugExecutorInstance()
        val config = HglScopedTestConfiguration(project, HglScopedTestType()).apply {
            name = "All HGL Tests"
            allModules = true
            testPath = "."
        }
        fun start() {
            val env = ExecutionEnvironmentBuilder.create(executor, config).build()
            env.runner.execute(env)
        }
        fun at(index: Int): com.intellij.xdebugger.XDebugSession {
            fun suspended() = manager.debugSessions.firstOrNull {
                val pos = it.suspendContext?.activeExecutionStack?.topFrame?.sourcePosition
                it.isSuspended && pos?.file == files[index] && pos.line == 2
            }
            PlatformTestUtil.waitWithEventsDispatching("No HGL breakpoint in ${modules[index]}; notices $messages", {
                suspended() != null
            }, 75)
            return suspended()!!
        }
        try {
            start()
            for (i in modules.indices) {
                val session = at(i)
                WriteCommandAction.runWriteCommandAction(project) { breaks[i].isEnabled = false }
                session.resume()
                PlatformTestUtil.waitWithEventsDispatching("Module did not finish", { session.isStopped }, 30)
                val message = if (i == 0) "HGL test failures in alpha" else "Passed executable HGL tests in beta"
                PlatformTestUtil.waitWithEventsDispatching("Missing outcome: $message", { message in messages }, 15)
                RunContentManager.getInstance(project).removeRunContent(executor, session.runContentDescriptor)
            }
            PlatformTestUtil.waitWithEventsDispatching("Missing module outcomes $messages", {
                "HGL test failures in alpha" in messages && "Passed executable HGL tests in beta" in messages
            }, 15)

            messages.clear()
            WriteCommandAction.runWriteCommandAction(project) { breaks.forEach { it.isEnabled = true } }
            start()
            val first = at(0)
            first.stop()
            PlatformTestUtil.waitWithEventsDispatching("Stop did not cancel the group", {
                "HGL test debugging stopped in alpha" in messages
            }, 15)
            assertTrue(manager.debugSessions.all { it.isStopped })
            RunContentManager.getInstance(project).removeRunContent(executor, first.runContentDescriptor)
        } finally {
            manager.debugSessions.forEach { it.stop() }
            WriteCommandAction.runWriteCommandAction(project) { breaks.forEach(manager.breakpointManager::removeBreakpoint) }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        }
    }
}
