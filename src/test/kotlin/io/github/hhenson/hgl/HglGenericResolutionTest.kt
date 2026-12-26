package io.github.hhenson.hgl

import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.psi.util.PsiTreeUtil
import io.github.hhenson.hgl.parser.HglGenericRefresh
import io.github.hhenson.hgl.psi.*

class HglGenericResolutionTest : HglEditorFixture() {
    private val pair = "let a = f<1\nin[2]>(y)"
    private val generic = "const fn f<const on: bool>(v: i64) -> bool => on"

    private fun source(header: String, body: String = pair, parameters: String = "y: i64, in: list<i64>") =
        "$header\nfn probe($parameters) -> bool {\n$body\nreturn true\n}"

    private fun body(text: String): HglBlock {
        val file = myFixture.configureByText("caller.hgl", text)
        // The comment-break cases use a documentation comment as a line break (layoutErrors).
        assertEmpty(layoutErrors(file).map { it.errorDescription })
        return PsiTreeUtil.findChildrenOfType(file, HglFunctionDecl::class.java).single { it.name == "probe" }.block!!
    }

    private fun assertCall(block: HglBlock, name: String = "f", gap: String = "\n") {
        val local = block.children.filterIsInstance<HglLocalDecl>().single()
        assertMembershipCall(local, name, gap)
        assertEmpty(block.children.filterIsInstance<HglExpressionStmt>())
    }

    private fun assertMembershipCall(local: HglLocalDecl, name: String, gap: String) {
        val call = local.expr as HglAppliedConstructorExpr
        assertEquals("$name<1${gap}in[2]>(y)", call.text)
        val arg = call.genericArguments!!.genericArgumentList.single()
        val membership = PsiTreeUtil.findChildOfType(arg, HglComparisonExpr::class.java)!!
        assertEquals("1${gap}in[2]", membership.text)
    }

    private fun assertComparisons(block: HglBlock, name: String = "f") {
        val local = block.children.filterIsInstance<HglLocalDecl>().single()
        assertEquals("$name<1", PsiTreeUtil.findChildOfType(local, HglComparisonExpr::class.java)?.text)
        val second = block.children.filterIsInstance<HglExpressionStmt>().single().expr as HglComparisonExpr
        assertEquals("in[2]>(y)", second.text)
        assertEquals("in[2]", PsiTreeUtil.findChildOfType(second, HglIndexExpr::class.java)?.text)
    }

    fun testIdenticalTextFollowsSelectiveImportAndValueShadow() {
        myFixture.addFileToProject("functions.hgl", "module lib.functions\nexport $generic")
        myFixture.addFileToProject("numbers.hgl", "module lib.numbers\nexport const f: i64 = 3")
        val imported = "module caller\nuse lib.functions::{f}"
        assertCall(body(source(imported)))
        assertComparisons(body(source("module caller\nuse lib.numbers::{f}")))
        assertComparisons(body(source(imported, parameters = "f: i64, y: i64, in: list<i64>")))
    }

    fun testCommentBreakFollowsTheImportedBinding() {
        myFixture.addFileToProject("functions.hgl", "module functions\nexport $generic")
        myFixture.addFileToProject("numbers.hgl", "module numbers\nexport const f: i64 = 3")
        for (gap in listOf(" /*\n*/ ", " /**\n*/ ")) {
            val statements = pair.replace("\n", gap)
            assertComparisons(body(source("module caller\nuse numbers::{f}", statements)))
            assertCall(body(source("module caller\nuse functions::{f}", statements)), gap = gap)
        }
    }

    fun testQualifiedGenericCallContinuesAcrossItsNameSeparator() {
        myFixture.addFileToProject("lib.hgl", "module lib\nexport $generic")
        val header = "module caller\nuse lib as api"
        for (gap in listOf(" /*\n*/ ", " /**\n*/ ", "\n")) {
            for (name in listOf("api::${gap}f", "api${gap}::f")) {
                val text = "$name<true>(3)"
                val local = body(source(header, "let a = $text")).children.filterIsInstance<HglLocalDecl>().single()
                val call = local.expr as HglAppliedConstructorExpr
                assertEquals(text, call.text)
                assertEquals(listOf("api", "f"), call.qualifiedName!!.identList.map { it.text })
                assertEquals("true", call.genericArguments!!.genericArgumentList.single().text)

                // The same continued name must still resolve when the following angle list is ambiguous.
                assertCall(body(source(header, pair.replace("f<", "$name<"))), name)
            }
        }
        for (name in listOf("api:: /*\n*/ /*\n*/ f", "api\n\n::f")) {
            val file = myFixture.configureByText("caller.hgl", source(header, "let a = $name<true>(3)"))
            assertNotEmpty(PsiTreeUtil.findChildrenOfType(file, PsiErrorElement::class.java))
            assertFalse(PsiTreeUtil.findChildrenOfType(file, HglAppliedConstructorExpr::class.java)
                .any { it.qualifiedName?.identList?.size == 2 })
        }
    }

    fun testQualifiedTypeContinuesAcrossBlankLinesInsideAngleLists() {
        myFixture.addFileToProject("lib.hgl", "module lib\nexport struct Imported {}")
        val header = "module caller\nuse lib as api\nconst fn probe() -> "
        for (name in listOf("api:: /*\n*/ /*\n*/ Imported", "api\n\n::Imported")) {
            for (result in listOf("list<$name>", "dict<i64, tuple<$name>>", "Box<$name>")) {
                val file = myFixture.configureByText("caller.hgl", "$header$result => []")
                assertEmpty(PsiTreeUtil.findChildrenOfType(file, PsiErrorElement::class.java)
                    .map { it.errorDescription })
                val signature = PsiTreeUtil.findChildOfType(file, HglFunctionSignature::class.java)!!
                assertEquals(result, signature.type!!.text)
                val qualified = PsiTreeUtil.findChildrenOfType(signature.type, HglNamedType::class.java)
                    .single { it.qualifiedName.text == name }
                assertEquals(listOf("api", "Imported"), qualified.qualifiedName.identList.map { it.text })
            }
            val file = myFixture.configureByText("caller.hgl", "$header$name => []")
            assertNotEmpty(PsiTreeUtil.findChildrenOfType(file, PsiErrorElement::class.java))
            assertFalse(PsiTreeUtil.findChildrenOfType(file, HglQualifiedName::class.java).any { it.text == name })
        }
    }

    fun testLocalShadowsAnImportAfterItsOwnInitializer() {
        myFixture.addFileToProject("lib.hgl", "module lib\nexport $generic")
        for ((binding, callee, importSuffix) in listOf(Triple("f", "f", "::{f}"), Triple("api", "api::f", " as api"))) {
            val later = pair.replace("f<", "$callee<")
            val initializer = later.replace("let a", "let $binding")
            val block = body(source("module caller\nuse lib$importSuffix", "$initializer\n$later"))
            val (declared, after) = block.children.filterIsInstance<HglLocalDecl>()
            assertEquals(binding, declared.name)
            assertMembershipCall(declared, callee, "\n")
            assertEquals("$callee<1", (after.expr as HglComparisonExpr).text)
            val next = block.children.filterIsInstance<HglExpressionStmt>().single().expr as HglComparisonExpr
            assertEquals("in[2]>(y)", next.text)
        }
    }

    fun testDefaultsSeeTheImportAndTheBodySeesItsParameters() {
        myFixture.addFileToProject("lib.hgl", "module lib\nexport $generic")
        for ((binding, callee, importSuffix) in listOf(Triple("f", "f", "::{f}"), Triple("api", "api::f", " as api"))) {
            val target = "$callee<1"
            for (params in listOf(
                "(y: i64, in: list<i64>, $binding: bool = $target)",
                "($binding: i64, y: i64, in: list<i64>, last: bool = $target)",
                "{$binding: bool = $target}(y: i64, in: list<i64>)",
                "{$binding: i64}(y: i64, in: list<i64>, last: bool = $target)",
            )) {
                val statements = pair.replace("f<", "$callee<")
                val block = body("module caller\nuse lib$importSuffix\nconst fn probe$params -> bool {\n$statements\nreturn true\n}")
                val function = block.parent as HglFunctionDecl
                val open = PsiTreeUtil.findChildrenOfType(function, HglUnclosedApplicationExpr::class.java).single()
                assertTrue(params, PsiTreeUtil.getParentOfType(open, HglParameter::class.java) != null ||
                    PsiTreeUtil.getParentOfType(open, HglConfigurationParameter::class.java) != null)
                assertEquals(params, target, open.text)
                assertComparisons(block, callee)
            }
        }
    }

    fun testModulePartsShareDeclarationsAndKeepTheirImportsPrivate() {
        myFixture.addFileToProject("part.hgl", "module caller part funcs\n$generic")
        myFixture.addFileToProject("lib.hgl", "module lib\nexport $generic")
        myFixture.addFileToProject("unrelated.hgl", "module elsewhere part imports\nuse lib::{f}")
        assertCall(body(source("module caller")))
        assertComparisons(body(source("module elsewhere")))
        assertComparisons(body(source("application caller")))
    }

    fun testModuleValueShadowsSelectiveImport() {
        myFixture.addFileToProject("lib.hgl", "module lib\nexport $generic")
        myFixture.addFileToProject("part.hgl", "module caller part numbers\nconst f: i64 = 1")
        assertComparisons(body(source("module caller\nuse lib::{f}")))
    }

    /**
     * A constant with a source-check error in its value or documentation still binds its name, so
     * it shadows a generic one from a later line, a sibling part or an import (HglSourceChecks).
     */
    fun testConstantsWithSourceCheckErrorsStillShadow() {
        myFixture.addFileToProject("lib.hgl", "module lib\nexport $generic")
        for ((i, constant) in listOf(
            "const f: i64 = 99999999999999999999",
            "const f: str = \"\\q\"",
            "const f: i64 = 9223372036854775808",
            "/** doc */ \\\nconst f: i64 = 1",
        ).withIndex()) {
            myFixture.addFileToProject("part$i.hgl", "module part$i part numbers\n$constant")
            assertComparisons(body(source("module part$i\nuse lib::{f}")))
            myFixture.addFileToProject("numbers$i.hgl", "module numbers$i\n${constant.replace("const", "export const")}")
            assertComparisons(body(source("module imports$i\nuse numbers$i::{f}")))
            val file = myFixture.configureByText("caller.hgl", source("module later$i\nuse lib::{f}") + "\n" + constant)
            assertFalse(constant, PsiTreeUtil.collectElementsOfType(file, PsiErrorElement::class.java).isEmpty())
            assertComparisons(PsiTreeUtil.findChildrenOfType(file, HglFunctionDecl::class.java).single { it.name == "probe" }.block!!)
        }
    }

    fun testQualifiedGenericAndMalformedApplication() {
        myFixture.addFileToProject("lib.hgl", "module lib part funcs\nexport $generic")
        val header = "module caller\nuse lib as api"
        val qualified = pair.replace("f<", "api::f<")
        assertCall(body(source(header, qualified)), "api::f")
        assertComparisons(body(source(header, qualified, "api: i64, y: i64, in: list<i64>")), "api::f")
        val incomplete = body(source(header, "let a = api::f<1"))
        val open = PsiTreeUtil.findChildOfType(incomplete, HglUnclosedApplicationExpr::class.java)!!
        assertEquals("api::f<1", open.text)
        assertEquals("1", open.genericArguments!!.genericArgumentList.single().text)
        assertEquals("return true", incomplete.children.filterIsInstance<HglReturnStmt>().single().text)
        assertEmpty(PsiTreeUtil.findChildrenOfType(incomplete, HglComparisonExpr::class.java))
    }

    /** Opens a physical caller and returns its current `probe` body across reparses. */
    private fun openCaller(caller: VirtualFile): () -> HglBlock {
        myFixture.configureFromExistingVirtualFile(caller)
        return { PsiTreeUtil.findChildOfType(PsiManager.getInstance(project).findFile(caller), HglBlock::class.java)!! }
    }

    private fun drainReparses() {
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    /** Change only the declaring file, then restore it. The caller must follow both edits. */
    private fun assertCallerFollows(
        declaring: PsiFile, original: String, replacement: String, checkCaller: (String) -> Unit,
    ) {
        val callerText = myFixture.editor.document.text
        val manager = PsiDocumentManager.getInstance(project)
        val doc = manager.getDocument(declaring)!!
        assertEquals(original, doc.text)
        checkCaller(original)
        for (declaration in listOf(replacement, original)) {
            WriteCommandAction.runWriteCommandAction(project) { doc.setText(declaration) }
            manager.commitDocument(doc)
            drainReparses()
            checkCaller(declaration)
            assertEquals(callerText, myFixture.editor.document.text)
        }
    }

    private fun assertGenericCallFollows(declaring: PsiFile, header: String, block: () -> HglBlock) {
        val original = "$header$generic"
        assertCallerFollows(declaring, original, "${header}const f: i64 = 1") {
            if (it == original) assertCall(block()) else assertComparisons(block())
        }
    }

    fun testChangingImportedDeclarationUpdatesAnOpenCaller() {
        val lib = myFixture.addFileToProject("lib.hgl", "module lib\nexport $generic")
        val caller = myFixture.addFileToProject("caller.hgl", source("module caller\nuse lib::{f}"))
        assertGenericCallFollows(lib, "module lib\nexport ", openCaller(caller.virtualFile))
    }

    fun testChangingImportedParameterKindReparsesAnOpenSlice() {
        val header = "module lib\nexport struct Size<N> { item: "
        val original = header + "list<i64, N> }"
        val lib = myFixture.addFileToProject("lib.hgl", original)
        val text = """
            module caller
            use lib::{Size}
            fn take<N>(s: Size<N>, xs: list<i64>, by: i64) { let result_row = xs[N::by] }
        """.trimIndent()
        val block = openCaller(myFixture.addFileToProject("caller.hgl", text).virtualFile)
        assertCallerFollows(lib, original, header + "N }") { declaration ->
            val slice = PsiTreeUtil.findChildOfType(block(), HglSliceTail::class.java)
            assertEquals(declaration, declaration == original, slice != null)
        }
    }

    fun testChangingASiblingPartUpdatesAnOpenCaller() {
        val header = "module caller part funcs\n"
        val part = myFixture.addFileToProject("part.hgl", "$header$generic")
        val caller = myFixture.addFileToProject("caller.hgl", source("module caller"))
        assertGenericCallFollows(part, header, openCaller(caller.virtualFile))
    }

    fun testCallerOpenedWithoutIndexesReparsesWhenTheyReturn() {
        myFixture.addFileToProject("lib.hgl", "module lib\nexport $generic")
        val text = source("module caller\nuse lib::{f}")
        val caller = myFixture.addFileToProject("caller.hgl", text).virtualFile
        drainReparses()
        // The platform reports a PSI change while leaving dumb mode, which would reparse the caller too.
        val refresh = project.service<HglGenericRefresh>()
        refresh.ignoreEdits = true
        try {
            lateinit var block: () -> HglBlock
            DumbModeTestUtils.runInDumbModeSynchronously(project) {
                block = openCaller(caller)
                assertComparisons(block())
            }
            drainReparses()
            assertCall(block())
        } finally {
            refresh.ignoreEdits = false
        }
        assertEquals(text, myFixture.editor.document.text)
    }

    fun testUnavailableDeclarationKeepsStatementBoundary() {
        assertComparisons(body(source("module caller\nuse missing::{f}")))
        myFixture.addFileToProject("hidden.hgl", "module hidden\n$generic")
        assertComparisons(body(source("module caller\nuse hidden::{f}")))
    }
}
