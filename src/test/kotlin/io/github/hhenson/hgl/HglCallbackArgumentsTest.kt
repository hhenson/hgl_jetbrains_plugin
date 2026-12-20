package io.github.hhenson.hgl

import com.intellij.codeInsight.TargetElementUtil
import com.intellij.codeInsight.lookup.Lookup
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.project.impl.ProjectImpl
import com.intellij.psi.util.parentOfType
import com.intellij.testFramework.LightProjectDescriptor
import io.github.hhenson.hgl.documentation.HglDocumentation
import io.github.hhenson.hgl.documentation.HglDocumentationTargetProvider
import io.github.hhenson.hgl.psi.HglFunctionTypeParameter
import io.github.hhenson.hgl.psi.HglConfigurationParameter
import io.github.hhenson.hgl.psi.HglGenericParameter
import io.github.hhenson.hgl.psi.HglParameter

class HglCallbackArgumentsTest : HglEditorFixture() {
    // The proof test below gets a light project of its own, so no earlier test made its LookupManager.
    private val ownProject = LightProjectDescriptor()
    override fun getProjectDescriptor(): LightProjectDescriptor? =
        if (name == CLOSED_PROJECT_TEST) ownProject else super.getProjectDescriptor()

    override fun setUp() {
        super.setUp()
        // The light project is closed between tests and shared by the class. A LookupManager first
        // requested while it is closed fails to subscribe to the project's message bus, and the
        // platform keeps that failure: every later completion on the project rethrows it (#268).
        // Make it while the project is open, so the order of the tests does not matter.
        LookupManager.getInstance(project)
    }

    private fun configure(body: String) {
        myFixture.configureByText("callbacks.hgl", "module callbacks\n" + body.trimIndent())
    }

    private fun complete(body: String): List<String> {
        configure(body)
        myFixture.completeBasic()
        return myFixture.lookupElementStrings.orEmpty()
    }

    private fun navigationTarget(body: String): HglFunctionTypeParameter? {
        configure(body)
        val reference = TargetElementUtil.findReference(myFixture.editor, myFixture.caretOffset) ?: return null
        return TargetElementUtil.getInstance().getTargetCandidates(reference).singleOrNull() as? HglFunctionTypeParameter
    }

    fun testConstAndTemporalCallbackLabelsNavigateToTheirOwnSignatures() {
        val signature = "fn relay(outer: fn(count: i64) -> i64, inner: const fn(count: i64) -> i64) -> i64"
        val inner = navigationTarget("$signature => outer(count: inner(co<caret>unt: 4))")
        assertEquals("count", inner?.name)
        assertEquals("inner", inner?.parentOfType<HglParameter>()?.name)
        val outer = navigationTarget("$signature => outer(co<caret>unt: inner(count: 4))")
        assertEquals("count", outer?.name)
        assertEquals("outer", outer?.parentOfType<HglParameter>()?.name)
    }

    fun testUnnamedSlotsPreservePositionAndBoundLabelsAreOmitted() {
        val signature = "const fn relay(f: const fn(i64, count: i64, step: i64, end: i64) -> i64) -> i64"
        assertContainsElements(complete("$signature => f(1, <caret>)"), "count", "step", "end")
        val names = complete("$signature => f(1, 2, <caret>, end: 4)")
        assertContainsElements(names, "step")
        assertDoesntContain(names, "count", "end")
        val afterNamed = complete("$signature => f(1, end: 4, <caret>)")
        assertContainsElements(afterNamed, "count", "step")
        assertDoesntContain(afterNamed, "end")
    }

    fun testJoinConfiguresItsSeparatorOnlyInBraces() {
        val core = java.io.File("src/test/testData/parser/core/hgl_core_core.hgl")
        myFixture.addFileToProject("core.hgl", core.readText())
        val header = "const fn text() -> str => "
        configure(header + """join{sep<caret>}("a", "b")""")
        val variants = myFixture.completeBasic()
        if (variants != null) {
            val lookup = myFixture.lookup ?: error("expected join option")
            lookup.currentItem = lookup.items.single { it.lookupString == "separator" }
            myFixture.finishLookup(Lookup.NORMAL_SELECT_CHAR)
        }
        myFixture.checkResult("module callbacks\n" + header + """join{separator: <caret>}("a", "b")""")
        configure(header + """join{sepa<caret>rator: "/"}("a", "b")""")
        val parameter = myFixture.elementAtCaret as HglConfigurationParameter
        assertEquals("separator", parameter.name)
        assertEquals("join", parameter.parentOfType<io.github.hhenson.hgl.psi.HglOperatorDecl>()?.name)
        assertDoesntContain(complete(header + """join("a", "b", <caret>)"""), "pieces", "separator")
        configure(header + """join("a", sepa<caret>rator: "/")""")
        assertNull(myFixture.file.findReferenceAt(myFixture.caretOffset)?.resolve())
    }

    fun testGraphFormatOptionsResolveWithPositionalAndNamedInputs() {
        for (name in listOf("hgl_native_formatting.hgl", "hgl_core_formatting.hgl")) {
            myFixture.addFileToProject(name, java.io.File("src/test/testData/parser/core/$name").readText())
        }
        val header = "fn quote(bid: f64, ask: f64) -> str => "
        val inputs = """("{*} / {*ask}", bid, ask: ask)"""
        val options = complete(header + "format{<caret>}" + inputs)
        assertContainsElements(options, "require_valid", "not_valid", "ticked", "sample", "trigger")
        for (name in listOf("require_valid", "not_valid", "ticked", "sample", "trigger")) {
            assertEquals(1, options.count { it == name })
        }
        assertDoesntContain(options, "args", "kwargs", "fmt_str")
        configure(header + """format{require_valid: false, tic<caret>ked: "!"}""" + inputs)
        val option = myFixture.elementAtCaret as HglConfigurationParameter
        assertEquals("hgl_core_formatting.hgl", option.containingFile.name)
        val html = HglDocumentation.html(option)!!
        assertTrue(html, html.contains("<h4>Options:</h4>") && html.contains("Prefix for a modified input"))
    }

    fun testFormatSampleResolvesToTheCandidateSelectedByTrigger() {
        myFixture.addFileToProject("hgl_native_formatting.hgl",
            java.io.File("src/test/testData/parser/core/hgl_native_formatting.hgl").readText())
        myFixture.addFileToProject("hgl_core_formatting.hgl",
            java.io.File("src/test/testData/parser/core/hgl_core_formatting.hgl").readText())
        val header = "fn sample(price: i64, beat: bool) -> str => "
        val inputs = """("at {}", price)"""
        val triggeredText = "second, the fourth and so on"
        val untriggeredText = "the tenth, the twentieth and so on"
        for ((options, triggered) in listOf(
            """trigger: beat, sam<caret>ple: 2""" to true,
            """sam<caret>ple: 2""" to false,
        )) {
            configure(header + "format{$options}" + inputs)
            val option = myFixture.elementAtCaret as HglConfigurationParameter
            val owner = option.parentOfType<io.github.hhenson.hgl.psi.HglFunctionDecl>()!!
            assertEquals(triggered, "trigger: signal" in owner.text)
            // The full Quick Documentation from the caret target is the selected candidate's own page.
            val target = HglDocumentationTargetProvider()
                .documentationTargets(myFixture.file, myFixture.caretOffset).single()
            val html = (target.computeDocumentation()
                as com.intellij.platform.backend.documentation.DocumentationData).html
            assertEquals(HglDocumentation.html(option), html)
            assertTrue(html, "<h4>Options:</h4>" in html)
            assertEquals(html, triggered, triggeredText in html)
            assertEquals(html, !triggered, untriggeredText in html)
            assertEquals(html, triggered, "is not counted" in html)
        }
    }

    fun testOmittedNullableOptionKeepsItsCandidate() {
        val header = """
            operator thin(x: i64) -> i64
            /**
            Keep every sample-th value, at most limit of them.

            Options:
                - `limit`: Most values kept. Omitted, it is null and nothing caps them.
                - `sample`: Keeps one value in every that many from the nullable candidate.
            */
            impl const fn thin{limit: i64?, sample: i64 = 1}(x: i64) -> i64 => x
            /**
            Keep values the gate admits.

            Options:
                - `gate`: Whether any value is kept.
                - `sample`: Keeps one value in every that many from the gated candidate.
            */
            impl const fn thin{gate: bool, sample: i64 = 1}(x: i64) -> i64 => x
            const fn example(x: i64) -> i64 =>
        """.trimIndent() + " "
        for ((options, owner, text) in listOf(
            Triple("""sam<caret>ple: 2""", "limit: i64?", "from the nullable candidate"),
            Triple("""limit: 3, sam<caret>ple: 2""", "limit: i64?", "from the nullable candidate"),
            Triple("""gate: true, sam<caret>ple: 2""", "gate: bool", "from the gated candidate"),
        )) {
            configure(header + "thin{$options}(x)")
            val reference = myFixture.file.findReferenceAt(myFixture.caretOffset) as com.intellij.psi.PsiPolyVariantReference
            val option = reference.multiResolve(false).map { it.element }.single() as HglConfigurationParameter
            assertEquals("sample", option.name)
            assertTrue(options, owner in option.parentOfType<io.github.hhenson.hgl.psi.HglFunctionDecl>()!!.text)
            assertSame(option, myFixture.elementAtCaret)
            val target = HglDocumentationTargetProvider()
                .documentationTargets(myFixture.file, myFixture.caretOffset).single()
            assertNotNull(target.computeDocumentation())
            val html = HglDocumentation.html(option)!!
            assertTrue(html, text in html)
        }
    }

    fun testCandidateTakesTheOperatorsDefaultWhereItsOptionAdmitsIt() {
        val header = """
            operator scaled{by: i64 = 2}(x: i64) -> i64
            impl const fn scaled{by: i64, sample: i64 = 1}(x: i64) -> i64 => x
            impl const fn scaled{by: i64 = 3, gate: bool, sample: i64 = 1}(x: i64) -> i64 => x
            operator capped{limit: i64? = (null)}(x: i64) -> i64
            impl const fn capped{limit: i64, sample: i64 = 1}(x: i64) -> i64 => x
            impl const fn capped{limit: i64?, sample: i64 = 1}(x: i64) -> i64 => x
            operator ticked{clock: signal = null}(x: i64) -> i64
            impl fn ticked{clock: signal, sample: i64 = 1}(x: i64) -> i64 => x
            const fn example(x: i64) -> i64 =>
        """.trimIndent() + " "
        for ((call, owner) in listOf(
            "scaled{sam<caret>ple: 2}(x)" to "scaled{by: i64,",
            "scaled{by: 3, sam<caret>ple: 2}(x)" to "scaled{by: i64,",
            "scaled{gate: true, sam<caret>ple: 2}(x)" to "scaled{by: i64 = 3, gate: bool,",
            "capped{sam<caret>ple: 2}(x)" to "capped{limit: i64?,",
            "capped{limit: 3, sam<caret>ple: 2}(x)" to null,
            "ticked{sam<caret>ple: 2}(x)" to "ticked{clock: signal,",
        )) {
            configure(header + call)
            val reference = myFixture.file.findReferenceAt(myFixture.caretOffset) as com.intellij.psi.PsiPolyVariantReference
            val owners = reference.multiResolve(false).map {
                it.element!!.parentOfType<io.github.hhenson.hgl.psi.HglFunctionDecl>()!!.text
            }
            if (owner == null) assertEquals(call, 2, owners.size)
            else assertTrue("$call: $owners", owners.size == 1 && owners.single().contains(owner))
        }
    }

    fun testBorrowedEndpointPacksResolveTheirPayloadsAndKeepOnlyFixedLabels() {
        val declaration = "native const fn count_ready<...As, ...Ks>(const label: str, args: ...endpoint<As>, kwargs: ...{endpoint<Ks>}) -> i64"
        for (name in listOf("As", "Ks")) {
            configure(declaration.replace("endpoint<$name>", "endpoint<<caret>$name>"))
            assertEquals(name, (myFixture.elementAtCaret as HglGenericParameter).name)
        }
        val call = declaration + "\nfn count(x: i64) -> i64 { when valid([]) { return count_ready("
        val end = ") } }"
        val labels = complete(call + "<caret>, reading: x" + end)
        assertContainsElements(labels, "label")
        assertDoesntContain(labels, "args", "kwargs")
        configure(call + "la<caret>bel: \"quote\", reading: x" + end)
        assertEquals("label", (myFixture.elementAtCaret as HglParameter).name)
        configure(call + "\"quote\", kwa<caret>rgs: x" + end)
        val docs = HglDocumentationTargetProvider()
        assertEmpty(docs.documentationTargets(myFixture.file, myFixture.caretOffset))
    }

    fun testConfiguredCallLabelsUseThePublicSignatureAndOmitBoundInputs() {
        myFixture.addFileToProject("lib.hgl", """
            module lib
            export operator pick<T, const key: str = "id">{limit: i64 = 1, strict: bool = true}(value: T) -> T
        """.trimIndent())
        val header = "use lib as l\nfn example() -> i64 => "
        val names = complete(header + "l::pick<i64>{strict: true, <caret>}(1)")
        assertContainsElements(names, "limit", "key")
        assertDoesntContain(names, "strict", "value", "T")
        configure(header + """l::pick{ke<caret>y: "code"}(1)""")
        assertEquals("key", (myFixture.elementAtCaret as HglGenericParameter).name)
        assertDoesntContain(complete(header + "l::pick{limit: 1}(<caret>)"), "limit", "strict")
        val ordinary = "const fn pick(first: i64, second: i64) -> i64 => first\nconst fn use_it() -> i64 => "
        assertDoesntContain(complete(ordinary + "pick{first: 1}(<caret>)"), "first")
        configure(ordinary + "pick{fi<caret>rst: 1}(second: 2)")
        assertEquals("first", (myFixture.elementAtCaret as HglParameter).name)
    }

    fun testCoreDictionaryFallbackCompletesAndNavigatesToItsImplementation() {
        val core = java.io.File("src/test/testData/parser/core/hgl_core_core.hgl")
        myFixture.addFileToProject("core.hgl", core.readText())
        val header = "const fn count(items: dict<str, i64>) -> i64 => "
        assertContainsElements(complete(header + """get(items, "missing", <caret>)"""), "fallback")
        assertDoesntContain(complete(header + """get(items, "missing", 0, <caret>)"""), "fallback")
        for (call in listOf("""get(items, "missing", fall<caret>back: 0)""", """get{fall<caret>back: 0}(items, "missing")""")) {
            configure(header + call)
            val target = myFixture.elementAtCaret as HglParameter
            assertEquals("fallback", target.name)
            assertEquals("get", target.parentOfType<io.github.hhenson.hgl.psi.HglFunctionDecl>()?.name)
        }
        configure(header + """get(st<caret>ore: items, key: "missing", fallback: 0)""")
        assertEquals("get", (myFixture.elementAtCaret as HglParameter).parentOfType<io.github.hhenson.hgl.psi.HglOperatorDecl>()?.name)
    }

    fun testCandidateLabelsAcrossModulesRetainTheirOwnPositionsAndTargets() {
        myFixture.addFileToProject("api.hgl", "module api\nexport operator choose<T>(x: T) -> T")
        myFixture.addFileToProject("ints.hgl", "module ints\nuse api::{choose}\nimpl const fn choose<const precision: i64 = 1>(x: i64, size: i64) -> i64 => size")
        myFixture.addFileToProject("texts.hgl", "module texts\nuse api::{choose}\nimpl const fn choose(x: str, pad: str, size: i64) -> str => pad")
        myFixture.addFileToProject("other.hgl", "module other\noperator choose(x: i64) -> i64\nimpl fn choose(x: i64, hidden: bool) -> i64 => x")
        val header = "use api as a\nconst fn picked(x: str) -> str => "
        val names = complete(header + "a::choose(x, <caret>)")
        assertContainsElements(names, "pad", "size")
        assertEquals(1, names.count { it == "size" })
        assertDoesntContain(names, "hidden")
        val afterTwo = complete(header + """a::choose(x, "-", <caret>)""")
        assertContainsElements(afterTwo, "size")
        assertDoesntContain(afterTwo, "pad")
        assertDoesntContain(complete(header + """a::choose(x, "-", 2, <caret>)"""), "precision")
        configure(header + "a::choose(x, si<caret>ze: 2)")
        val ref = myFixture.file.findReferenceAt(myFixture.caretOffset) as com.intellij.psi.PsiPolyVariantReference
        assertEquals(setOf("ints.hgl", "texts.hgl"), ref.multiResolve(false).map { it.element!!.containingFile.name }.toSet())
        configure(header + """a::choose(x, "-", si<caret>ze: 2)""")
        assertEquals("texts.hgl", myFixture.elementAtCaret.containingFile.name)
        configure(header + """a::choose(x, pad: "-", si<caret>ze: 2)""")
        assertEquals("texts.hgl", myFixture.elementAtCaret.containingFile.name)
    }

    fun testNamedPackDoesNotSupplyAnExtraPositionalSlot() {
        val header = """
            operator named<T, ...Fields>(x: T, args: ...{Fields}) -> T
            impl const fn named<...Fields, const scale: i64 = 1>(x: i64, args: ...{Fields}) -> i64 => x
            const fn example() -> i64 =>
        """.trimIndent() + " "
        assertContainsElements(complete(header + "named(1, <caret>)"), "scale")
        assertDoesntContain(complete(header + "named(1, 2, <caret>)"), "scale")
    }

    fun testSameFileNativeCandidateKeepsBraceOnlyOptionsAndGenericLabelsSeparate() {
        val header = """
            operator quantize(x: i64) -> i64
            native impl const fn quantize<const units: i64 = 1>{strict: bool = true}(x: i64, bias: i64) -> i64
            const fn score(value: i64) -> i64 =>
        """.trimIndent() + " "
        val ordinary = complete(header + "quantize(value, <caret>)")
        assertContainsElements(ordinary, "bias", "units")
        assertDoesntContain(ordinary, "strict", "x")
        val options = complete(header + "quantize{<caret>}(value, units: 2)")
        assertContainsElements(options, "strict", "bias")
        assertDoesntContain(options, "units", "x")
        assertDoesntContain(complete(header + "quantize{units: 2}(value, <caret>)"), "units")
    }

    fun testOnlyTheDeclaringModulesTestsSeeItsTestCandidateOptions() {
        myFixture.addFileToProject("api.hgl", "module api\nexport operator choose(x: i64) -> i64")
        myFixture.addFileToProject("helpers.hgl", """
            module callbacks part helpers
            use api::{choose}
            test with_option {
                impl const fn choose(x: i64, scale: i64) -> i64 => x * scale
            }
        """.trimIndent())
        val imported = "use api::{choose}\n"
        assertContainsElements(complete(imported + "test another { assert choose(1, <caret>) == 2 }"), "scale")
        assertDoesntContain(complete(imported + "const fn regular() -> i64 => choose(1, <caret>)"), "scale")
    }

    fun testQualifiedGenericCallUsesDeclaredLabels() {
        myFixture.addFileToProject("lib.hgl", "module lib\nexport const fn pick<T>(first: T, second: T) -> T => first")
        val header = "use lib as l\nconst fn example() -> i64 => "
        val labels = complete(header + "l::pick<i64>(1, <caret>)")
        assertContainsElements(labels, "second")
        assertDoesntContain(labels, "first")
        configure(header + "l::pick(1, sec<caret>ond: 2)")
        assertEquals("lib.hgl", (myFixture.elementAtCaret as HglParameter).containingFile.name)
    }

    fun testFixedParametersEndAtTheFirstPack() {
        val header = "fn relay(f: fn(first: i64, ...i64) -> i64) -> i64 => "
        assertContainsElements(complete(header + "f(<caret>)"), "first")
        assertDoesntContain(complete(header + "f(1, 2, 3, <caret>)"), "first")
        val invalid = "fn relay(f: fn(...i64, former: i64) -> i64) -> i64 => "
        assertDoesntContain(complete(invalid + "f(1, <caret>)"), "former")
        assertNull(navigationTarget(invalid + "f(1, for<caret>mer: 2)"))
    }

    fun testSeparatorAndFollowingArgumentsConstrainCompletion() {
        val header = "fn relay(f: fn(count: i64, step: i64) -> i64) -> i64 => "
        val labels = complete(header + "f(<caret>: 1)")
        assertContainsElements(labels, "count", "step")
        assertDoesntContain(labels, "fn")
        val beforePositional = complete(header + "f(<caret>, 2)")
        assertContainsElements(beforePositional, "fn")
        assertDoesntContain(beforePositional, "count", "step")
    }

    fun testCompletingPrefixInsertsSeparatorAndPlacesCaretAtValue() {
        val header = "fn relay(f: fn(count: i64, counter: i64) -> i64) -> i64 => "
        complete(header + "f(co<caret>)")
        selectCount()
        myFixture.checkResult("module callbacks\n" + header + "f(count: <caret>)")
    }

    fun testCompletingExistingLabelPreservesSeparatorAndValue() {
        val header = "fn relay(f: fn(count: i64, counter: i64) -> i64) -> i64 => "
        complete(header + "f(co<caret>unter:  4)")
        selectCount()
        myFixture.checkResult("module callbacks\n" + header + "f(count:  <caret>4)")
    }

    private fun selectCount() {
        val lookup = myFixture.lookup ?: error("expected callback label lookup")
        lookup.currentItem = lookup.items.single { it.lookupString == "count" }
        myFixture.finishLookup(Lookup.NORMAL_SELECT_CHAR)
    }

    fun testAnonymousSlotHidesConcreteFunctionName() {
        val source = """
            const fn actual(hidden: i64) -> i64 => hidden
            const fn relay(f: const fn(i64) -> i64) -> i64 => f(CALL)
            const fn entry() -> i64 => relay(actual)
        """.trimIndent()
        assertDoesntContain(complete(source.replace("CALL", "<caret>")), "hidden")
        assertNull(navigationTarget(source.replace("CALL", "hid<caret>den: 1")))
    }

    fun testLabelsAreLocalToCallArgumentHeads() {
        val header = "fn relay(f: fn(slot: i64, next: i64) -> i64, x: i64) -> i64 => "
        for (expression in listOf("f(slot: <caret>)", "f(1 + <caret>)", "f(helper(<caret>))", "f{slot: <caret>}(1, 2)")) {
            assertDoesntContain(complete(header + expression), "slot", "next")
        }
        assertNull(navigationTarget(header + "f{slo<caret>t: 1}(1, 2)"))
        assertNull(navigationTarget(header + "f(slot: helper(ne<caret>xt: x), next: x)"))
    }

    fun testLabelAndValueWithTheSameSpellingNavigateSeparately() {
        val header = "fn relay(f: fn(count: i64) -> i64, count: i64) -> i64 => "
        assertEquals("count", navigationTarget(header + "f(co<caret>unt: count)")?.name)
        configure(header + "f(count: co<caret>unt)")
        val target = myFixture.file.findReferenceAt(myFixture.caretOffset)?.resolve() as? HglParameter
        assertEquals("count", target?.name)
    }

    fun testForwardedPackDoesNotConsumeAnExplicitPositionalSlot() {
        val body = """
            fn relay<...Ps, ...As>(f: fn(count: i64, ...{Ps}) -> i64, args: ...{As for f}) -> i64 {
                let given = {for arg in arg_keys(Ps): args[arg]}
                return f(...given, <caret>)
            }
        """
        assertContainsElements(complete(body), "count")
    }

    fun testInnerBindingShadowsCallbackForBothFeatures() {
        val body = """
            const fn relay(f: const fn(count: i64) -> i64) -> i64 {
                let f = 4
                return f(CALL)
            }
        """.trimIndent()
        assertNull(navigationTarget(body.replace("CALL", "co<caret>unt: 2")))
        assertDoesntContain(complete(body.replace("CALL", "<caret>")), "count")
    }

    fun testCompletionWorksAfterALookupRequestWhileTheProjectWasClosed() {
        // What each light test's tear-down does to the shared project (ProjectManagerImpl.closeProject)
        // and the next set-up undoes (TestProjectManager.openProject).
        val light = project as ProjectImpl
        WriteAction.run<Nothing> {
            light.disposeEarlyDisposable()
            light.setTemporarilyDisposed(true)
        }
        try {
            assertTrue(project.isDisposed)
            // Whatever the request answers while the project is closed, it must not outlive the window.
            runCatching { LookupManager.getInstance(project) }
        } finally {
            light.setTemporarilyDisposed(false)
        }
        assertContainsElements(complete("fn relay(f: fn(count: i64) -> i64) -> i64 => f(<caret>)"), "count")
    }

    private companion object {
        const val CLOSED_PROJECT_TEST = "testCompletionWorksAfterALookupRequestWhileTheProjectWasClosed"
    }
}
