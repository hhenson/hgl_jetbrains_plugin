package io.github.hhenson.hgl

import com.intellij.platform.backend.documentation.DocumentationTargetProvider
import com.intellij.platform.backend.documentation.PsiDocumentationTargetProvider
import com.intellij.psi.util.PsiTreeUtil
import io.github.hhenson.hgl.documentation.HglDocumentation
import io.github.hhenson.hgl.documentation.HglDocumentationTargetProvider
import io.github.hhenson.hgl.psi.HglFunctionDecl
import java.io.File

class HglCodeDocumentationTest : HglEditorFixture() {
    private fun targets(text: String) = run {
        myFixture.configureByText("docs.hgl", text.trimIndent())
        val provider = DocumentationTargetProvider.EP_NAME.extensionList.filterIsInstance<HglDocumentationTargetProvider>().single()
        provider.documentationTargets(myFixture.file, myFixture.caretOffset)
    }

    private fun hint(text: String) = targets(text).single().computeDocumentationHint()!!

    fun testImportedCallHoverHasSignatureAndSummary() {
        myFixture.addFileToProject("library.hgl", """
            module library
            /** Preserve <x> & y.
            Notes:
                Supplier details.
            */
            export const fn keep<T>(value: T) -> T => value
        """.trimIndent())
        val target = targets("module consumer\nuse library as lib\nfn run_it() => lib::ke<caret>ep(1)").single()
        val hint = target.computeDocumentationHint()!!
        assertTrue(hint, hint.contains("export const fn keep&lt;T&gt;(value: T) -&gt; T"))
        assertTrue(hint.contains("Preserve &lt;x&gt; &amp; y."))
        assertFalse(hint.contains("Supplier details"))
        assertFalse(hint.contains("=&gt; value"))
        assertNotNull(target.computeDocumentation())
        assertEquals(hint, target.createPointer().dereference()?.computeDocumentationHint())
    }

    fun testCoreScheduleHoverShowsBothDomains() {
        val core = File("src/test/testData/parser/core/hgl_core_core.hgl")
        myFixture.addFileToProject("core/core.hgl", core.readText())
        val html = hint("""
            module timer
            fn wake() -> bool {
                inject scheduler
                start { sche<caret>dule(scheduler, 2us) }
                when scheduled() { return true }
            }
        """)
        assertTrue(html, "operator schedule&lt;C, W&gt;" in html)
        assertTrue(html, "requires C in {Scheduler, Alarm} &amp;&amp; W in {duration, datetime}</pre>" in html)
    }

    fun testHoverDistinguishesOutputlessAndGenericResultCallbacks() {
        val outputless = hint("""
            module calls
            fn each_of(f: fn(value: i64), a: i64) => <caret>f(a)
        """)
        assertTrue(outputless, outputless.contains("<pre>f: fn(value: i64)</pre>"))
        val generic = hint("""
            module calls
            fn through<R>(f: fn(value: i64) -> R, a: i64) -> R => <caret>f(a)
        """)
        assertTrue(generic, generic.contains("<pre>f: fn(value: i64) -&gt; R</pre>"))
    }

    fun testQuickDocFormatsSectionsAndPreservesUnsupportedMarkup() {
        val source = """
            module contracts
            /** Preserve <data>.

            Args:
                value: The input.

            Examples:
                ~~~hgl
                keep("<unsafe>")
                ~~~

            Custom:
                Uninterpreted content.
            */
            const fn ke<caret>ep(value: str) -> str => value
        """
        val editorTarget = targets(source).single()
        val function = PsiTreeUtil.findChildOfType(myFixture.file, HglFunctionDecl::class.java)!!
        val provider = PsiDocumentationTargetProvider.EP_NAME.extensionList.filterIsInstance<HglDocumentationTargetProvider>().single()
        val psiTarget = provider.documentationTarget(function, null)!!
        assertEquals(editorTarget.computeDocumentationHint(), psiTarget.computeDocumentationHint())
        val html = HglDocumentation.html(function)!!
        assertTrue(html.contains("<h4>Args:</h4>"))
        assertTrue(html.contains("<h4>Examples:</h4>"))
        assertTrue(html, html.contains("language-hgl") && html.contains("keep(&quot;&lt;unsafe&gt;&quot;)"))
        assertTrue(html.contains("Custom:") && html.contains("Uninterpreted content."))
        assertFalse(html.contains("<h4>Custom:"))
    }

    fun testParameterAndGenericHoverUseOnlyTheMatchingEntry() {
        val source = """
            module docs
            /** Enclosing summary.

            Args:
                other: Other input.
                value: Value to return.
                    Continued here.

            Type Args:
                T:
                    Element type.
            */
            const fn keep<T>(value: T, other: T) -> T => value
        """.trimIndent()
        val parameter = hint(source.replace("=> value", "=> val<caret>ue"))
        assertTrue(parameter.contains("value: T"))
        assertTrue(parameter.contains("Value to return.") && parameter.contains("Continued here."))
        assertFalse(parameter.contains("Other input"))
        assertFalse(parameter.contains("Enclosing summary"))
        val generic = hint(source.replace("value: T,", "value: <caret>T,"))
        assertTrue(generic.contains("Element type."))
        assertFalse(generic.contains("Value to return"))
    }

    fun testColonEndedOpeningLineStaysTheSummary() {
        for (summary in listOf("Args:", "Behaves as follows:")) {
            val source = """
                module docs
                /** $summary
                    value: passes through unchanged.

                Notes:
                    Supplier details.
                */
                const fn ke<caret>ep(value: i64) -> i64 => value
            """
            val target = targets(source).single()
            val brief = target.computeDocumentationHint()!!
            assertTrue(brief, "<p>$summary\nvalue: passes through unchanged.</p>" in brief)
            assertFalse(brief, "Supplier details" in brief)
            val full = HglDocumentation.html(PsiTreeUtil.findChildOfType(myFixture.file, HglFunctionDecl::class.java)!!)!!
            assertTrue(full, "<p>$summary\nvalue: passes through unchanged.</p>" in full)
            assertFalse(full, "<h4>Args:</h4>" in full)
            assertTrue(full, "<h4>Notes:</h4>" in full && "Supplier details." in full)
        }
    }

    fun testArgsOnItsOwnLineAfterTheOpeningDelimiterIsASection() {
        val source = """
            module docs
            /**
            Args:
                value: Value to return.
            */
            const fn keep(value: i64) -> i64 => value
        """.trimIndent()
        val brief = hint(source.replace("fn keep", "fn ke<caret>ep"))
        assertFalse(brief, "class='content'" in brief)
        val full = HglDocumentation.html(PsiTreeUtil.findChildOfType(myFixture.file, HglFunctionDecl::class.java)!!)!!
        assertTrue(full, "<h4>Args:</h4>" in full && "<p><code>value</code></p>" in full)
        val parameter = hint(source.replace("=> value", "=> val<caret>ue"))
        assertTrue(parameter, "Value to return." in parameter)
    }

    fun testUndocumentedSymbolsShowTheirOwnSignatures() {
        for ((body, signature) in listOf(
            "fn outer() {}\nfn g(v: i64) -> i64 => v\nfn f() => <caret>g(42)" to "fn g(v: i64) -&gt; i64",
            "fn f(value: i64) -> i64 => val<caret>ue" to "value: i64",
            "fn f() {\nlet local: str = \"private value\"\nreturn lo<caret>cal\n}" to "let local: str",
            "fn f() {\nlet lo<caret>cal = 42\n}" to "let local",
            "struct Outer {\nfi<caret>eld: i64\n}" to "field: i64",
        )) {
            val html = hint("module docs\n/** Outer documentation. */\n" + body)
            assertTrue(html, html.contains("<pre>$signature</pre>"))
            assertFalse(html.contains("Outer documentation"))
            assertFalse(html.contains("private value"))
        }
    }

    /** SDOC-1: an error code and an application take a documentation comment. */
    fun testErrorCodesAndApplicationsAreDocumented() {
        val code = hint("module docs\nerrors {\n    /** The order came late. */\n    \"order.<caret>late\",\n    \"order.lost\",\n}")
        assertTrue(code, code.contains("<pre>&quot;order.late&quot;</pre>") || code.contains("<pre>\"order.late\"</pre>"))
        assertTrue(code, code.contains("The order came late."))
        val undocumented = hint("module docs\nerrors {\n    /** The order came late. */\n    \"order.late\",\n    \"order.<caret>lost\",\n}")
        assertFalse(undocumented, undocumented.contains("The order came late."))
        val application = hint("/** Runs the demo. */\napplication de<caret>mo")
        assertTrue(application, application.contains("<pre>application demo</pre>"))
        assertTrue(application, application.contains("Runs the demo."))
    }

    fun testCoreValueDebugPrintDocumentsItsPositionalAndNamedPacks() {
        val core = java.io.File("src/test/testData/parser/core/hgl_core_diagnostics.hgl")
        myFixture.addFileToProject("diagnostics.hgl", core.readText())
        val result = hint("module demo\nconst fn write_quote() { debug_pr<caret>int(\"{venue}\", venue: \"test\") }")
        assertTrue(result.contains("process") && result.contains("standard output"))
        assertTrue(result.contains("fmt_str"))
    }

    fun testNamedArgumentsInCallsAndEvalShowTheTargetParameterDescription() {
        val source = """
            module docs
            /** Echo a tick.
            Args:
                value: The published value.
            */
            fn echo(value: i64) -> i64 => value
        """.trimIndent()
        for (use in listOf(
            "fn graph(x: i64) -> i64 => echo(val<caret>ue: x)",
            "test replay { assert eval echo(val<caret>ue: [1]) == [1] }",
            "fn graph(x: i64) -> i64 => echo{val<caret>ue: x}()",
        )) {
            val result = hint("$source\n$use")
            assertTrue(result.contains("value: i64"))
            assertTrue(result.contains("The published value."))
        }
        assertEmpty(targets("$source\nfn graph(x: i64) -> i64 => echo(oth<caret>er: x)"))
        assertEmpty(targets("$source\nfn graph(x: i64) -> i64 => echo{oth<caret>er: 2}(x)"))
    }

    fun testCallbackSlotDoesNotInheritAnOuterArgumentDescription() {
        val source = """
            module docs
            /** Supply the callback with a count.
            Args:
                count: Outer count.
            */
            fn relay(f: fn(count: i64) -> i64, count: i64) -> i64 => f(count: count)
        """.trimIndent()
        for (site in listOf("fn(count:", "f(count:")) {
            val result = hint(source.replace(site, site.replace("count", "co<caret>unt")))
            assertTrue(result.contains("count: i64"))
            assertFalse(result.contains("Outer count"))
        }
    }

    fun testGenericConstructorArgumentShowsFieldDocumentation() {
        val result = hint("""
            module docs
            struct Box<T> {
                /** Stored item. */
                value: T
            }
            fn boxed(x: i64) -> Box<i64> => Box<i64>(val<caret>ue: x)
        """)
        assertTrue(result.contains("value: T"))
        assertTrue(result.contains("Stored item."))
    }

    fun testNamedTestHelpersArePrivateToTheirOwnTest() {
        val code = """
            module docs
            test one {
                /** First helper. */
                const fn twice(x: i64) -> i64 => x * 2
                assert twice(2) == 4
            }
            test two {
                /** Second helper. */
                const fn twice(x: str) -> str => x + x
                assert twice("a") == "aa"
            }
            fn outside() => twice(1)
        """.trimIndent()
        assertTrue(hint(code.replace("twice(2)", "tw<caret>ice(2)")).contains("First helper."))
        assertTrue(hint(code.replace("twice(\"a\")", "tw<caret>ice(\"a\")")).contains("Second helper."))
        assertEmpty(targets(code.replace("twice(1)", "tw<caret>ice(1)")))
    }

    fun testOverloadHintsKeepBothDeclarationsDistinct() {
        val calls = targets("""
            module docs
            /** Value copy. */
            const fn copy(x: i64) -> i64 => x
            /** Graph copy. */
            fn copy(x: i64) -> i64 => x
            fn forward(x: i64) -> i64 => co<caret>py(x)
        """).map { it.computeDocumentationHint()!! }
        assertSize(2, calls)
        assertTrue(calls.single { it.contains("Value copy.") }.contains("const fn copy"))
        assertFalse(calls.single { it.contains("Graph copy.") }.contains("const fn copy"))
    }

    fun testOperatorCallUsesPublicDocumentationAndImplKeepsItsOwn() {
        val source = """
            module ops
            /** Public contract. */
            operator identity<T>(value: T) -> T
            /** Integer implementation. */
            impl const fn identity(value: i64) -> i64 => value
            const fn use_it() -> i64 => identity(1)
        """.trimIndent()
        assertTrue(hint(source.replace("=> identity(1)", "=> iden<caret>tity(1)")).contains("Public contract."))
        assertTrue(hint(source.replace("fn identity", "fn iden<caret>tity")).contains("Integer implementation."))
    }

    fun testExpectLinesStayWithFunctionSignatureInHover() {
        val html = hint("""
            module docs
            /** Round a value. */
            const fn rounded{places: i64 = 2}(value: f64) -> f64
                expect places >= 0 raises "numeric.out_of_range"
                expect places <= 15 raises "numeric.out_of_range"
            {
                return value
            }
            const fn caller(x: f64) -> f64 => roun<caret>ded(x)
        """)
        assertTrue(html, html.contains("expect places &gt;= 0 raises &quot;numeric.out_of_range&quot;"))
        assertTrue(html, html.contains("expect places &lt;= 15 raises &quot;numeric.out_of_range&quot;"))
        assertFalse(html, html.contains("return value"))
    }

    fun testHoverAndQuickDocPreserveVarAndRequirementModifiers() {
        val source = """
            module mods
            enum Mode { fast, exact }
            struct Meter { value: i64 }
            /** Advance a value in place. */
            operator bump<T>(var value: T, by: T)
            /** Add into a meter. */
            operator iadd_<L, R>(var lhs: L, rhs: R)
            /** Meter candidate. */
            impl const fn iadd_(var lhs: Meter, rhs: Meter, mode: Mode = .exact) {
                lhs.value += rhs.value
            }
            /** Apply bump twice. */
            const fn twice<T>(var total: T, by: T)
                requires bump(var T, T) && getattr_(T, const str) {
                bump(total, by)
            }
            /** Match abstract structs. */
            const fn abstract_only<S>(value: S) -> bool
                requires S in abstract struct => true
            const fn caller(var m: Meter, step: Meter) {
                twice(m, step)
            }
        """.trimIndent()

        fun assertBoth(marked: String, declaration: (com.intellij.psi.PsiFile) -> com.intellij.psi.PsiElement, vararg expected: String) {
            val target = targets(marked).single()
            val hover = target.computeDocumentationHint()!!
            val full = HglDocumentation.html(declaration(myFixture.file))!!
            for (text in expected) {
                assertTrue("hover missing $text:\n$hover", text in hover)
                assertTrue("quick doc missing $text:\n$full", text in full)
            }
        }

        assertBoth(
            source.replace("bump(total, by)", "bu<caret>mp(total, by)"),
            { PsiTreeUtil.findChildrenOfType(it, io.github.hhenson.hgl.psi.HglOperatorDecl::class.java).single { d -> d.name == "bump" } },
            "operator bump&lt;T&gt;(var value: T, by: T)",
        )
        assertBoth(
            source.replace("impl const fn iadd_", "impl const fn ia<caret>dd_"),
            { PsiTreeUtil.findChildrenOfType(it, HglFunctionDecl::class.java).single { d -> d.name == "iadd_" } },
            "impl const fn iadd_(var lhs: Meter, rhs: Meter, mode: Mode = .exact)",
        )
        assertBoth(
            source.replace("twice(m, step)", "twi<caret>ce(m, step)"),
            { PsiTreeUtil.findChildrenOfType(it, HglFunctionDecl::class.java).single { d -> d.name == "twice" } },
            "const fn twice&lt;T&gt;(var total: T, by: T)",
            "requires bump(var T, T) &amp;&amp; getattr_(T, const str)",
        )
        assertBoth(
            source.replace("abstract_only<S>", "abstract_<caret>only<S>"),
            { PsiTreeUtil.findChildrenOfType(it, HglFunctionDecl::class.java).single { d -> d.name == "abstract_only" } },
            "requires S in abstract struct",
        )
    }

    fun testQuickDocOnCoreReadIdentitiesRendersTablesTicksAndValidity() {
        val core = File("src/test/testData/parser/core/hgl_core_core.hgl")
        val corePsi = myFixture.addFileToProject("core/core.hgl", core.readText())
        val file = myFixture.configureByText("use_read.hgl", """
            module demo
            struct Box { flag: bool }
            const fn r1(xs: list<i64>) -> i64 => getitem_(xs, 0)
            const fn r2(b: Box) -> bool => getattr_(b, "flag")
        """.trimIndent())
        val operators = PsiTreeUtil.findChildrenOfType(corePsi, io.github.hhenson.hgl.psi.HglOperatorDecl::class.java)
            .associateBy { it.name }

        val getitemHtml = HglDocumentation.html(operators.getValue("getitem_"))!!
        for (part in listOf("<table>", "<th>Container</th>", "<h4>Ticks:</h4>", "<h4>Validity:</h4>", "setitem_")) {
            assertTrue("getitem_ doc missing $part:\n$getitemHtml", part in getitemHtml)
        }
        val getattrHtml = HglDocumentation.html(operators.getValue("getattr_"))!!
        for (part in listOf("<table>", "<th>Value</th>", "<h4>Ticks:</h4>", "<h4>Validity:</h4>", "setattr_")) {
            assertTrue("getattr_ doc missing $part:\n$getattrHtml", part in getattrHtml)
        }
        assertTrue(hint(file.text.replace("getitem_(", "get<caret>item_(")).contains("export operator getitem_"))
        assertTrue(hint(file.text.replace("getattr_(", "get<caret>attr_(")).contains("export operator getattr_"))
    }

    fun testSourceBackedFormatGraphOptionDefaultsRequireValidToTrue() {
        val formatting = File("src/test/testData/parser/core/hgl_core_formatting.hgl").readText()
        myFixture.configureByText("formatting.hgl", formatting)
        val candidate = PsiTreeUtil.findChildrenOfType(myFixture.file, HglFunctionDecl::class.java)
            .first {
                it.name == "format" &&
                    it.configurationParameters?.configurationParameterList.orEmpty().none { p -> p.name == "trigger" }
            }
        val option = candidate.configurationParameters!!.configurationParameterList.single { it.name == "require_valid" }
        val html = HglDocumentation.html(option)!!
        assertTrue(html, "const require_valid: bool = true" in html)
        assertTrue(html, "<h4>Options:</h4>" in html)
        assertTrue(html, "Defaults to <code>true</code>" in html)
    }

    fun testCoreLenHasAndRemoveHoverAndQuickDoc() {
        myFixture.addFileToProject("core/core.hgl", File("src/test/testData/parser/core/hgl_core_core.hgl").readText())
        myFixture.addFileToProject(
            "core/collection_operations.hgl",
            File("src/test/testData/parser/core/hgl_native_collection_operations.hgl").readText(),
        )
        val source = """
            module collections
            const fn check(var limits: dict<str, i64>, holidays: set<date>, day: date) -> bool {
                let count = len(limits)
                let present = has(limits, "bid")
                let holiday = has(holidays, day)
                remove(limits, "bid")
                remove(values: limits, key: "ask")
                return count >= 0 && present && holiday
            }
        """.trimIndent()
        fun docsAt(snippet: String, marked: String): Pair<String, String> {
            val target = targets(source.replace(snippet, marked)).single()
            val brief = target.computeDocumentationHint()!!
            val full = (target.computeDocumentation() as com.intellij.platform.backend.documentation.DocumentationData).html
            return brief to full
        }

        val (lenBrief, lenFull) = docsAt("len(limits)", "le<caret>n(limits)")
        assertTrue(lenBrief, "export operator len&lt;C&gt;(values: C) -&gt; i64" in lenBrief)
        assertTrue(lenBrief, "The number of entries a collection, text or byte sequence holds." in lenBrief)
        for (part in listOf("<table>", "<h4>Args:</h4>", "<h4>Raises:</h4>", "<h4>Ticks:</h4>", "<h4>Validity:</h4>", "COLL-1")) {
            assertTrue("len doc missing $part:\n$lenFull", part in lenFull)
        }

        for ((call, marked) in listOf(
            """has(limits, "bid")""" to """ha<caret>s(limits, "bid")""",
            "has(holidays, day)" to "ha<caret>s(holidays, day)",
        )) {
            val (hasBrief, hasFull) = docsAt(call, marked)
            assertTrue(hasBrief, "export operator has&lt;S, K&gt;(store: S, key: K) -&gt; bool" in hasBrief)
            for (part in listOf("<h4>Args:</h4>", "<h4>Ticks:</h4>", "<h4>Validity:</h4>", "COLL-2", "COLL-3")) {
                assertTrue("has doc missing $part:\n$hasFull", part in hasFull)
            }
        }

        val (removeBrief, removeFull) = docsAt("""remove(limits, "bid")""", """re<caret>move(limits, "bid")""")
        assertTrue(removeBrief, "export operator remove&lt;C, K&gt;(values: C, key: K)" in removeBrief)
        assertTrue(removeBrief, "Drop an entry from a dictionary or a member from a set, assigning the place." in removeBrief)
        for (part in listOf("<table>", "<code>var</code>", "<h4>Args:</h4>", "<h4>Raises:</h4>", "<h4>Rules:</h4>", "COLL-4")) {
            assertTrue("remove doc missing $part:\n$removeFull", part in removeFull)
        }

        val (argBrief, _) = docsAt("remove(values: limits", "remove(val<caret>ues: limits")
        assertTrue(argBrief, "values: C" in argBrief)
        assertTrue(argBrief, "The place that holds the dictionary or set." in argBrief)
    }
}
