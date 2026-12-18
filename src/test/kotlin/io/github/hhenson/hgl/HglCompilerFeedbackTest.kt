package io.github.hhenson.hgl

import com.intellij.build.BuildViewManager
import com.intellij.build.events.BuildEvent
import com.intellij.build.events.FailureResult
import com.intellij.build.events.FinishBuildEvent
import com.intellij.build.events.OutputBuildEvent
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.application.invokeAndWaitIfNeeded
import com.intellij.openapi.components.service
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.util.ProgressIndicatorBase
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.replaceService
import io.github.hhenson.hgl.project.HglBuild
import io.github.hhenson.hgl.project.HglBuildAction
import io.github.hhenson.hgl.project.HglBuildFile
import io.github.hhenson.hgl.project.HglBuildOutput
import io.github.hhenson.hgl.project.HglBuildView
import io.github.hhenson.hgl.run.HglCompatibility
import io.github.hhenson.hgl.run.HglCompilerVersion
import io.github.hhenson.hgl.run.HglPins
import io.github.hhenson.hgl.run.HglRelease
import io.github.hhenson.hgl.run.appendHomebrewBin
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** A light project whose HGL compiler is a shell script the test writes. */
abstract class HglFakeCompilerFixture : HglEditorFixture() {
    private val descriptor = LightProjectDescriptor()
    override fun getProjectDescriptor() = descriptor

    protected val base get() = File(project.basePath!!)
    protected val tested get() = "hgl ${HglCompatibility.tested} (hgraph ${HglCompatibility.testedHgraph})"
    private var drivers = 0

    /** What a build wrote; a test thread can wait for it, as the build writes it. */
    internal class Recorder : HglBuildOutput {
        private val parts = StringBuilder()
        private val lock = Object()
        val text get() = synchronized(lock) { parts.toString() }
        fun add(text: String) = synchronized(lock) { parts.append(text); lock.notifyAll() }
        override fun text(text: String, stderr: Boolean) = add(text)
        override fun progress(message: String) = add("$message\n")

        /** Blocks until the text so far satisfies [ready]; call it off the EDT. */
        fun await(ready: (String) -> Boolean) = synchronized(lock) { while (!ready(parts.toString())) lock.wait() }
    }

    /** A compiler that answers `--version` with [version] and runs [body] for anything else. */
    protected fun compiler(version: String, body: String): File =
        script("if [ \"\$1\" = --version ]; then echo '$version'; exit 0; fi\n$body")

    /** A compiler that runs [body] for every call, `--version` included. */
    protected fun script(body: String): File {
        val driver = base.resolve("hgl-driver-${drivers++}")
        driver.writeText("#!/bin/sh\n$body\n")
        driver.setExecutable(true)
        use(driver.path)
        return driver
    }

    protected fun use(compiler: String) = invokeAndWaitIfNeeded {
        val settings = project.service<HglBuildFile>()
        settings.save(HglBuild(compiler = compiler, sourceRoots = listOf("src")), settings.read())
    }

    internal fun failure(output: HglBuildOutput = Recorder()): String = try {
        HglBuildAction.build(project, null, ProgressIndicatorBase().apply { start() }, output = output)
        error("The build should have failed")
    } catch (error: ExecutionException) {
        error.message.orEmpty()
    }
}

/**
 * Build failures, version messages and compiler lookup that start no compiler process (#249).
 * HglCompilerProcessTest runs the cases that need one.
 */
class HglCompilerFeedbackTest : HglFakeCompilerFixture() {
    fun testCancelledBuildStartsNoCompiler() {
        if (SystemInfo.isWindows) return
        compiler(tested, "touch ran")
        val indicator = ProgressIndicatorBase().apply { start(); cancel() }
        try {
            HglBuildAction.build(project, null, indicator)
            fail("A cancelled build should not run")
        } catch (_: ProcessCanceledException) {
        }
        assertFalse(base.resolve("ran").exists())
    }

    fun testMissingCompilerIsNamed() {
        use("hgl-not-installed-249")
        val message = failure()
        assertTrue(message, "The HGL compiler \"hgl-not-installed-249\" was not found on PATH" in message)
        assertTrue(message, "Settings | Build, Execution, Deployment | HGL" in message)
    }

    fun testDesktopPathWithoutHomebrewFindsTheCompilerThere() {
        if (SystemInfo.isWindows) return
        // A Finder-launched IDE has no shell PATH; the command builder appends Homebrew's bin.
        val brew = base.resolve("brew-bin").apply { mkdirs() }
        val empty = base.resolve("empty-bin").apply { mkdirs() }
        brew.resolve("hgl").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
        val bare = GeneralCommandLine("hgl").withEnvironment("PATH", empty.path)
        val message = try {
            HglCompilerVersion.locate(bare)
            error("hgl should not be found")
        } catch (error: ExecutionException) { error.message.orEmpty() }
        assertTrue(message, "was not found on PATH (${empty.path})" in message)
        val desktop = GeneralCommandLine("hgl").withEnvironment("PATH", empty.path).apply { appendHomebrewBin(brew.path) }
        assertEquals(brew.resolve("hgl"), HglCompilerVersion.locate(desktop))
    }

    fun testLookupSkipsAFileThatCannotRun() {
        if (SystemInfo.isWindows) return
        val first = base.resolve("stale-bin").apply { mkdirs() }
        val second = base.resolve("good-bin").apply { mkdirs() }
        first.resolve("hgl").writeText("not a program")
        val good = second.resolve("hgl").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
        assertEquals(good, HglCompilerVersion.findInPath("hgl", "${first.path}${File.pathSeparator}${second.path}", null))
        val command = GeneralCommandLine("hgl").withEnvironment("PATH", "${first.path}${File.pathSeparator}${second.path}")
        assertEquals(good, HglCompilerVersion.locate(command))
    }

    fun testWindowsLookupAddsExecutableExtensions() {
        val first = base.resolve("win-first").apply { mkdirs() }
        val second = base.resolve("win-second").apply { mkdirs() }
        val exe = second.resolve("hgl.exe").apply { writeText(""); setExecutable(true) }
        val path = "${first.path};${second.path}"
        assertEquals(exe, HglCompilerVersion.findInPath("hgl", path, ".COM;.EXE;.BAT;.CMD"))
        assertEquals(exe, HglCompilerVersion.findInPath("hgl.exe", path, ".COM;.EXE"))
        assertNull(HglCompilerVersion.findInPath("hgl", path, ".BAT;.CMD"))
        assertNull(HglCompilerVersion.findInPath("hgl", second.path, null))
    }

    fun testBuildToolWindowShowsOutputAndFailure() {
        val events = CopyOnWriteArrayList<BuildEvent>()
        // Tests get a build view that drops events; record what the real one would show.
        val recorder = object : BuildViewManager(project) {
            override fun onEvent(buildId: Any, event: BuildEvent) { events.add(event) }
        }
        project.replaceService(BuildViewManager::class.java, recorder, testRootDisposable)
        val view = HglBuildView(project, "Build HGL project", base.path, ProgressIndicatorBase().apply { start() })
        view.text("error: boom\n", true)
        view.progress("hgl is still running (10 s)")
        view.failed("hgl build exited with code 1.")
        val output = events.filterIsInstance<OutputBuildEvent>().joinToString("") { it.message }
        assertTrue(output, "error: boom" in output && "still running" in output && "exited with code 1" in output)
        assertEquals(output, 1, Regex("error: boom").findAll(output).count())
        assertInstanceOf(events.filterIsInstance<FinishBuildEvent>().single().result, FailureResult::class.java)
    }

    fun testOlderNewerAndUnknownVersionsNameThePartsAndCore() {
        val core = HglCompatibility.core.take(7)
        val older = HglCompilerVersion.parse("/opt/hgl", "hgl 2026.11.1 (hgraph 0.9.30)").mismatch()!!
        for (part in listOf("Version mismatch", "HGL plugin ${HglCompatibility.plugin}", "needs hgl ${HglCompatibility.minimum} or later",
            "tested with $tested", "/opt/hgl is hgl 2026.11.1 (hgraph 0.9.30)", "Update the compiler",
            "plugin pins hgl_core $core", "hgl 2026.11.1 (hgraph 0.9.30) does not report the hgl_core it bundles",
            "tested compiler (hgl ${HglCompatibility.tested}, build ${HglCompatibility.testedCommit.take(7)}) bundles " +
                "hgl_core ${HglCompatibility.testedCore.take(7)}")) {
            assertTrue("$part\n$older", part in older)
        }
        val newer = HglCompilerVersion.parse("/opt/hgl", "hgl 2099.1.1 (hgraph 9.9.9)").mismatch()!!
        assertTrue(newer, "newer than tested" in newer && "update the HGL plugin" in newer && "hgl_core $core" in newer)
        assertFalse(HglCompilerVersion.parse("/opt/hgl", "hgl 2026.11.1").isSupported)
    }

    private val pins = HglPins(core = "2f1df0a633608abb50b955323090d9834938ba95", testedRelease = HglRelease(listOf(2026, 12, 3)),
        testedCommit = "480102a3367ea6571e01cf2f44638ab769ae3036", testedCore = "8817cc670aba4a7930d8765315ffa8b512088792")

    /** The shipped release pins with the example's Core pins, so a new tested release leaves release selection intact. */
    private val shipped get() = HglPins.CURRENT.copy(core = pins.core, testedCore = pins.testedCore)

    fun testCoreRevisionsNameThePinsAndNeverAttributeThemToTheConfiguredCompiler() {
        // Two builds of one release report the same version, so a version cannot say which hgl_core it bundles.
        val reported = "hgl 2026.12.3 (hgraph 0.9.35)"
        val revisions = HglCompilerVersion.parse("/opt/hgl", reported).coreRevisions(pins)
        assertEquals("Core: the plugin pins hgl_core 2f1df0a; the tested compiler (hgl 2026.12.3, build 480102a) bundles " +
            "hgl_core 8817cc6. hgl 2026.12.3 (hgraph 0.9.35) does not report the hgl_core it bundles.", revisions)
        // The compiler that reports the shipped tested release is not claimed to bundle the tested build's hgl_core.
        assertNull(HglCompilerVersion.parse("/opt/hgl", "hgl ${HglCompatibility.tested}").mismatch(shipped))
        assertFalse(revisions, "/opt/hgl bundles" in revisions || "hgl 2026.12.3 (hgraph 0.9.35) bundles" in revisions)
        val newer = HglCompilerVersion.parse("/opt/hgl", "hgl 2099.1.1 (hgraph 9.9.9)").mismatch(pins)!!
        assertTrue(newer, "does not report the hgl_core it bundles" in newer && "tested compiler (hgl 2026.12.3, build 480102a)" in newer)
    }

    fun testCoreSkewIsAboutTheTestedBuildAndIndependentOfTheRelease() {
        for (reported in listOf("hgl 2026.12.3 (hgraph 0.9.35)", "hgl 2026.12.9", "hgl 2026.11.1", "unreadable")) {
            val skew = HglCompilerVersion.parse("/opt/hgl", reported).coreSkew(pins)!!
            assertTrue(skew, skew.startsWith("Core skew: the plugin pins hgl_core 2f1df0a, but the tested compiler (hgl 2026.12.3, " +
                "build 480102a) bundles hgl_core 8817cc6."))
            assertTrue(skew, "does not report" in skew && "If this is the tested build" in skew)
        }
        // Release selection uses the shipped tested release; only the Core pins vary.
        val aligned = shipped.copy(testedCore = shipped.core)
        val tested = HglCompilerVersion.parse("/opt/hgl", "hgl ${HglCompatibility.tested}")
        assertNull(tested.coreSkew(aligned))
        assertNull(tested.compatibilityNote(aligned))
        // The tested release's note is the skew; a release mismatch carries the revisions instead, once, and no skew note.
        assertEquals(tested.coreSkew(shipped), tested.compatibilityNote(shipped))
        for (reported in listOf("hgl 2026.11.1", "hgl 2099.1.1")) {
            val other = HglCompilerVersion.parse("/opt/hgl", reported)
            assertEquals(other.mismatch(shipped), other.compatibilityNote(shipped))
            assertEquals(1, Regex("Core:").findAll(other.compatibilityNote(shipped)!!).count())
            assertFalse(other.compatibilityNote(shipped)!!, "Core skew" in other.compatibilityNote(shipped)!!)
        }
    }

    fun testShippedPinsAreKnown() {
        assertTrue(HglCompatibility.testedCommit, Regex("[0-9a-f]{40}").matches(HglCompatibility.testedCommit))
    }

    fun testVersionParsing() {
        val reported = HglCompilerVersion.parse("/bin/hgl", "hgl 2026.12.5 (hgraph 0.9.36)\n")
        assertEquals(HglRelease(listOf(2026, 12, 5)), reported.release)
        assertEquals("0.9.36", reported.hgraph)
        assertEquals("hgl 0.2.13", HglCompilerVersion.parse("/bin/hgl", "hgl 0.2.13").described)
        assertNull(HglCompilerVersion.parse("/bin/hgl", "hgl ${HglCompatibility.tested}").mismatch())
        assertTrue(HglRelease.parse("0.2.13")!! < HglRelease.parse("2026.12.2")!!)
        assertTrue(HglRelease.parse("2026.12.10")!! > HglRelease.parse("2026.12.9")!!)
        assertNull(HglRelease.parse("20261218193000.1"))
        assertNull(HglCompilerVersion.parse("/bin/hgl", "hgl 20261218193000.1").release)
        assertTrue(HglCompilerVersion.parse("/bin/hgl", "something else").mismatch()!!.contains("did not report its version"))
    }
}
