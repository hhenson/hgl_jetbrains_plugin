package io.github.hhenson.hgl

import com.intellij.execution.ExecutionException
import com.google.gson.JsonParser
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.process.NopProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessOutput
import com.intellij.execution.process.ProcessOutputType
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView
import com.intellij.openapi.components.service
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.progress.EmptyProgressIndicator
import io.github.hhenson.hgl.documentation.HglDocumentationTargetProvider
import io.github.hhenson.hgl.documentation.HglGenerateDocs
import io.github.hhenson.hgl.project.HglBuild
import io.github.hhenson.hgl.project.HglBuildAction
import io.github.hhenson.hgl.project.HglBuildFile
import io.github.hhenson.hgl.project.HglCompilationDatabaseImporter
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PlatformTestUtil
import io.github.hhenson.hgl.run.HGL_CONSOLE_DIAGNOSTIC_LIMIT
import io.github.hhenson.hgl.run.HGL_RUN_PROGRESS
import io.github.hhenson.hgl.run.HglProjectTargets
import com.intellij.execution.RunManager
import io.github.hhenson.hgl.run.HglRunGutter
import io.github.hhenson.hgl.run.HglRunConfiguration
import io.github.hhenson.hgl.run.HglTestType
import io.github.hhenson.hgl.run.HglRunTestsAction
import io.github.hhenson.hgl.run.HglRunIntegrationTestsAction
import io.github.hhenson.hgl.run.HglTestSettings
import java.io.File
import java.nio.file.Files

/** Opt in with HGL_TEST_CLI and the native hgraph SDK. */
class HglCompilerRunTest : HglImportFixture() {
    // A reused light project can refer to a previous test's deleted process working directory.
    private val descriptor = LightProjectDescriptor()
    override fun getProjectDescriptor() = descriptor

    fun testConsoleWatchRejectsTimerChatter() {
        val process = NopProcessHandler()
        val capture = HglCompilerConsoleCapture()
        val phase = """{"version":1,"event":"phase","phase":"compiling","step":"advance","done":0,"elapsed":10}"""
        capture.onTextAvailable(ProcessEvent(process, "$phase\n"), ProcessOutputType.STDERR)
        var waits = 0
        val failure = org.junit.Assert.assertThrows(AssertionError::class.java) {
            capture.awaitExit("stalled Ninja") { ready, seconds ->
                assertEquals(150, seconds)
                if (++waits == 2) {
                    val repeatedPhase = phase.replace("\"elapsed\":10", "\"elapsed\":20")
                    val chatter = "hgl: compiling... 0 of 9 units (20s)\n$repeatedPhase\n"
                    capture.onTextAvailable(ProcessEvent(process, chatter), ProcessOutputType.STDERR)
                    capture.onTextAvailable(ProcessEvent(process, "hgl is still running: ninja"), ProcessOutputType.SYSTEM)
                }
                ready.asBoolean
            }
        }
        assertEquals(2, waits)
        assertTrue(failure.message.orEmpty().contains("no progress for 150 seconds in stalled Ninja"))
        assertTrue(failure.message.orEmpty().contains("0 of 9 units"))
        assertTrue(failure.message.orEmpty().contains("hgl is still running: ninja"))
    }

    fun testConsoleWatchRechecksProgressAndExitAtDeadline() {
        val process = NopProcessHandler()
        val capture = HglCompilerConsoleCapture()
        var waits = 0
        val output = capture.awaitExit("deadline") { ready, _ ->
            assertFalse(ready.asBoolean)
            when (++waits) {
                1 -> {
                    val first = """{"version":1,"event":"phase","phase":"compiling","step":"advance","done":"""
                    capture.onTextAvailable(ProcessEvent(process, first), ProcessOutputType.STDERR)
                    assertFalse(ready.asBoolean)
                    capture.onTextAvailable(ProcessEvent(process, "1}\n"), ProcessOutputType.STDERR)
                }
                2 -> capture.processTerminated(ProcessEvent(process, 3))
                else -> fail("Progress and exit should take two waits")
            }
            false
        }
        assertEquals(2, waits)
        assertEquals(3, output.exitCode)
    }

    fun testConsoleWatchBoundsOutputAndRejectsTruncatedStdout() {
        val process = NopProcessHandler()
        val capture = HglCompilerConsoleCapture()
        val excess = "x".repeat(2 * HGL_CONSOLE_DIAGNOSTIC_LIMIT)
        capture.onTextAvailable(ProcessEvent(process, "first case\n$excess"), ProcessOutputType.STDOUT)
        capture.onTextAvailable(ProcessEvent(process, "\nextra case\n"), ProcessOutputType.STDOUT)
        capture.onTextAvailable(ProcessEvent(process, "first diagnostic\n$excess"), ProcessOutputType.STDERR)
        capture.onTextAvailable(ProcessEvent(process, "\nlast diagnostic\n"), ProcessOutputType.STDERR)
        capture.processTerminated(ProcessEvent(process, 0))
        val failure = org.junit.Assert.assertThrows(AssertionError::class.java) {
            capture.awaitExit("large output") { ready, _ -> ready.asBoolean }
        }
        val message = failure.message.orEmpty()
        assertTrue(message.contains("stdout exceeded $HGL_CONSOLE_DIAGNOSTIC_LIMIT characters"))
        val stdout = message.substringAfter("stdout:\n").substringBefore("\nstderr:\n")
        val stderr = message.substringAfter("stderr:\n")
        val truncation = "[earlier output truncated]\n"
        for ((tail, lastLine) in listOf(stdout to "extra case\n", stderr to "last diagnostic\n")) {
            assertTrue(tail.startsWith(truncation))
            val retained = tail.removePrefix(truncation)
            assertEquals(HGL_CONSOLE_DIAGNOSTIC_LIMIT, retained.length)
            assertTrue(retained.endsWith(lastLine))
        }
    }

    fun testRunConsoleExecutesOnlyTheSelectedCase() {
        val source = """
            module checkout.suite part checks
            test ordinary { assert true }
            integration_test live { assert true }
            test broken { assert false }
        """.trimIndent()
        val root = File(project.basePath!!, "case with spaces").apply { mkdirs() }
        val checks = root.resolve("checks.hgl").apply { writeText(source) }
        root.resolve("other.hgl").writeText("module other\ntest ordinary { assert false }\nintegration_test live { assert false }\n")
        val settings = project.service<HglTestSettings>()
        val before = settings.state
        try {
            settings.loadState(HglTestSettings.Options(System.getenv("HGL_TEST_CLI"), root.path))
            myFixture.configureFromExistingVirtualFile(VfsUtil.findFileByIoFile(checks, true)!!)
            for (case in listOf("ordinary", "live", "broken")) {
                val leaf = myFixture.file.findElementAt(source.indexOf(" $case {") + 1)!!
                val output = runInConsole(runConfigurationAt(leaf)) { view, _ ->
                    val root = view.resultsViewer.testsRootNode
                    PlatformTestUtil.waitWithEventsDispatching("missing test result", { root.isFinal && root.children.isNotEmpty() }, 10)
                    val result = root.children.single()
                    assertEquals("checkout.suite::$case", result.name)
                    assertEquals(case != "broken", result.isPassed)
                    assertEquals(case == "broken", result.isDefect)
                }
                val expected = if (case == "broken") "failed" else "passed"
                val cases = output.stdout.lines().filter { "executable " in it && "::" in it }
                assertSize(1, cases)
                assertTrue(output.stdout + output.stderr, cases.single().contains("checkout.suite::$case"))
                assertTrue(output.stdout, cases.single().trimStart().startsWith(expected, ignoreCase = true))
                assertEquals(output.stdout + output.stderr, case != "broken", output.exitCode == 0)
            }
        } finally {
            settings.loadState(before)
        }
    }

    fun testFailingEvalShowsTheCompilersExpectedAndActualLine() {
        val source = """
            module checkout.evals
            fn ticks(tick: i64) -> i64 {
                when { return tick * 10 }
            }
            test wrong {
                assert eval ticks(tick: [1, 2, 3]) == [10, 20, 99]
            }
        """.trimIndent()
        val root = File(project.basePath!!, "eval sources").apply { mkdirs() }
        val file = root.resolve("evals.hgl").apply { writeText(source) }
        val settings = project.service<HglTestSettings>()
        val before = settings.state
        try {
            settings.loadState(HglTestSettings.Options(System.getenv("HGL_TEST_CLI"), root.path))
            myFixture.configureFromExistingVirtualFile(VfsUtil.findFileByIoFile(file, true)!!)
            val leaf = myFixture.file.findElementAt(source.indexOf(" wrong {") + 1)!!
            val output = runInConsole(runConfigurationAt(leaf)) { view, output ->
                val tree = view.resultsViewer.testsRootNode
                PlatformTestUtil.waitWithEventsDispatching("missing failing eval result", {
                    tree.isFinal && tree.children.isNotEmpty()
                }, 10)
                val result = tree.children.single()
                assertEquals("checkout.evals::wrong", result.name)
                assertTrue(result.isDefect)
                val detail = output.stdout.lines().single { it.startsWith("    ") }.removePrefix("    ")
                assertTrue(detail, "the eval has 30" in detail && "the trace written out has 99" in detail)
                assertEquals("the failed node must show the compiler's line unchanged", detail, result.errorMessage)
            }
            assertEquals(output.stdout + output.stderr, 1, output.exitCode)
        } finally {
            settings.loadState(before)
        }
    }

    fun testCompileErrorGivesARunnerErrorAndNoCase() {
        val source = """
            module checkout.broken
            test broken {
                assert 1
            }
        """.trimIndent()
        val root = File(project.basePath!!, "broken sources").apply { mkdirs() }
        val file = root.resolve("broken.hgl").apply { writeText(source) }
        val settings = project.service<HglTestSettings>()
        val before = settings.state
        try {
            settings.loadState(HglTestSettings.Options(System.getenv("HGL_TEST_CLI"), root.path))
            myFixture.configureFromExistingVirtualFile(VfsUtil.findFileByIoFile(file, true)!!)
            val leaf = myFixture.file.findElementAt(source.indexOf(" broken {") + 1)!!
            val output = runInConsole(runConfigurationAt(leaf)) { view, output ->
                val tree = view.resultsViewer.testsRootNode
                PlatformTestUtil.waitWithEventsDispatching("missing runner error", {
                    tree.isFinal && tree.children.isNotEmpty()
                }, 10)
                val error = tree.children.single()
                assertEquals("hgl test", error.name)
                assertTrue(error.isDefect)
                assertTrue(error.errorMessage.orEmpty(), "error[type/type.mismatch]" in error.errorMessage.orEmpty())
                assertTrue(error.errorMessage.orEmpty(), "an `assert` takes a `bool`" in error.errorMessage.orEmpty())
                assertTrue(output.stdout, "no case was run" in output.stdout)
                assertTrue(output.stdout, output.stdout.lines().none { "executable " in it })
                // The compiler's first primary location opens the bad `assert` operand.
                error.navigate(true)
                val offset = source.indexOf("assert 1") + "assert ".length
                val virtual = VfsUtil.findFileByIoFile(file, true)!!
                PlatformTestUtil.waitWithEventsDispatching("pre-run failure did not navigate to its diagnostic", {
                    val editor = FileEditorManager.getInstance(project).selectedTextEditor
                        ?: return@waitWithEventsDispatching false
                    FileDocumentManager.getInstance().getFile(editor.document) == virtual && editor.caretModel.offset == offset
                }, 10)
                val editor = FileEditorManager.getInstance(project).selectedTextEditor!!
                assertEquals(listOf(virtual), FileEditorManager.getInstance(project).selectedFiles.toList())
                assertEquals('1', editor.document.charsSequence[editor.caretModel.offset])
            }
            assertEquals(output.stdout + output.stderr, 1, output.exitCode)
        } finally {
            settings.loadState(before)
        }
    }

    fun testLinkedSourceRootNavigatesItsFailuresThroughTheWrittenPath() {
        val base = File(project.basePath!!)
        val real = base.resolve("real sources").apply { mkdirs() }
        real.resolve("checks.hgl").writeText("""
            module checkout.linked
            test passing { assert true }
            test failing { assert false }
            # expect-error(parse, "string.unclosed")
            ${'\t'}const fn wrong_code() -> str => "🙂a\q"
            # expect-error(type, "type.mismatch")
            const fn missing() -> i64 => 1
        """.trimIndent())
        val linked = base.resolve("linked:12:34: sources")
        Files.createSymbolicLink(linked.toPath(), real.toPath())
        val linkedRoot = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(linked.toPath())!!
        assertEquals(linked.path, linkedRoot.path)
        val settings = project.service<HglTestSettings>()
        val before = settings.state
        try {
            settings.loadState(HglTestSettings.Options(System.getenv("HGL_TEST_CLI"), "linked:12:34: sources"))
            val configuration = HglRunTestsAction().settingsFor(project, linkedRoot).configuration
            val output = runInConsole(configuration) { view, _ ->
                val tree = view.resultsViewer.testsRootNode
                PlatformTestUtil.waitWithEventsDispatching("missing linked-root results", {
                    tree.isFinal && tree.children.size == 4
                }, 10)
                assertTrue(tree.children.single { it.name == "checkout.linked::passing" }.isPassed)
                val failures = tree.children.filter { it.isDefect }
                assertEquals(3, failures.size)
                for (failed in failures) {
                    val message = failed.errorMessage!!
                    val expected = Regex("""^expected \S+ on line (\d+) of (.*): not reported$""")
                    val positioned = message.lines().firstNotNullOfOrNull { detail ->
                        if (expected.matches(detail)) null else Regex("""^reported \S+ at (.*):(\d+):(\d+), not expected""").find(detail)
                            ?: Regex("""^(.*):(\d+):(\d+): """).find(detail)
                    }
                    val location = positioned?.let { Triple(it.groupValues[1], it.groupValues[2].toInt() - 1,
                        it.groupValues[3].toInt() - 1) } ?: message.lines().firstNotNullOfOrNull(expected::find)!!
                        .let { Triple(it.groupValues[2], it.groupValues[1].toInt() - 1, 0) }
                    val (reportedPath, line, column) = location
                    assertEquals("the compiler must report the path written in the root", "linked:12:34: sources/checks.hgl",
                        reportedPath)
                    val written = File(base, reportedPath)
                    val file = LocalFileSystem.getInstance().refreshAndFindFileByPath(written.path)!!
                    assertEquals(written.path, file.path)
                    assertEquals(real.resolve("checks.hgl").canonicalPath, file.canonicalPath)
                    failed.navigate(true)
                    val document = FileDocumentManager.getInstance().getDocument(file)!!
                    val lineText = document.getText(TextRange(document.getLineStartOffset(line), document.getLineEndOffset(line)))
                    val offset = document.getLineStartOffset(line) + lineText.offsetByCodePoints(0, column)
                    PlatformTestUtil.waitWithEventsDispatching("failed test did not navigate to its diagnostic", {
                        val editor = FileEditorManager.getInstance(project).selectedTextEditor
                            ?: return@waitWithEventsDispatching false
                        FileDocumentManager.getInstance().getFile(editor.document) == file && editor.caretModel.offset == offset
                    }, 10)
                    val editor = FileEditorManager.getInstance(project).selectedTextEditor!!
                    assertEquals(listOf(file), FileEditorManager.getInstance(project).selectedFiles.toList())
                    assertEquals(offset, editor.caretModel.offset)
                    if ("reported parse/string.unknown_escape" in message) {
                        assertEquals("the caret must reach the unexpected escape", '\\',
                            editor.document.charsSequence[editor.caretModel.offset])
                    }
                }
            }
            assertEquals(output.stdout + output.stderr, 1, output.exitCode)
            assertTrue(output.stdout, "rejection cases: 0 passed, 2 failed" in output.stdout)
            assertTrue(output.stdout, "executable cases: 1 passed, 1 failed, 0 not run" in output.stdout)
        } finally {
            settings.loadState(before)
        }
    }

    fun testRunDocumentationExampleFromItsPrintedSelector() {
        val root = FileUtil.createTempDirectory("hgl doc examples", null, true)
        root.resolve("case.hgl").writeText("""
            /** Checks for this part.
            Examples:
                ~~~hgl no-run
                shown
                ~~~
                ~~~hgl
                assert true
                ~~~
            */
            module checkout.suite part checks
            test unrelated { assert false }
        """.trimIndent())
        File("src/test/testData/documentation/native_property.hgl").copyTo(root.resolve("native_property.hgl"))
        val settings = project.service<HglTestSettings>()
        val before = settings.state
        try {
            settings.loadState(HglTestSettings.Options(System.getenv("HGL_TEST_CLI"), root.path))
            val config = HglTestType().createTemplateConfiguration(project)
            for (example in listOf("checkout.suite::[part checks]#example-2", "examples.properties::Meter.if#example-1")) {
                config.selector = example
                val output = runInConsole(config) { view, _ ->
                    val tree = view.resultsViewer.testsRootNode
                    PlatformTestUtil.waitWithEventsDispatching("missing documentation test result", {
                        tree.isFinal && tree.children.isNotEmpty()
                    }, 10)
                    assertEquals(example, tree.children.single().name)
                    assertTrue(tree.children.single().isPassed)
                }
                assertEquals(output.stdout + output.stderr, 0, output.exitCode)
            }
        } finally {
            settings.loadState(before)
        }
    }

    fun testRunConsoleExecutesOnlyTheSelectedApplication() {
        val root = File(project.basePath!!, "application sources").apply { mkdirs() }
        root.resolve("source.hgl").writeText("""
            module demo.source
            export fn emit(const value: i64) -> i64 {
                yield 1s: value
            }
        """.trimIndent())
        val apps = mapOf("east" to 7, "west" to 9)
        for ((name, value) in apps) {
            root.resolve("$name.hgl").writeText("""
                application demo.$name.backtest
                use demo.source::{emit}
                eval emit(value: $value)
            """.trimIndent())
        }
        val settings = project.service<HglTestSettings>()
        val before = settings.state
        try {
            settings.loadState(HglTestSettings.Options(System.getenv("HGL_TEST_CLI"), root.name))
            for ((name, value) in apps) {
                myFixture.configureByText("$name.hgl", "<caret>" + root.resolve("$name.hgl").readText())
                val leaf = myFixture.file.findElementAt(myFixture.caretOffset)!!
                val output = runInConsole(runConfigurationAt(leaf))
                assertEquals(output.stdout + output.stderr, 0, output.exitCode)
                assertEquals(listOf("1970-01-01T00:00:01.000001Z  $value",
                    "ran demo.$name.backtest on hgraph: 1 publication"), output.stdout.trim().lines())
            }
        } finally {
            settings.loadState(before)
        }
    }

    fun testGenerateDocsHandlesUnmarkedLegacyAndNewSites() {
        val root = FileUtil.createTempDirectory("hgl docs", null, true)
        val source = root.resolve("guide.hgl")
        source.writeText("module guide\n/** Welcomes the reader. */\nexport const fn greeting() -> str => \"Hello\"\n")
        val existing = root.resolve("legacy").apply { mkdir() }
        existing.resolve("index.html").writeText("old site")
        existing.resolve("documentation.json").writeText("old model")
        val settings = project.service<HglBuildFile>()
        val build = HglBuild(compiler = requireNotNull(System.getenv("HGL_TEST_CLI")),
            sourceRoots = listOf(source.path), docsDir = existing.path)
        settings.save(build, null)
        try {
            HglGenerateDocs.generate(project, null, EmptyProgressIndicator())
            fail("An unmarked site's files must be preserved")
        } catch (error: ExecutionException) {
            assertTrue(error.message.orEmpty(), error.message.orEmpty().contains("documentation output"))
        }
        assertEquals("old site", existing.resolve("index.html").readText())
        assertEquals("old model", existing.resolve("documentation.json").readText())

        // A version 1 site records its marker and the HTML files it owns.
        existing.resolve(".hgl-doc").writeText("hgl doc HTML site version 1\n")
        existing.resolve(".hgl-doc-files").writeText("index.html\n")
        assertEquals(existing.resolve("index.html"), HglGenerateDocs.generate(project, null, EmptyProgressIndicator()).toFile())
        assertTrue(existing.resolve("documentation.json").readText().contains("greeting"))

        val output = root.resolve("reference")
        settings.save(build.copy(docsDir = output.path), build)
        val index = HglGenerateDocs.generate(project, null, EmptyProgressIndicator()).toFile()
        assertEquals(output.resolve("index.html"), index)
        output.resolve("notes.txt").writeText("keep")
        assertEquals(index, HglGenerateDocs.generate(project, null, EmptyProgressIndicator()).toFile())
        assertTrue(index.isFile)
        myFixture.configureByText("consumer.hgl", "module consumer\nuse guide::{greeting}\nconst fn read() => gre<caret>eting()")
        val targets = HglDocumentationTargetProvider().documentationTargets(myFixture.file, myFixture.caretOffset)
        val hint = targets.single().computeDocumentationHint()!!
        assertTrue(hint, "Welcomes the reader." in hint)
        assertEquals("keep", output.resolve("notes.txt").readText())
    }

    fun testNewProjectRunsHelloWorldAndItsTestFromTheGutter() {
        val root = VfsUtil.findFileByIoFile(File(project.basePath!!), true)!!
        val settings = project.service<HglTestSettings>()
        val before = settings.state
        try {
            settings.loadState(HglTestSettings.Options(compilerOverride = System.getenv("HGL_TEST_CLI")))
            val starter = hglStarter()
            starter.generateProject(project, root, starter.createPeer().settings, module)

            val shared = project.service<HglBuildFile>()
            val initial = shared.read()!!
            val build = initial.copy(buildDir = "custom build", docsDir = "api reference")
            shared.save(build, initial)
            val index = HglGenerateDocs.generate(project, null, EmptyProgressIndicator()).toFile()
            assertEquals(root.toNioPath().resolve("api reference/index.html"), index.toPath())
            assertTrue(index.isFile)
            assertTrue(index.parentFile.resolve("documentation.json").readText().contains("greeting"))

            fun runAt(path: String, token: String): ProcessOutput {
                myFixture.configureFromExistingVirtualFile(root.findFileByRelativePath(path)!!)
                val leaf = myFixture.file.findElementAt(myFixture.file.text.indexOf(token))!!
                assertNotNull(HglRunGutter().getInfo(leaf))
                return runInConsole(runConfigurationAt(leaf))
            }

            val app = runAt("src/main.hgl", "application")
            assertEquals(app.stderr, 0, app.exitCode)
            assertEquals(listOf("1970-01-01T00:00:00.000001Z  \"Hello, world!\"",
                "ran hello.main on hgraph: 1 publication"), app.stdout.trim().lines())
            assertTrue(root.toNioPath().resolve("custom build/build.ninja").toFile().isFile)
            val test = runAt("src/hello.hgl", "says_hello")
            assertEquals(test.stdout + test.stderr, 0, test.exitCode)
            assertTrue(test.stdout, Regex("passed\\s+executable\\s+hello::says_hello").containsMatchIn(test.stdout))
        } finally {
            settings.loadState(before)
        }
    }

    fun testBuildProducesIndexableCppForStarterProject() {
        val root = VfsUtil.findFileByIoFile(File(project.basePath!!), true)!!
        val starter = hglStarter()
        starter.generateProject(project, root, starter.createPeer().settings, module)
        val shared = project.service<HglBuildFile>()
        val initial = shared.read()!!
        val compiler = requireNotNull(System.getenv("HGL_TEST_CLI"))
        shared.save(initial.copy(compiler = compiler, buildDir = "native output"), initial)
        val retired = root.toNioPath().resolve("src/retired.hgl").toFile()
        retired.writeText("application retired\nuse hello::{greeting}\neval greeting()\n")
        var database = HglBuildAction.build(project, null, EmptyProgressIndicator())
        assertEquals(root.toNioPath().resolve("native output/compile_commands.json"), database.toNioPath())
        val units = JsonParser.parseString(database.toNioPath().toFile().readText()).asJsonArray
            .map { File(it.asJsonObject["file"].asString).name }.toSet()
        val releaseCommands = database.toNioPath().toFile().readText()
        val debugDatabase = HglBuildAction.build(project, null, EmptyProgressIndicator(), debug = true)
        assertEquals(root.toNioPath().resolve("native output/debug/compile_commands.json"), debugDatabase.toNioPath())
        val debugCommands = debugDatabase.toNioPath().toFile().readText()
        assertTrue(debugCommands, "-O0" in debugCommands && "-g" in debugCommands)
        assertEquals(releaseCommands, database.toNioPath().toFile().readText())
        val release = database.toNioPath().parent
        val debug = debugDatabase.toNioPath().parent
        val stale = "applications/app-retired.cpp"
        assertTrue(release.resolve(stale).toFile().isFile && debug.resolve(stale).toFile().isFile)
        assertTrue(retired.delete())
        database = HglBuildAction.build(project, null, EmptyProgressIndicator(), clean = true)
        assertNull(database.parent.findFileByRelativePath(stale))
        assertTrue(debug.resolve(stale).toFile().isFile)
        val releaseAfterClean = database.toNioPath().toFile().readText()
        val rebuiltDebug = HglBuildAction.build(project, null, EmptyProgressIndicator(), debug = true, clean = true)
        assertNull(rebuiltDebug.parent.findFileByRelativePath(stale))
        assertTrue("-O0" in rebuiltDebug.toNioPath().toFile().readText())
        assertEquals(releaseAfterClean, database.toNioPath().toFile().readText())
        val expected = setOf("mod-hello.cpp", "app-hello-main.cpp")
        assertTrue(units.toString(), units.containsAll(expected))
        project.getService(HglCompilationDatabaseImporter::class.java)?.let { importer ->
            enableImports()
            importer.load(database)
            PlatformTestUtil.waitWithEventsDispatching("CLion did not import the starter's generated C++", {
                val imported = importedCppFiles(project, database)
                imported.containsAll(expected) && "app-retired.cpp" !in imported
            }, 60)
        }
    }

    fun testProjectFolderRunsOrdinaryTestsRecursivelyInTheResultsTree() {
        val base = File(project.basePath!!)
        val src = base.resolve("src").apply { mkdirs() }
        src.resolve("outer.hgl").writeText("module outer\ntest first { assert true }")
        src.resolve("nested").apply { mkdir() }.resolve("inner.hgl").writeText(
            "module inner\ntest second { assert true }\nintegration_test live { assert false }")
        val shared = project.service<HglBuildFile>()
        shared.save(HglBuild(compiler = System.getenv("HGL_TEST_CLI")), null)
        val folder = VfsUtil.findFileByIoFile(src, true)!!
        val configuration = HglRunTestsAction().settingsFor(project, folder).configuration
        val output = runInConsole(configuration) { view, _ ->
            val root = view.resultsViewer.testsRootNode
            PlatformTestUtil.waitWithEventsDispatching("missing ordinary test results", { root.isFinal && root.children.size == 2 }, 10)
            assertEquals(setOf("outer::first", "inner::second"), root.children.map { it.name }.toSet())
            assertTrue(root.children.all { it.isPassed })
        }
        assertEquals(output.stdout + output.stderr, 0, output.exitCode)
    }

    fun testFolderRunReportsRejectedCasesAsPassedOrFailed() {
        val base = File(project.basePath!!)
        fun source(path: String, text: String) = base.resolve(path).apply {
            parentFile.mkdirs()
            writeText(text.trimIndent())
        }
        source("core/hgl/lib.hgl", "module lib\nexport const fn one() -> i64 => 1")
        // The source root holds a rejected case, as hgl_core's conformance tree does (#256).
        source("core/tests/rejected/good.hgl", """
            module good
            # expect-error(type, "type.mismatch")
            const fn wrong() -> i64 => true
        """)
        source("core/tests/rejected/unmet.hgl", """
            module unmet
            # expect-error(type, "type.mismatch")
            const fn right() -> i64 => 1
        """)
        val compiler = requireNotNull(System.getenv("HGL_TEST_CLI"))
        project.service<HglBuildFile>().save(HglBuild(compiler = compiler, sourceRoots = listOf("core")), null)
        val folder = VfsUtil.findFileByIoFile(base.resolve("core/tests"), true)!!
        val output = runInConsole(HglRunTestsAction().settingsFor(project, folder).configuration) { view, _ ->
            val root = view.resultsViewer.testsRootNode
            PlatformTestUtil.waitWithEventsDispatching("missing rejection results", { root.isFinal && root.children.size == 2 }, 10)
            val cases = root.children.associateBy { it.name }
            val met = cases.entries.single { it.key.endsWith("core/tests/rejected/good.hgl:3 const fn wrong") }.value
            val unmet = cases.entries.single { it.key.endsWith("core/tests/rejected/unmet.hgl:3 const fn right") }.value
            assertTrue(met.isPassed)
            assertTrue(unmet.isDefect)
            assertTrue(unmet.errorMessage.orEmpty(), "type/type.mismatch" in unmet.errorMessage.orEmpty())
        }
        assertEquals(output.stdout + output.stderr, 1, output.exitCode)
        assertTrue(output.stdout, "rejection cases: 1 passed, 1 failed" in output.stdout)
    }

    fun testScopedActionsUseDependenciesAndSeparateOrdinaryAndIntegrationCases() {
        val base = File(project.basePath!!)
        fun source(path: String, text: String) = base.resolve(path).apply {
            parentFile.mkdirs()
            writeText(text.trimIndent())
        }
        source("support/value.hgl", "module support\nexport const fn one() -> i64 => 1")
        // These deliberately failing neighbours must never appear in the selected results.
        source("src/unrelated.hgl", """
            module elsewhere
            test bad { assert false }
            integration_test also_bad { assert false }
            # expect-error(type, "type.mismatch")
            const fn wrong() -> i64 => true
        """)
        val file = source("src/chosen/cases.hgl", """
            module features
            use support::{one}
            test ordinary { assert one() == 1 }
            integration_test live { assert one() == 1 }
            integration_test rejects {
                # expect-error(type, "type.mismatch")
                assert 1
            }
        """)
        source("src/chosen/nested/cases.hgl", "module nested\ntest ordinary { assert true }\nintegration_test live { assert true }")
        val compiler = requireNotNull(System.getenv("HGL_TEST_CLI"))
        project.service<HglBuildFile>().save(HglBuild(compiler = compiler, sourceRoots = listOf("support"), testRoots = listOf("src")), null)
        val selected = VfsUtil.findFileByIoFile(file, true)!!
        for (target in listOf(selected, selected.parent)) {
            for ((action, test) in listOf(HglRunTestsAction() to "ordinary", HglRunIntegrationTestsAction() to "live")) {
                val settings = action.settingsFor(project, target)
                val output = runInConsole(settings.configuration) { view, _ ->
                    val root = view.resultsViewer.testsRootNode
                    PlatformTestUtil.waitWithEventsDispatching("missing scope results", { root.isFinal && root.children.isNotEmpty() }, 10)
                    val modules = if (target.isDirectory) listOf("features", "nested") else listOf("features")
                    val expected = modules.map { "${it}::$test" }.toMutableSet()
                    if (action is HglRunIntegrationTestsAction) expected.add("features::rejects")
                    assertEquals(expected, root.children.map { it.name }.toSet())
                    assertTrue(root.children.all { it.isPassed })
                }
                assertEquals(output.stdout + output.stderr, 0, output.exitCode)
            }
        }
    }

    fun testProjectSuiteLoadsLibraryAndRunsOnlyConfiguredTestRoots() {
        val base = File(project.basePath!!)
        val library = base.resolve("core/hgl").apply { mkdirs() }
        library.resolve("operations.hgl").writeText("module library\nexport const fn one() -> i64 => 1\ntest unselected { assert false }")
        val cases = base.resolve("core/tests").apply { mkdirs() }
        cases.resolve("checks.hgl").writeText("module checks\nuse library::{one}\ntest selected { assert one() == 1 }")
        val compiler = requireNotNull(System.getenv("HGL_TEST_CLI"))
        project.service<HglBuildFile>().save(HglBuild(compiler = compiler, sourceRoots = listOf("core/hgl"),
            testRoots = listOf("core/tests")), null)
        val targets = project.service<HglProjectTargets>()
        targets.start()
        val manager = RunManager.getInstance(project)
        PlatformTestUtil.waitWithEventsDispatching("Missing test module", {
            manager.allSettings.any { it.name == "checks — Tests" }
        }, 10)
        assertFalse(manager.allSettings.any { it.name == "library — Tests" })
        for (name in listOf("checks — Tests", "All HGL Tests")) {
            val config = manager.allSettings.single { it.name == name }.configuration
            val result = runInConsole(config) { view, _ ->
                val root = view.resultsViewer.testsRootNode
                PlatformTestUtil.waitWithEventsDispatching("Missing selected test result", { root.isFinal && root.children.isNotEmpty() }, 10)
                assertEquals("checks::selected", root.children.single().name)
                assertTrue(root.children.single().isPassed)
            }
            assertEquals(result.stdout + result.stderr, 0, result.exitCode)
        }
    }

    fun testToolbarApplicationsModulePartsAndAllTests() {
        val root = File(project.basePath!!).resolve("src").apply { mkdirs() }
        fun source(path: String, text: String) {
            val file = root.resolve(path)
            file.parentFile.mkdirs()
            file.writeText(text)
        }
        source("primary.hgl", "module prices\nexport fn emit() -> i64 { yield 1s: 7 }\ntest ordinary { assert true }")
        source("nested/parts.hgl", "module prices part extra\ntest extra_check { assert true }\nintegration_test live { assert true }")
        source("other.hgl", "module other\ntest ordinary { assert true }\nintegration_test live { assert true }")
        for (app in listOf("demo.east", "demo.west")) {
            source("$app.hgl", "application $app\nuse prices::{emit}\neval emit()")
        }
        val shared = project.service<HglBuildFile>()
        val compiler = requireNotNull(System.getenv("HGL_TEST_CLI"))
        shared.save(HglBuild(compiler = compiler), null)
        val targets = project.service<HglProjectTargets>()
        targets.start()
        val manager = RunManager.getInstance(project)
        PlatformTestUtil.waitWithEventsDispatching("Toolbar did not discover both applications", {
            manager.allSettings.any { it.name == "demo.west" }
        }, 15)
        fun target(name: String) = manager.allSettings.singleOrNull { it.name == name }?.configuration
            ?: error("Missing $name among ${manager.allSettings.map { it.name }}")
        for (app in listOf("demo.east", "demo.west")) {
            val config = target(app)
            val result = runInConsole(config)
            assertEquals(result.stdout + result.stderr, 0, result.exitCode)
            assertTrue(result.stdout, result.stdout.contains("ran $app on hgraph: 1 publication"))
        }
        val groups = mapOf(
            "prices — Tests" to setOf("prices::ordinary", "prices::extra_check"),
            "prices — Integration Tests" to setOf("prices::live"),
            "All HGL Tests" to setOf("prices::ordinary", "prices::extra_check", "other::ordinary"),
            "All HGL Integration Tests" to setOf("prices::live", "other::live"),
        )
        for ((name, expected) in groups) {
            val configuration = target(name)
            val result = runInConsole(configuration) { view, _ ->
                val tree = view.resultsViewer.testsRootNode
                PlatformTestUtil.waitWithEventsDispatching("missing toolbar results", { tree.isFinal && tree.children.isNotEmpty() }, 10)
                assertEquals(expected, tree.children.map { it.name }.toSet())
                assertTrue(tree.children.all { it.isPassed })
            }
            assertEquals(result.stdout + result.stderr, 0, result.exitCode)
        }
    }

    private fun runInConsole(
        configuration: RunConfiguration,
        inspect: ((SMTRunnerConsoleView, ProcessOutput) -> Unit)? = null,
    ): ProcessOutput {
        val executor = DefaultRunExecutor.getRunExecutorInstance()
        val environment = ExecutionEnvironmentBuilder.create(executor, configuration).build()
        environment.putUserData(HGL_RUN_PROGRESS, "json")
        val result = configuration.getState(executor, environment)!!.execute(executor, environment.runner)!!
        val handler = result.processHandler!!
        try {
            val capture = HglCompilerConsoleCapture()
            handler.addProcessListener(capture)
            handler.startNotify()
            val output = capture.awaitExit(configuration.name)
            inspect?.invoke(result.executionConsole as SMTRunnerConsoleView, output)
            return output
        } finally {
            if (!handler.isProcessTerminated) handler.destroyProcess()
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            result.executionConsole?.let(Disposer::dispose)
            Disposer.dispose(environment)
        }
    }
}
