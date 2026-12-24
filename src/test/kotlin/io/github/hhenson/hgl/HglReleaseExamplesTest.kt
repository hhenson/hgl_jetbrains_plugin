package io.github.hhenson.hgl

import com.intellij.lang.annotation.HighlightSeverity
import java.io.File

/**
 * The examples of the compiler's release notes, copied from its docs/releases (src/test/testData/releases).
 * That compiler accepts each file, so the editor marks nothing in it.
 */
class HglReleaseExamplesTest : HglEditorFixture() {
    fun testReleaseExamplesHaveNoErrors() {
        val releases = File("src/test/testData/releases").listFiles { file -> file.isDirectory }.orEmpty().sortedBy { it.name }
        assertFalse(releases.isEmpty())
        val failures = ArrayList<String>()
        for (release in releases) {
            val sources = release.listFiles { file -> file.extension == "hgl" }.orEmpty().sortedBy { it.name }
            assertFalse(release.path, sources.isEmpty())
            val files = sources.map { myFixture.addFileToProject("${release.name}/${it.name}", it.readText()) }
            for (file in files) {
                myFixture.configureFromExistingVirtualFile(file.virtualFile)
                val text = file.text
                myFixture.doHighlighting(HighlightSeverity.WARNING).mapTo(failures) {
                    "${release.name}/${file.name}: ${it.description} at `${text.substring(it.startOffset, it.endOffset)}`"
                }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
