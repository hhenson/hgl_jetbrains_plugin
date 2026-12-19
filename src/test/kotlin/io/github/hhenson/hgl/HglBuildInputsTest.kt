package io.github.hhenson.hgl

import io.github.hhenson.hgl.project.HglBuild
import java.nio.file.Files
import java.nio.file.Path
import junit.framework.TestCase

/** Build compiles library sources, not the test trees below a source root (#256). */
class HglBuildInputsTest : TestCase() {
    private lateinit var base: Path

    override fun setUp() {
        super.setUp()
        base = Files.createTempDirectory("hgl-build-inputs")
        // The shape of hgl_core: library sources beside conformance trees of accepted and rejected cases.
        for (file in listOf(
            "hgl/core.hgl", "hgl/nested/more.hgl", "hgl/notes.txt",
            "tests/helper.hgl",
            "tests/conformance/language/rejected/anonymous_function_captures.hgl",
            "tests/conformance/language/accepted/sequence_reading.hgl",
            "docs/guide.hgl",
        )) {
            val path = base.resolve(file)
            Files.createDirectories(path.parent)
            Files.writeString(path, "module m\n")
        }
    }

    override fun tearDown() {
        try {
            base.toFile().deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    private fun inputs(sources: List<String>, tests: List<String>) =
        HglBuild(sourceRoots = sources, testRoots = tests).buildInputs(base)

    fun testASourceRootWithoutNestedTestRootsIsPassedAsWritten() {
        assertEquals(listOf("hgl", "tests"), inputs(listOf("hgl", "tests"), emptyList()).paths)
        // A library root beside the test roots is not touched either.
        val separate = inputs(listOf("hgl"), listOf("tests"))
        assertEquals(listOf("hgl"), separate.paths)
        assertEquals(emptyList<String>(), separate.leftOut)
    }

    fun testTheWholeRepositoryAsSourceRootLeavesOutItsTestRoot() {
        val result = inputs(listOf("."), listOf("tests"))
        assertEquals(listOf("docs", "hgl"), result.paths)
        assertEquals(listOf("tests"), result.leftOut)
    }

    fun testATestRootDeepInsideASourceRootNamesTheSiblingsAlongTheWay() {
        val result = inputs(listOf("tests"), listOf("tests/conformance/language/rejected"))
        assertEquals(listOf("tests/conformance/language/accepted", "tests/helper.hgl"), result.paths)
        assertEquals(listOf("tests/conformance/language/rejected"), result.leftOut)
    }

    fun testOnlyHglFilesAreNamedAndAnAbsoluteRootStaysAbsolute() {
        val library = base.resolve("hgl")
        Files.createDirectories(library.resolve("tests"))
        Files.writeString(library.resolve("tests/case.hgl"), "module t\n")
        val result = inputs(listOf(library.toString()), listOf("hgl/tests"))
        assertEquals(listOf("$library/core.hgl", "$library/nested"), result.paths)
        assertEquals(listOf("hgl/tests"), result.leftOut)
    }

    fun testASourceRootThatIsOrLiesInsideATestRootStays() {
        assertEquals(listOf("tests"), inputs(listOf("tests"), listOf("tests")).paths)
        assertEquals(listOf("tests/helper.hgl"), inputs(listOf("tests/helper.hgl"), listOf("tests")).paths)
        // The test root below ".", and a source root that names a case tree on purpose.
        val both = inputs(listOf(".", "tests/conformance"), listOf("tests"))
        assertEquals(listOf("docs", "hgl", "tests/conformance"), both.paths)
    }

    fun testEveryInputBelongsToATestRootLeavesNothingToBuild() {
        val only = base.resolve("only").apply { Files.createDirectories(resolve("tests")) }
        Files.writeString(only.resolve("tests/case.hgl"), "module only\n")
        val result = HglBuild(sourceRoots = listOf("only"), testRoots = listOf("only/tests")).buildInputs(base)
        assertEquals(emptyList<String>(), result.paths)
        assertEquals(listOf("only/tests"), result.leftOut)
    }
}
