package io.github.hhenson.hgl

import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.navigation.NavigationGutterIconRenderer
import com.intellij.icons.AllIcons
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.testFramework.PlatformTestUtil
import io.github.hhenson.hgl.reference.OperatorTargetRenderer
import java.nio.file.Path
import kotlin.io.path.readText

class HglOperatorGutterTest : HglEditorFixture() {
    private fun source(path: String, text: String) = myFixture.addFileToProject(path, text.trimIndent() + "\n")

    private fun markers(file: PsiFile): List<LineMarkerInfo<*>> {
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        myFixture.doHighlighting()
        return myFixture.findAllGutters()
            .filterIsInstance<LineMarkerInfo.LineMarkerGutterIconRenderer<*>>()
            .filter { it.icon == AllIcons.Gutter.ImplementedMethod || it.icon == AllIcons.Gutter.ImplementingMethod }
            .map { it.lineMarkerInfo }
    }

    private fun targets(marker: LineMarkerInfo<*>): List<PsiElement> =
        (marker.navigationHandler as NavigationGutterIconRenderer).targetElements

    fun testNamedTestsOwnTheirOperatorsAndCanExtendAVisibleOperator() {
        val file = source("tests.hgl", """
            module demo
            operator shared(x: i64) -> i64
            test first {
                operator local(x: i64) -> i64
                impl const fn local(x: i64) -> i64 => x
                impl const fn shared(x: i64) -> i64 => x
                assert local(2) == shared(2)
            }
            test second {
                operator local(x: str) -> str
                impl const fn local(x: str) -> str => x
                assert local("a") == "a"
            }
        """)
        val markers = markers(file)
        assertSize(6, markers)
        val first = file.text.indexOf("test first")
        val second = file.text.indexOf("test second")
        for (marker in markers) {
            val target = targets(marker).single()
            if (marker.element!!.text == "local") {
                assertEquals(marker.startOffset < second, target.textOffset < second)
            } else {
                assertEquals(marker.startOffset < first, target.textOffset >= first)
            }
        }
    }

    fun testClickingASingleTargetOpensTheDeclarationNameInBothDirections() {
        val api = source("lib/api.hgl", "module quotes\noperator bid() -> f64")
        val part = source("lib/feed.hgl", "module quotes part feed\nnative impl fn bid() -> f64")
        for ((from, to) in listOf(api to part, part to api)) {
            val marker = markers(from).single()
            (marker.navigationHandler as NavigationGutterIconRenderer).navigate(null, marker.element)
            PlatformTestUtil.waitWithEventsDispatching("gutter did not navigate to ${to.name}", {
                val editor = FileEditorManager.getInstance(project).selectedTextEditor ?: return@waitWithEventsDispatching false
                FileDocumentManager.getInstance().getFile(editor.document) == to.virtualFile &&
                    editor.caretModel.offset == to.text.indexOf("bid")
            }, 5)
        }
    }

    fun testOperatorAndCandidatesNavigateBothWaysAcrossPartsAndSelectiveImports() {
        val api = source("api.hgl", "module math.ops\nexport operator twice<T>(value: T) -> T")
        val local = source("local.hgl", """
            module math.ops part local
            impl const fn twice(value: i64) -> i64 => value + value
            native impl const fn twice(value: f64) -> f64
        """)
        val external = source("external.hgl", """
            module extensions
            use math.ops::{twice}
            impl fn twice(value: str) -> str => value + value
        """)
        val timers = source("timers.hgl", """
            module clocks.timers
            use math.ops::{twice}
            native impl const fn twice(value: duration) -> duration
        """)
        source("other.hgl", "module other\noperator twice(value: bool) -> bool\nnative impl fn twice(value: bool) -> bool")
        val sibling = source("sibling.hgl", "module extensions part more\nimpl fn twice(value: i64) -> i64 => value")
        val alias = source("alias.hgl", "module alias\nuse math.ops as ops\nimpl fn twice(value: i64) -> i64 => value")
        val plain = source("plain.hgl", "module plain\nfn twice(value: i64) -> i64 => value")

        val forward = markers(api).single()
        assertEquals("twice", forward.element!!.text)
        assertEquals(api.text.indexOf("twice"), forward.startOffset)
        assertEquals(AllIcons.Gutter.ImplementedMethod, forward.icon)
        assertEquals("Implemented by 4 candidates", forward.lineMarkerTooltip)
        val candidates = targets(forward)
        assertEquals(listOf("external.hgl", "local.hgl", "local.hgl", "timers.hgl"), candidates.map { it.containingFile.name }.sorted())
        assertEquals(setOf("impl const fn twice(value: i64) -> i64", "native impl const fn twice(value: f64) -> f64",
            "impl fn twice(value: str) -> str", "native impl const fn twice(value: duration) -> duration"),
            candidates.map(OperatorTargetRenderer::getElementText).toSet())

        for (part in listOf(local, external, timers)) {
            val reverse = markers(part)
            assertEquals(candidates.count { it.containingFile == part }, reverse.size)
            for (marker in reverse) {
                assertEquals(AllIcons.Gutter.ImplementingMethod, marker.icon)
                assertEquals("Implements twice", marker.lineMarkerTooltip)
                assertEquals(forward.element!!.parent.parent, targets(marker).single())
            }
        }
        for (file in listOf(sibling, alias, plain)) assertEmpty(markers(file))
    }

    fun testPrivateOperatorIsVisibleOnlyToItsOwnModuleParts() {
        val declaration = source("owner.hgl", "module owner\noperator size_of(x: i64) -> i64")
        val local = source("local.hgl", "module owner part extra\nimpl fn size_of(x: i64) -> i64 => x")
        val external = source("external.hgl", "module ext\nuse owner::{size_of}\nimpl fn size_of(x: str) -> i64 => 0")
        assertEquals(local, targets(markers(declaration).single()).single().containingFile)
        assertEmpty(markers(external))
    }

    fun testCorePreludeApplicationScopeAndTestHelpers() {
        val core = source("core.hgl", "module core\nexport operator add_<T>(lhs: T, rhs: T) -> T")
        val app = source("app.hgl", """
            application demo
            native impl const fn add_(lhs: i64, rhs: i64) -> i64
            operator local(value: str) -> str
            impl const fn local(value: str) -> str => value
            test {
                impl fn add_(lhs: i64, rhs: i64) -> i64 => lhs
            }
        """)
        val other = source("elsewhere.hgl", "module elsewhere\nimpl fn local(value: str) -> str => value")
        val shadow = source("shadow.hgl", "module shadow\nnative fn add_()\nimpl fn add_() {}")
        val alias = source("alias.hgl", "module alias\nuse elsewhere as add_\nimpl fn add_() {}")
        val fromCore = targets(markers(core).single()).single()
        assertEquals(app, fromCore.containingFile)
        assertTrue(fromCore.text.startsWith("native impl const fn add_"))
        val inApp = markers(app)
        assertEquals(3, inApp.size)
        assertEquals(core, targets(inApp.single { it.element!!.text == "add_" }).single().containingFile)
        for (marker in inApp.filter { it.element!!.text == "local" }) {
            assertEquals(app, targets(marker).single().containingFile)
        }
        assertEmpty(markers(other))
        assertEmpty(markers(shadow))
        assertEmpty(markers(alias))
    }

    fun testPinnedCoreAdditionOffersNativeForwardingAndIdentitySignatures() {
        val fixtures = Path.of("src/test/testData/parser/core")
        val core = source("core/core.hgl", fixtures.resolve("hgl_core_core.hgl").readText())
        val native = source("native/scalar_operators.hgl", fixtures.resolve("hgl_native_scalar_operators.hgl").readText())
        val add = markers(core).single { it.icon == AllIcons.Gutter.ImplementedMethod && it.element!!.text == "add_" }
        val choices = targets(add)
        val labels = choices.map(OperatorTargetRenderer::getElementText)
        assertContainsElements(labels, "native impl const fn add_(lhs: i64, rhs: f64) -> f64",
            "impl const fn add_(lhs: f64, rhs: i64) -> f64",
            "impl fn add_<L, R, O, const invalid: InvalidInputPolicy>(lhs: L, rhs: R) -> O requires L == R && L == O && !taken_by_parts(SumOfParts, L) -> L && same_operand(L) -> O && same_operand(R) -> O && sum_unless_null(O, O) -> O")
        val nativeChoices = choices.filter { it.containingFile == native }
        assertNotEmpty(nativeChoices)
        assertTrue(nativeChoices.all { OperatorTargetRenderer.getContainerText(it).endsWith("native/scalar_operators.hgl") })
        val reverse = markers(native).filter { it.element!!.text == "add_" }
        assertEquals(nativeChoices.size, reverse.size)
        assertTrue(reverse.all { targets(it).single() == add.element!!.parent.parent })
    }

    fun testCoreByteOrderingAndEnumConversionCandidates() {
        val fixtures = Path.of("src/test/testData/parser/core")
        val core = source("core/core.hgl", fixtures.resolve("hgl_core_core.hgl").readText())
        source("native/scalar_operators.hgl", fixtures.resolve("hgl_native_scalar_operators.hgl").readText())
        val operators = markers(core).associateBy { it.element!!.text }
        val candidates = targets(operators.getValue("compare_"))
        assertTrue(candidates.any { it.text.startsWith("native impl const fn compare_(lhs: bytes, rhs: bytes)") })
        val conversions = targets(operators.getValue("convert")).map(OperatorTargetRenderer::getElementText)
        assertContainsElements(conversions, "native impl const fn convert<E>(value: E) -> i64 requires E in enum",
            "native impl const fn convert<E>(value: E) -> str requires E in enum")
    }

    fun testCoreConversionLinksAllFourCollectionDeltaTextImplementations() {
        val fixtures = Path.of("src/test/testData/parser/core")
        val core = source("core/core.hgl", fixtures.resolve("hgl_core_core.hgl").readText())
        val text = source("core/delta_text.hgl", fixtures.resolve("hgl_core_delta_text.hgl").readText())
        val operator = markers(core).single { it.element!!.text == "convert" }
        val candidates = targets(operator).filter { it.containingFile == text }
        assertEquals(setOf("list<T>", "list<T, N>", "set<T>", "dict<K, V>", "tuple<...Ts>"), candidates.map {
            it.text.substringAfter("(value: delta<").substringBefore(">)")
        }.toSet())
        val implementations = markers(text).filter { it.element!!.text == "convert" }
        assertSize(5, implementations)
        assertTrue(implementations.all { targets(it).single() == operator.element!!.parent.parent })
    }

    fun testCoreConversionLinksCollectionTextToItsHglBodies() {
        val fixtures = Path.of("src/test/testData/parser/core")
        val core = source("core/core.hgl", fixtures.resolve("hgl_core_core.hgl").readText())
        val bodies = source("core/collection_text.hgl", fixtures.resolve("hgl_core_collection_text.hgl").readText())
        val native = source("native/scalar_operators.hgl", fixtures.resolve("hgl_native_scalar_operators.hgl").readText())
        val operator = markers(core).single { it.element!!.text == "convert" }
        val candidates = targets(operator)
        val expected = setOf("list<T>", "set<T>", "dict<K, V>", "tuple<>", "tuple<T>",
            "tuple<...Ts>", "T?", "error", "result<T, E>")
        fun inputType(candidate: PsiElement) = candidate.text.substringAfter("(value: ").substringBefore(") -> str")
        assertEquals(expected, candidates.filter { it.containingFile == bodies }.map(::inputType).toSet())
        assertFalse(candidates.any { it.containingFile == native && inputType(it) in expected })
        val implementations = markers(bodies).filter { it.element!!.text == "convert" }
        assertSize(9, implementations)
        assertTrue(implementations.all { targets(it).single() == operator.element!!.parent.parent })
    }

    fun testMapAndReduceGuttersFindFixedAndNativeCandidatesInCore() {
        val fixtures = Path.of("src/test/testData/parser/core")
        val fixed = source("core/mapping.hgl", fixtures.resolve("hgl_core_mapping.hgl").readText())
        val native = source("native/mapping.hgl", fixtures.resolve("hgl_native_mapping.hgl").readText())
        val operators = markers(fixed).filter { it.icon == AllIcons.Gutter.ImplementedMethod }
        for ((name, fixedCount, nativeCount) in listOf(Triple("map", 7, 8), Triple("reduce", 13, 4))) {
            val marker = operators.single { it.element!!.text == name }
            val candidates = targets(marker).groupingBy { it.containingFile }.eachCount()
            assertEquals(name, mapOf(fixed to fixedCount, native to nativeCount), candidates)
        }
    }

    fun testCoreCollectionOperatorsLinkLenHasAndRemoveCandidates() {
        val fixtures = Path.of("src/test/testData/parser/core")
        val core = source("core/core.hgl", fixtures.resolve("hgl_core_core.hgl").readText())
        val collections = source("native/collection_operations.hgl", fixtures.resolve("hgl_native_collection_operations.hgl").readText())
        source("native/capabilities.hgl", fixtures.resolve("hgl_native_capabilities.hgl").readText())

        val collectionOperators = markers(collections)
            .filter { it.icon == AllIcons.Gutter.ImplementedMethod }
            .associateBy { it.element!!.text }
        val lenLabels = targets(collectionOperators.getValue("len")).map(OperatorTargetRenderer::getElementText)
        assertSameElements(
            lenLabels,
            "native impl const fn len<T>(values: list<T>) -> i64",
            "native impl const fn len<T>(values: set<T>) -> i64",
            "native impl const fn len<K, V>(values: dict<K, V>) -> i64",
            "native impl const fn len(values: str) -> i64",
            "native impl const fn len(values: bytes) -> i64",
        )
        val removeLabels = targets(collectionOperators.getValue("remove")).map(OperatorTargetRenderer::getElementText)
        assertSameElements(
            removeLabels,
            "native impl const fn remove<K, V>(var values: dict<K, V>, key: K)",
            "native impl const fn remove<T>(var values: set<T>, key: T)",
        )
        val hasOperator = markers(core).single { it.icon == AllIcons.Gutter.ImplementedMethod && it.element!!.text == "has" }
        val hasLabels = targets(hasOperator).map(OperatorTargetRenderer::getElementText)
        assertSameElements(
            hasLabels,
            "native impl const fn has(store: GlobalState, const key: str) -> bool",
            "native impl const fn has<K, V>(store: dict<K, V>, key: K) -> bool",
            "native impl const fn has<T>(store: set<T>, key: T) -> bool",
        )
    }

    fun testRemovingAndRenamingAnImplementationRefreshesTheOperatorMarker() {
        val api = source("api.hgl", "module m\noperator a()\noperator b()")
        val candidate = source("part.hgl", "module m part more\nimpl fn a() {}")
        assertEquals("a", markers(api).single().element!!.text)
        val manager = PsiDocumentManager.getInstance(project)
        val document = manager.getDocument(candidate)!!
        fun replace(text: String) {
            WriteCommandAction.runWriteCommandAction(project) { document.setText("module m part more\n$text\n") }
            manager.commitDocument(document)
        }
        replace("impl fn b() {}")
        assertEquals("b", markers(api).single().element!!.text)
        replace("fn b() {}\n# impl fn b() {}")
        assertEmpty(markers(api))
        assertEmpty(markers(candidate))
    }

    fun testClientReadIdentityCandidatesLinkToCoreInBothDirections() {
        val fixtures = Path.of("src/test/testData/parser/core")
        val core = source("core/core.hgl", fixtures.resolve("hgl_core_core.hgl").readText())
        val client = source("client.hgl", """
            module client
            struct FlagBox { flag: bool }
            impl const fn getitem_(container: FlagBox, key: bool) -> bool => key
            impl const fn getattr_(value: FlagBox, const name: str) -> bool => value.flag
        """)
        val coreMarkers = markers(core)
            .filter { it.icon == AllIcons.Gutter.ImplementedMethod }
            .associateBy { it.element!!.text }
        val clientMarkers = markers(client)
            .filter { it.icon == AllIcons.Gutter.ImplementingMethod }
            .associateBy { it.element!!.text }
        for (name in listOf("getitem_", "getattr_")) {
            val forward = coreMarkers.getValue(name)
            val candidate = targets(forward).single()
            assertEquals(client, candidate.containingFile)
            val reverse = clientMarkers.getValue(name)
            assertEquals("Implements $name", reverse.lineMarkerTooltip)
            assertEquals(forward.element!!.parent.parent, targets(reverse).single())
        }
    }

    fun testCoreComparisonDefaultsListHglCandidatesWithRequires() {
        val fixtures = Path.of("src/test/testData/parser/core")
        val core = source("core/core.hgl", fixtures.resolve("hgl_core_core.hgl").readText())
        val native = source("native/scalar_operators.hgl", fixtures.resolve("hgl_native_scalar_operators.hgl").readText())
        val operators = markers(core)
            .filter { it.icon == AllIcons.Gutter.ImplementedMethod }
            .associateBy { it.element!!.text }
        for (name in listOf("eq_", "lt_", "le_", "gt_", "ge_")) {
            val candidates = targets(operators.getValue(name))
            val labels = candidates.map(OperatorTargetRenderer::getElementText)
            assertContainsElements(
                labels,
                "impl const fn $name<T>(lhs: T, rhs: T) -> bool requires compare_(T, T) -> CmpResult",
                "impl const fn $name<L, R>(lhs: L, rhs: R) -> bool requires L != R && compare_(L, R) -> CmpResult",
            )
            if (name != "eq_") {
                assertFalse("unexpected native candidate for $name", candidates.any { it.containingFile == native })
            } else {
                assertContainsElements(labels, "native impl const fn eq_<T>(lhs: T, rhs: T) -> bool requires !compare_(T, T)")
            }
        }
        val neCandidates = targets(operators.getValue("ne_"))
        val neLabels = neCandidates.map(OperatorTargetRenderer::getElementText)
        assertContainsElements(
            neLabels,
            "impl const fn ne_<T>(lhs: T, rhs: T) -> bool requires eq_(T, T) -> bool",
            "impl const fn ne_<L, R>(lhs: L, rhs: R) -> bool requires L != R && eq_(L, R) -> bool",
        )
        assertFalse(neCandidates.any { it.containingFile == native })
    }

    fun testCompoundIdentityCandidateLinksBothWaysAndShowsVarInChooser() {
        val file = source("meters.hgl", """
            module meters
            enum Mode { fast, exact }
            struct Meter { value: i64 }
            operator iadd_<L, R>(var lhs: L, rhs: R)
            impl const fn iadd_(var lhs: Meter, rhs: Meter, mode: Mode) {
                lhs.value += rhs.value
            }
        """)
        val all = markers(file)
        val forward = all.single { it.icon == AllIcons.Gutter.ImplementedMethod }
        val reverse = all.single { it.icon == AllIcons.Gutter.ImplementingMethod }
        val candidate = targets(forward).single()
        val operator = targets(reverse).single()
        assertEquals("impl const fn iadd_(var lhs: Meter, rhs: Meter, mode: Mode)", OperatorTargetRenderer.getElementText(candidate))
        assertEquals("operator iadd_<L, R>(var lhs: L, rhs: R)", OperatorTargetRenderer.getElementText(operator))
        assertEquals(operator, forward.element!!.parent.parent)
        assertEquals(candidate, reverse.element!!.parent.parent)
    }
}
