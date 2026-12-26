package io.github.hhenson.hgl

import com.intellij.codeInsight.lookup.Lookup
import com.intellij.psi.PsiPolyVariantReference
import io.github.hhenson.hgl.psi.HglConfigurationParameter
import io.github.hhenson.hgl.psi.HglEnumMember
import io.github.hhenson.hgl.psi.HglNativeProperty
import java.io.File

class HglBytesTest : HglEditorFixture() {
    private fun core(vararg parts: String) {
        for (part in parts) {
            myFixture.addFileToProject("$part.hgl", File("src/test/testData/parser/core/hgl_$part.hgl").readText())
        }
    }

    private fun configure(body: String) = myFixture.configureByText("sample.hgl", "module sample\n$body")

    private fun complete(body: String): List<String> {
        configure(body)
        myFixture.completeBasic()
        return myFixture.lookupElementStrings.orEmpty()
    }

    fun testInjectedPoolUsesCoreEvenWithLocalType() {
        core("native_capabilities")
        val prefix = "struct BufferPool { local: i64 }\nfn busy() -> bool {\n inject buffer_pool\n when { return buffer_pool."
        val names = complete(prefix + "<caret> }\n}")
        assertContainsElements(names, "used_bytes", "kept_bytes")
        assertDoesntContain(names, "local")
        configure(prefix + "used_<caret>bytes > 0 }\n}")
        val property = myFixture.elementAtCaret as HglNativeProperty
        assertEquals("used_bytes", property.name)
        assertEquals("native_capabilities.hgl", property.containingFile.name)
    }

    fun testContiguityCompletionFollowsTheReceiver() {
        core("native_scalar_operators")
        val prefix = "const fn check(data: bytes) -> bool => "
        for (receiver in listOf("data", "data[1:]", "contiguous(data)")) {
            configure(prefix + "$receiver.<caret>")
            if (myFixture.completeBasic() != null) {
                val lookup = myFixture.lookup ?: error("No completion on $receiver")
                lookup.currentItem = lookup.items.single { it.lookupString == "is_contiguous" }
                myFixture.finishLookup(Lookup.NORMAL_SELECT_CHAR)
            }
            assertEquals(receiver, "module sample\n$prefix$receiver.is_contiguous", myFixture.file.text)
            myFixture.checkHighlighting()
        }
        assertDoesntContain(complete(prefix + "data[0].<caret>"), "is_contiguous")
        myFixture.checkResult("module sample\n${prefix}data[0].")
    }

    fun testCorePreludeAndByteOrder() {
        core("core_core", "native_capabilities", "native_scalar_operators")
        val names = complete("fn read() => <caret>")
        assertContainsElements(names, "contiguous", "BufferPool", "make_buffer_pool", "ByteOrder")
        val file = configure("""
            const POOL: BufferPool = make_buffer_pool()
            const fn flat(data: bytes) -> bytes => contiguous(data)
            const ORDER: ByteOrder = ByteOrder.big
        """.trimIndent())
        for ((name, owner) in mapOf("BufferPool" to "native_capabilities", "make_buffer_pool" to "native_capabilities",
            "contiguous" to "native_scalar_operators", "ByteOrder" to "core_core")) {
            assertEquals(name, "$owner.hgl", file.findReferenceAt(file.text.indexOf(name))?.resolve()?.containingFile?.name)
        }
        assertContainsElements(complete("const ORDER: ByteOrder = ByteOrder.<caret>"), "big", "little")
        configure("const ORDER: ByteOrder = ByteOrder.b<caret>ig")
        assertEquals("big", (myFixture.elementAtCaret as HglEnumMember).name)
    }

    fun testConvertOptionsAndImpliedByteOrder() {
        core("core_core", "core_number_bytes")
        val prefix = "const fn encode() => convert<bytes>"
        val options = listOf("size", "order", "signed")
        val names = complete(prefix + "{<caret>}(258)")
        for (name in options) assertEquals(name, 1, names.count { it == name })
        assertDoesntContain(complete(prefix + "(258, <caret>)"), *options.toTypedArray())
        assertContainsElements(complete(prefix + "{size: 4, order: .<caret>}(258)"), "big", "little")
        val file = configure(prefix + "{size: 4, order: .li<caret>ttle, signed: true}(258)")
        myFixture.checkHighlighting()
        assertEquals("little", (myFixture.elementAtCaret as HglEnumMember).name)
        for (name in options) {
            val label = file.findReferenceAt(file.text.indexOf("$name:")) as PsiPolyVariantReference
            val targets = label.multiResolve(false).map { it.element as HglConfigurationParameter }
            assertNotEmpty(targets)
            assertTrue(targets.all { it.name == name && it.containingFile.name == "core_number_bytes.hgl" })
        }
    }

    fun testConflictingOptionTypesDoNotSelectAnEnum() {
        val body = """
            enum First { shared, left }
            enum Second { shared, right }
            operator pick<T>(x: T) -> T
            impl const fn pick{order: First}(x: i64) -> i64 => x
            impl const fn pick{order: Second}(x: str) -> str => x
            const fn read() => pick{order: .sh<caret>ared}(1)
        """.trimIndent()
        configure(body)
        assertNull(myFixture.file.findReferenceAt(myFixture.caretOffset)?.resolve())
        assertDoesntContain(complete(body.replace("sh<caret>ared", "<caret>")), "left", "right", "shared")
    }

    fun testPinnedExamplesHighlightCleanly() {
        core("core_core", "native_capabilities", "native_scalar_operators", "core_number_bytes")
        val headers = setOf("module examples.bytes_in_blocks", "module examples.pools", "application examples.pools.live")
        val examples = File("src/test/testData/parser/spec").listFiles()!!.filter { it.extension == "hgl" }
            .map { it.readText() }.filter { it.substringBefore('\n') in headers }
        assertEquals(headers, examples.map { it.substringBefore('\n') }.toSet())
        val files = examples.map { myFixture.addFileToProject(it.substringBefore('\n').substringAfter(' ') + ".hgl", it) }
        for (file in files) {
            myFixture.configureFromExistingVirtualFile(file.virtualFile)
            myFixture.checkHighlighting()
        }
    }
}
