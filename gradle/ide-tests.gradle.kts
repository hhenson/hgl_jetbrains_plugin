// The two normal tasks never run a compiler suite, even on a builder with the SDK.
val integration = listOf("integrationTestCLion", "integrationTestRustRover")
val processTests = listOf(
    "HglCompilerRunTest", "HglCheckOnSaveTest", "HglDebugApplicationTest", "HglDebugTestSuiteTest",
    "HglCompilerProcessTest", // fake compiler, real processes
)
val once = listOf(
    "HglLexerTest", "HglParserTest", "HglCurrentSyntaxTest", "HglExamplesParsingTest",
    "HglSourceChecksTest", "HglFormatterTest", "ScopeFramesTest", "HglProcessWatchTest",
    "HglDebugPlanTest", "HglDapTranslatorTest", "HglHoverTest",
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
val nativeCache = layout.buildDirectory.dir("integration/native").get().asFile.absolutePath
tasks.withType<Test>().configureEach {
    val runsCompiler = name in integration
    if (runsCompiler) {
        mustRunAfter("test", "testRustRover")
        include(processTests.map { "**/$it.class" })
        // The compiler locks and builds the SDK runtime and PCH once per toolchain.
        // Project files, executables and debug sessions stay private to each test.
        environment("HGL_NATIVE_CACHE", nativeCache)
        environment("CMAKE_BUILD_PARALLEL_LEVEL", "2")
        outputs.upToDateWhen { false }
        doFirst {
            for (key in listOf("HGL_TEST_CLI", "HGL_HGRAPH_SDK", "HGL_HGRAPH_DEPS")) {
                require(!environment[key]?.toString().isNullOrBlank()) { "$name requires $key" }
            }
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
    // The v2 hub's combined gate (revision 800014) still asks only for verification
    // and the normal tasks. Preserve its process coverage until the recipe migrates.
    if (providers.environmentVariable("HGL_AI_BUILD_DIR").isPresent &&
        providers.environmentVariable("HGL_TEST_CLI").isPresent) {
        dependsOn("integrationTest")
    }
}
