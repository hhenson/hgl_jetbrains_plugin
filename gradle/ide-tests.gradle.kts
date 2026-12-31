import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.process.ExecOperations
import javax.inject.Inject

abstract class HglIntegrationRuntime : BuildService<HglIntegrationRuntime.Parameters> {
    interface Parameters : BuildServiceParameters {
        val compiler: Property<String>
        val environment: MapProperty<String, String>
        val sources: DirectoryProperty
        val output: DirectoryProperty
    }

    @get:Inject
    abstract val execOperations: ExecOperations

    // Run and Debug use different native cache keys. Both IDEs wait for the same pair,
    // even when the two test tasks start together.
    private val prepared by lazy {
        runCatching {
            buildStarter(debug = false)
            buildStarter(debug = true)
        }
    }

    private fun buildStarter(debug: Boolean) {
        val output = parameters.output.get().dir(if (debug) "debug" else "release")
        execOperations.exec {
            environment(parameters.environment.get())
            commandLine(parameters.compiler.get(), "build", "--target", "hgraph")
            if (debug) args("--debug")
            args("--out", output.asFile, "--", parameters.sources.get().asFile)
        }
    }

    fun prepare() {
        prepared.getOrThrow()
    }
}

// The two normal tasks never run a compiler suite, even on a builder with the SDK.
val integration = listOf("integrationTestCLion", "integrationTestRustRover")
val processTests = listOf(
    "HglLldbTest",
    "HglCompilerRunTest", "HglCheckOnSaveTest", "HglDebugApplicationTest", "HglDebugTestSuiteTest",
    "HglCompilerProcessTest", // fake compiler, real processes
)
val once = listOf(
    "HglLexerTest", "HglParserTest", "HglCurrentSyntaxTest", "HglExamplesParsingTest",
    "HglGroupedLayoutTest", "HglSourceChecksTest", "HglFormatterTest", "ScopeFramesTest",
    "HglProcessWatchTest", "HglDebugPlanTest", "HglDapTranslatorTest", "HglHoverTest",
    "HglTestTiersTest",
)
// Product-independent checks in classes that also exercise editor or platform APIs.
val onceMethods = listOf(
    "HglBuildSettingsTest.testExistingBuildFileKeepsInlineTestsAndRejectsMalformedTestRoots",
    "HglCompilerFeedbackTest.testWindowsLookupAddsExecutableExtensions",
    "HglCompilerFeedbackTest.testOlderNewerAndUnknownVersionsNameThePartsAndCore",
    "HglCompilerFeedbackTest.testCoreRevisionsNameThePinsAndNeverAttributeThemToTheConfiguredCompiler",
    "HglCompilerFeedbackTest.testCoreSkewIsAboutTheTestedBuildAndIndependentOfTheRelease",
    "HglCompilerFeedbackTest.testShippedPinsAreKnown",
    "HglCompilerFeedbackTest.testVersionParsing",
    "HglConsoleLinksTest.testPathRunsToTheLastTwoNumbers",
    "HglDiagnosticReportTest.testUnsupportedVersionIsRejected",
    "HglDocModelTest.testOperatorKeepsItsOwnDocumentationAndAllCandidateOrigins",
    "HglDocModelTest.testSourceAndExportLabelExecutableDocumentationExamples",
    "HglDocModelTest.testOptionsRulesAndStatusAreRecognized",
    "HglDocModelTest.testLiteralSectionHeadingInsideFenceStaysInProse",
    "HglEditorFixtureTest.testNoLightPlatformTestExtendsThePlatformBaseDirectly",
    "HglExpectErrorTest.testTokenIsColouredAsAnnotationAndOtherCommentsAsComments",
    "HglExpectErrorTest.testCatalogueCoversTheCategoriesInUse",
    "HglExpectErrorTest.testCatalogueIsThePinnedSpecCatalog",
    "HglExpectErrorTest.testEveryAnnotationOfThePinnedExamplesIsACatalogueRowAndOneToken",
)

// These checks read source text directly. A source edit can leave the bytecode unchanged.
tasks.named<Test>("test") {
    // HglTestTiersTest checks the same values that select the tests below.
    systemProperty("hglProcessTests", processTests.joinToString(","))
    systemProperty("hglOnceTests", once.joinToString(","))
    systemProperty("hglOnceMethods", onceMethods.joinToString(","))
    // Set at execution: the paths are absolute, and the classes are an input already.
    doFirst {
        val test = this as Test
        test.systemProperty("hglTestClasses", test.testClassesDirs.asPath)
    }
    val parser = "src/main/java/io/github/hhenson/hgl/parser"
    inputs.files("$parser/HglSourceChecks.java", "$parser/HglParserUtil.java")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(fileTree("src/test") { include("**/*.kt", "**/*.java") })
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

// Budget for the Gradle JVM and two IDEs, including native builds in integration.
// Only opt into concurrent IDEs with a known step budget. One worker still works.
val budget = providers.gradleProperty("hglTestMemoryGiB").map { it.toInt() }.getOrElse(0)
if (budget < 28) {
    tasks.named("testRustRover") { mustRunAfter("test") }
    tasks.named("integrationTestRustRover") { mustRunAfter("integrationTestCLion") }
}
val nativeEnvironment = mapOf(
    "HGL_NATIVE_CACHE" to layout.buildDirectory.dir("integration/native").get().asFile.absolutePath,
    "CMAKE_BUILD_PARALLEL_LEVEL" to "2",
)
val integrationRuntime = gradle.sharedServices.registerIfAbsent("hglIntegrationRuntime", HglIntegrationRuntime::class) {
    parameters.compiler.set(providers.environmentVariable("HGL_TEST_CLI"))
    parameters.environment.set(nativeEnvironment)
    parameters.sources.set(layout.projectDirectory.dir("src/main/resources/projectTemplates/hello/src"))
    parameters.output.set(layout.buildDirectory.dir("integration/starter"))
}
tasks.withType<Test>().configureEach {
    val runsCompiler = name in integration
    if (runsCompiler) {
        mustRunAfter("test", "testRustRover")
        include(processTests.map { "**/$it.class" })
        environment(nativeEnvironment)
        val runtime = integrationRuntime
        usesService(runtime)
        outputs.upToDateWhen { false }
        doFirst {
            for (key in listOf("HGL_TEST_CLI", "HGL_HGRAPH_SDK", "HGL_HGRAPH_DEPS")) {
                require(!environment[key]?.toString().isNullOrBlank()) { "$name requires $key" }
            }
            runtime.get().prepare()
        }
    } else {
        exclude(processTests.map { "**/$it.class" })
        if (name == "testRustRover") {
            exclude(once.map { "**/$it.class" })
            onceMethods.forEach { filter.excludeTestsMatching(it) }
        }
    }
    timeout = java.time.Duration.ofMinutes(if (runsCompiler) 30 else 15)
}

tasks.register("integrationTest") {
    group = "verification"
    description = "Run the compiler and process tests in both IDEs."
    dependsOn(integration)
}

tasks.named("verifyPlugin") {
    mustRunAfter("test", "testRustRover", *integration.toTypedArray())
}
