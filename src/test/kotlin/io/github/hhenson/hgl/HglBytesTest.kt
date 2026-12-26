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

    private fun checkContiguity(prefix: String) {
        configure(prefix + "<caret>")
        if (myFixture.completeBasic() != null) {
            val lookup = myFixture.lookup ?: error("No completion in $prefix")
            lookup.currentItem = lookup.items.single { it.lookupString == "is_contiguous" }
            myFixture.finishLookup(Lookup.NORMAL_SELECT_CHAR)
        }
        assertEquals(prefix, "module sample\n${prefix}is_contiguous", myFixture.file.text)
        myFixture.checkHighlighting()
    }

    fun testContiguityCompletionFollowsTheReceiver() {
        core("native_scalar_operators")
        val prefix = "const fn check(data: bytes) -> bool => "
        for (receiver in listOf("data", "data[1:]", "contiguous(data)")) checkContiguity("$prefix$receiver.")
    }

    fun testContiguityReadsThroughAtomicAndResultButNeverAnOctet() {
        for (type in listOf("bytes", "result<bytes, error>", "atomic<bytes>")) {
            val prefix = "const fn check(data: $type) -> bool => data"
            checkContiguity("$prefix.")
            checkOctet(prefix)
        }
    }

    private fun checkOctet(prefix: String) {
        assertDoesntContain(complete("$prefix[0].<caret>"), "is_contiguous")
        myFixture.checkResult("module sample\n$prefix[0].")
    }

    fun testContiguityOfOperatorWithLocalImplementation() {
        val call = """
            operator repack(data: bytes) -> bytes
            impl const fn repack(data: bytes) -> bytes => data
            const fn check(data: bytes) -> bool => repack(data)
        """.trimIndent()
        checkContiguity("$call.")
        checkContiguity("$call[1:].")
        checkOctet(call)
    }

    fun testContiguityOfGenericAndCallbackResults() {
        val prefix = "const fn keep<T>(x: T, data: bytes) -> bytes => data\n" +
            "const fn check(data: bytes, f: const fn(bytes) -> bytes) -> bool => "
        for (call in listOf("keep(1, data)", "keep<i64>(1, data)", "f(data)")) checkContiguity("$prefix$call.")
    }

    fun testCommentAfterBytesDot() {
        checkContiguity("const fn check(data: bytes) -> bool => data./* storage */")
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

    fun testGroupedOrderIsAnEnumButATupleDoesNotSupplyItsElementType() {
        core("core_core", "core_number_bytes")
        fun encode(order: String) = "const fn encode() => convert<bytes>{size: 4, order: $order}(258)"
        assertContainsElements(complete(encode("(.<caret>)")), "big", "little")
        configure(encode("(.li<caret>ttle)"))
        assertEquals("little", (myFixture.elementAtCaret as HglEnumMember).name)
        assertDoesntContain(complete(encode("(.<caret>,)")), "big", "little")
        configure(encode("(.li<caret>ttle,)"))
        assertNull(myFixture.file.findReferenceAt(myFixture.caretOffset)?.resolve())
    }

    fun testValueGenericInvalidPolicy() {
        core("core_core", "core_number_bytes")
        fun encode(policy: String) = "const fn encode() => convert<bytes>{size: 4, order: .little, invalid: .$policy}(258)"
        assertContainsElements(complete(encode("<caret>")), "error", "fail")
        for (policy in listOf("error", "fail")) {
            configure(encode("<caret>$policy"))
            assertEquals(policy, (myFixture.elementAtCaret as HglEnumMember).name)
        }
    }

    fun testOptionEnumAgreesAcrossModuleParts() {
        myFixture.addFileToProject("other.hgl", """
            module sample part other
            impl const fn pick{order: First}(x: str) -> str => x
        """.trimIndent())
        val body = """
            enum First { shared, left }
            operator pick<T>(x: T) -> T
            impl const fn pick{order: First}(x: i64) -> i64 => x
            const fn read() => pick{order: .sh<caret>ared}(1)
        """.trimIndent()
        val file = configure(body)
        val label = file.findReferenceAt(file.text.indexOf("order: .")) as PsiPolyVariantReference
        assertEquals(setOf("sample.hgl", "other.hgl"), label.multiResolve(false).map { it.element!!.containingFile.name }.toSet())
        assertEquals("shared", (myFixture.elementAtCaret as HglEnumMember).name)
        assertContainsElements(complete(body.replace("sh<caret>ared", "<caret>")), "shared", "left")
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
