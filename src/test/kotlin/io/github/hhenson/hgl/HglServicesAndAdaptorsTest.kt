package io.github.hhenson.hgl

import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.ide.structureView.StructureViewTreeElement
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.util.PsiTreeUtil
import io.github.hhenson.hgl.documentation.HglDocumentationTargetProvider
import io.github.hhenson.hgl.editor.HglFoldingBuilder
import io.github.hhenson.hgl.highlighting.HglColors
import io.github.hhenson.hgl.highlighting.HglSyntaxHighlighter
import io.github.hhenson.hgl.psi.HglAdaptorDecl
import io.github.hhenson.hgl.psi.HglAssignmentTail
import io.github.hhenson.hgl.psi.HglExpressionStmt
import io.github.hhenson.hgl.psi.HglConfigurationParameter
import io.github.hhenson.hgl.psi.HglFile
import io.github.hhenson.hgl.psi.HglFunctionSignature
import io.github.hhenson.hgl.psi.HglInterfaceDecl
import io.github.hhenson.hgl.psi.HglMemberName
import io.github.hhenson.hgl.psi.HglNativeAdaptorDecl
import io.github.hhenson.hgl.psi.HglParameter
import io.github.hhenson.hgl.structure.HglStructureViewModel

/**
 * Editor support for services and adaptors (hgl_spec#482): structure view,
 * folding, go-to, hover, breadcrumbs, and contextual highlighting including
 * receiving forms `burst` and `conflate` only inside an adaptor's body.
 */
class HglServicesAndAdaptorsTest : HglEditorFixture() {

    override fun tearDown() {
        try {
            CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION = true
        } finally {
            super.tearDown()
        }
    }

    /** The completion at the caret of [text]; a single match stays in the lookup instead of being inserted. */
    private fun completionsOf(fileName: String, text: String): List<String> {
        CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION = false
        myFixture.configureByText(fileName, text)
        myFixture.completeBasic()
        return myFixture.lookupElementStrings.orEmpty()
    }

    private fun resolveAtCaret(): List<PsiElement> {
        val reference = myFixture.file.findReferenceAt(myFixture.caretOffset)
            ?: error("no reference at caret")
        return when (reference) {
            is PsiPolyVariantReference -> reference.multiResolve(false).mapNotNull { it.element }
            else -> listOfNotNull(reference.resolve())
        }
    }

    private fun hoverHtmlAtCaret(): String {
        val targets = HglDocumentationTargetProvider().documentationTargets(myFixture.file, myFixture.caretOffset)
        assertEquals("expected 1 documentation target", 1, targets.size)
        return targets.single().computeDocumentationHint() ?: error("no hover hint")
    }

    private fun renderStructure(file: HglFile): String {
        val model = HglStructureViewModel(file, null)
        fun render(element: StructureViewTreeElement, depth: Int): String {
            val children = element.children.map { it as StructureViewTreeElement }
            val prefix = " ".repeat(depth) + (if (children.isEmpty()) "" else "-")
            val tail = element.presentation.locationString?.takeIf { it.isNotEmpty() && depth > 0 }?.let { " [$it]" }.orEmpty()
            return prefix + element.presentation.presentableText + tail + "\n" +
                children.joinToString("") { render(it, depth + 1) }
        }
        return render(model.root, 0)
    }

    private fun coloursAt(text: String, offset: Int, length: Int): List<TextAttributesKey> {
        val highlights = myFixture.doHighlighting(HighlightSeverity.INFORMATION)
        return highlights
            .filter { it.startOffset == offset && it.endOffset == offset + length }
            .mapNotNull { it.forcedTextAttributesKey }
    }

    fun testDispatchAndMeshCompleteOnlyInDeclarationPositions() {
        fun complete(body: String) = completionsOf("choice.hgl", "module choice\n$body")
        assertContainsElements(complete("<caret>"), "dispatch", "mesh")
        assertContainsElements(complete("export <caret>"), "dispatch", "mesh")
        assertContainsElements(complete("test local { <caret> }"), "dispatch", "mesh")
        assertContainsElements(complete("test t { const n: i64 = 1\n <caret> }"), "dispatch", "mesh")
        assertDoesntContain(complete("test t { assert true\n <caret> }"), "dispatch", "mesh")
        assertDoesntContain(complete("test t { bind stub\n <caret> }"), "dispatch", "mesh")
        assertDoesntContain(complete("test { <caret> }"), "dispatch", "mesh")
        assertDoesntContain(complete("fn ordinary() { <caret> }"), "dispatch", "mesh")
        assertContainsElements(completionsOf("app.hgl", "application demo\n<caret>\nrun f()"), "dispatch", "mesh")
        assertDoesntContain(completionsOf("app.hgl", "application demo\nrun f()\n<caret>"), "dispatch", "mesh")
        assertContainsElements(complete("mesh echo(id: str) -> result<str, error> { return <caret> }"), "id")
    }

    fun testKeyCompletionInsideGenericArgumentsAndParameters() {
        fun complete(body: String) = completionsOf("choice.hgl", "module choice\n$body")
        assertContainsElements(complete("fn f(x: Box<Leg wi<caret>>) {}"), "with")
        assertContainsElements(complete("fn f(x: Box<Leg with k<caret>>) {}"), "key")
        assertContainsElements(complete("fn f(x: set<Leg wi<caret>>) {}"), "with")
        assertContainsElements(complete("mesh m(x: atomic<Leg> with k<caret>) -> result<str, error>"), "key")
        assertContainsElements(complete("fn f(x: set<Leg with key {ty<caret>}>) {}"), "type")
        assertDoesntContain(complete("fn f(x: list<Leg wi<caret>>) {}"), "with")
    }

    fun testCastAndTypeTestCompletionNeedALeftOperand() {
        fun complete(body: String) = completionsOf("choice.hgl", "module choice\n$body")
        assertDoesntContain(complete("const fn f() { <caret> }"), "as", "is")
        assertDoesntContain(complete("fn f() { return <caret> }"), "as", "is")
        assertDoesntContain(complete("fn f() { return /* note */ a<caret> }"), "as")
        assertContainsElements(complete("fn f(x: Instrument) { return x <caret> }"), "as", "is")
        assertContainsElements(complete("fn f(x: Instrument) { return x i<caret> }"), "is")
        assertContainsElements(complete("fn f(x: Instrument) { return x.id a<caret> }"), "as")
        assertContainsElements(complete("fn f(x: Instrument) { return x /* note */ a<caret> }"), "as")
        assertDoesntContain(complete("fn f(x: Instrument) { return x\na<caret> }"), "as")
        assertDoesntContain(complete("fn f(x: Instrument) { return x /* note\n */ a<caret> }"), "as")
    }

    fun testContextualDispatchMeshAndKeyHighlighting() {
        val source = """
            module choice
            use instruments as lib
            dispatch worth(x: atomic<Instrument>) -> f64
            mesh price(x: atomic<Instrument> with key {type, .type}) -> result<f64, error>
            fn cast(x: Instrument) -> lib::Share? => x as lib::Share
            fn ordinary(dispatch: i64, mesh: i64, with: i64, key: i64) => dispatch + mesh + with + key
        """.trimIndent()
        myFixture.configureByText("choice.hgl", source)
        assertNoErrors(myFixture.file)
        for (word in listOf("dispatch", "mesh", "with", "key", "type")) {
            assertContainsElements(coloursAt(source, source.indexOf(word), word.length), HglColors.CONTEXTUAL_KEYWORD)
            assertDoesntContain(coloursAt(source, source.lastIndexOf(word), word.length), HglColors.CONTEXTUAL_KEYWORD)
        }
        for (word in listOf("worth", "price")) {
            assertContainsElements(coloursAt(source, source.indexOf(word), word.length), HglColors.OPERATOR_DECLARATION)
        }
        for (offset in listOf(source.indexOf(" as "), source.lastIndexOf(" as "))) {
            val token = myFixture.file.findElementAt(offset + 1)!!.node.elementType
            assertContainsElements(HglSyntaxHighlighter().getTokenHighlights(token).toList(), HglColors.KEYWORD)
        }
        assertContainsElements(coloursAt(source, source.lastIndexOf("Share"), 5), HglColors.STRUCT_REFERENCE)
    }

    fun testStructureViewForInterfacesAdaptorsAndBinds() {
        val moduleSource = """
            module examples.services.wire

            export feed heard() -> i64
            export subscribe quotes(symbol: str) -> f64
            export request place{timeout: duration = 5s}(order: i64) -> response<i64, i64>
            channel wire(send: i64) -> i64

            export adaptor listener serves heard {
                heard = wire(7)
            }

            export native adaptor socket{host: str, port: i64 = 9000} serves wire

            test stubbed {
                adaptor echo serves wire {
                    wire = wire.send
                }
                bind listener
                bind echo at "local"
                assert true
            }
        """.trimIndent()
        myFixture.configureByText("wire.hgl", moduleSource)
        assertEquals(
            """
            -wire.hgl
             heard [() -> i64]
             quotes [(symbol) -> f64]
             place [(order) -> response<i64, i64>]
             wire [(send) -> i64]
             listener [serves heard]
             socket [serves wire]
             -stubbed
              echo [serves wire]
              bind listener
              bind echo [at "local"]

            """.trimIndent(),
            renderStructure(myFixture.file as HglFile),
        )

        val appSource = """
            application examples.market.live

            use examples.services.wire as wire

            bind wire::listener
            bind{max_pending: 10_000} wire::socket{host: "fix.example"} at "venue.b"
            run wire::heard()
        """.trimIndent()
        myFixture.configureByText("live.hgl", appSource)
        assertEquals(
            """
            -live.hgl
             bind wire::listener
             bind wire::socket [at "venue.b"]

            """.trimIndent(),
            renderStructure(myFixture.file as HglFile),
        )
    }

    fun testFoldingForAdaptorsNativeAdaptorsDocsAndMultilineOptions() {
        val source = """
            module examples.folding

            /**
             * Market ticks feed.
             */
            export feed ticks() -> i64

            /**
             * Request with multi-line options.
             */
            export request place{
                timeout: duration = 5s,
            }(order: i64) -> response<i64, i64>

            channel wire(send: i64) -> i64

            /**
             * Wire listener.
             */
            export adaptor listener serves ticks {
                ticks = wire(7)
            }

            native adaptor socket{host: str} serves wire {
                start;
                when;
                stop;
            }

            test live {
                bind{
                    max_pending: 10_000,
                } socket{
                    host: "fix.example",
                }
                assert true
            }
        """.trimIndent()
        myFixture.configureByText("folding.hgl", source)
        val builder = HglFoldingBuilder()
        val regions = builder.buildFoldRegions(myFixture.file, myFixture.editor.document, false)

        fun hasRegion(prefix: String, placeholder: String, collapsed: Boolean): Boolean = regions.any {
            it.range.substring(source).startsWith(prefix) &&
                builder.getPlaceholderText(it.element) == placeholder &&
                builder.isCollapsedByDefault(it.element) == collapsed
        }

        assertTrue(hasRegion("/**\n * Market ticks feed.", "/**...*/", collapsed = true))
        assertTrue(hasRegion("/**\n * Wire listener.", "/**...*/", collapsed = true))
        assertTrue(hasRegion("{\n    ticks = wire(7)", "{...}", collapsed = false))
        assertTrue(hasRegion("{\n    start;", "{...}", collapsed = false))
        assertTrue(hasRegion("{\n    timeout: duration = 5s,", "{...}", collapsed = false))
        assertTrue(hasRegion("{\n        max_pending: 10_000,", "{...}", collapsed = false))
        assertTrue(hasRegion("{\n        host: \"fix.example\",", "{...}", collapsed = false))
    }

    fun testNavigationAndHoverForInterfacesAdaptorsAndBinds() {
        myFixture.addFileToProject(
            "market.hgl",
            """
            module examples.market

            /** Live market ticks. */
            export feed ticks() -> i64

            /**
            Live quotes by symbol.

            Args:
                symbol: Instrument symbol.
            */
            export subscribe quotes(symbol: str) -> f64

            /** Generic stream. */
            export subscribe latest<T>(key: str) -> T

            /**
            Generic request.

            Args:
                timeout: Deadline for the reply.
            */
            export request ask<T>{timeout: duration = 5s}(req: T) -> response<T, T>

            /**
            Wire channel.

            Args:
                send: Outbound message.
            */
            export channel wire(send: i64) -> i64

            /** FIX adaptor. */
            export adaptor fix{scale: i64 = 1} serves ticks, quotes {
                let factor = scale
                ticks = wire(factor)
                quotes = quotes.keys
            }

            /**
            Native FIX socket.

            Args:
                host: Remote hostname.
            */
            export native adaptor fix_socket{host: str, port: i64 = 9876} serves wire
            """.trimIndent(),
        )

        // Go-to and hover across module alias in an application.
        val app = """
            application examples.market.live
            use examples.market as market

            bi<caret_bind>nd market::fi<caret_adaptor>x{sc<caret_opt>ale: 2}
            bind market::fix_<caret_native>socket{ho<caret_host>st: "fix.example"} at "venue.b"

            fn client(symbols: list<str>) {
                let a = market::ti<caret_feed>cks()
                let b = market::la<caret_generic>test<f64>{path: "venue.b"}("ABC")
                let c = map(market::qu<caret_ref>otes{path: "venue.b"}, symbols)
                let d = map(market::la<caret_spaced>test<f64> {path: "venue.b"}, symbols)
                let e = map(market::as<caret_req>k<i64> {time<caret_reqopt>out: 1s}, [1])
            }

            run client(symbols: [])
        """.trimIndent()

        fun configureAt(marker: String) {
            val cleaned = app.replace(Regex("<caret_[a-z]+>")) { if (it.value == marker) "<caret>" else "" }
            myFixture.configureByText("live.hgl", cleaned)
        }

        configureAt("<caret_adaptor>")
        val fixTarget = resolveAtCaret().single()
        assertInstanceOf(fixTarget, HglAdaptorDecl::class.java)
        assertEquals("fix", (fixTarget as HglAdaptorDecl).name)
        val fixHover = hoverHtmlAtCaret()
        assertTrue(fixHover, fixHover.contains("export adaptor fix{scale: i64 = 1} serves ticks, quotes"))
        assertTrue(fixHover, fixHover.contains("FIX adaptor."))

        configureAt("<caret_opt>")
        val scaleTarget = resolveAtCaret().single()
        assertInstanceOf(scaleTarget, HglConfigurationParameter::class.java)
        assertEquals("scale", (scaleTarget as HglConfigurationParameter).name)

        configureAt("<caret_native>")
        val nativeTarget = resolveAtCaret().single()
        assertInstanceOf(nativeTarget, HglNativeAdaptorDecl::class.java)
        assertEquals("fix_socket", (nativeTarget as HglNativeAdaptorDecl).name)
        val nativeHover = hoverHtmlAtCaret()
        assertTrue(nativeHover, nativeHover.contains("export native adaptor fix_socket{host: str, port: i64 = 9876} serves wire"))
        assertTrue(nativeHover, nativeHover.contains("Native FIX socket."))

        configureAt("<caret_host>")
        val hostTarget = resolveAtCaret().single()
        assertInstanceOf(hostTarget, HglConfigurationParameter::class.java)
        assertEquals("host", (hostTarget as HglConfigurationParameter).name)
        val hostHover = hoverHtmlAtCaret()
        assertTrue(hostHover, hostHover.contains("Remote hostname."))

        configureAt("<caret_bind>")
        val bindHover = hoverHtmlAtCaret()
        assertTrue(bindHover, bindHover.contains("bind market::fix{scale: 2}"))

        configureAt("<caret_feed>")
        val feedTarget = resolveAtCaret().single()
        assertInstanceOf(feedTarget, HglInterfaceDecl::class.java)
        assertEquals("ticks", (feedTarget as HglInterfaceDecl).name)
        val feedHover = hoverHtmlAtCaret()
        assertTrue(feedHover, feedHover.contains("export feed ticks() -&gt; i64"))
        assertTrue(feedHover, feedHover.contains("Live market ticks."))

        configureAt("<caret_generic>")
        val genericTarget = resolveAtCaret().single()
        assertInstanceOf(genericTarget, HglInterfaceDecl::class.java)
        assertEquals("latest", (genericTarget as HglInterfaceDecl).name)

        configureAt("<caret_ref>")
        val refTarget = resolveAtCaret().single()
        assertInstanceOf(refTarget, HglInterfaceDecl::class.java)
        assertEquals("quotes", (refTarget as HglInterfaceDecl).name)
        val refHover = hoverHtmlAtCaret()
        assertTrue(refHover, refHover.contains("export subscribe quotes(symbol: str) -&gt; f64"))
        assertTrue(refHover, refHover.contains("Live quotes by symbol."))

        configureAt("<caret_spaced>")
        val spacedTarget = resolveAtCaret().single()
        assertInstanceOf(spacedTarget, HglInterfaceDecl::class.java)
        assertEquals("latest", (spacedTarget as HglInterfaceDecl).name)
        val spacedHover = hoverHtmlAtCaret()
        assertTrue(spacedHover, spacedHover.contains("Generic stream."))

        configureAt("<caret_req>")
        val reqTarget = resolveAtCaret().single()
        assertInstanceOf(reqTarget, HglInterfaceDecl::class.java)
        assertEquals("ask", (reqTarget as HglInterfaceDecl).name)

        configureAt("<caret_reqopt>")
        val reqOptTarget = resolveAtCaret().single()
        assertInstanceOf(reqOptTarget, HglConfigurationParameter::class.java)
        assertEquals("timeout", (reqOptTarget as HglConfigurationParameter).name)
        val reqOptHover = hoverHtmlAtCaret()
        assertTrue(reqOptHover, reqOptHover.contains("Deadline for the reply."))

        // Same-module navigation: serves, output assignment, adaptor option, channel member `wire.send`, and test-local adaptor.
        val local = """
            module examples.local
            channel wire(send: i64) -> i64
            adaptor echo{factor: i64 = 2} serves wi<caret_serves>re {
                wi<caret_assign>re = wire.se<caret_send>nd * fac<caret_option>tor
            }
            test stubbed {
                adaptor local_stub serves wire {
                    wire = wire.send
                }
                bind local_<caret_stub>stub
                assert true
            }
        """.trimIndent()

        fun configureLocalAt(marker: String) {
            val cleaned = local.replace(Regex("<caret_[a-z]+>")) { if (it.value == marker) "<caret>" else "" }
            myFixture.configureByText("local.hgl", cleaned)
        }

        configureLocalAt("<caret_serves>")
        assertEquals("wire", (resolveAtCaret().single() as HglInterfaceDecl).name)

        configureLocalAt("<caret_assign>")
        assertEquals("wire", (resolveAtCaret().single() as HglInterfaceDecl).name)

        configureLocalAt("<caret_send>")
        val sendTarget = resolveAtCaret().single()
        assertInstanceOf(sendTarget, HglParameter::class.java)
        assertEquals("send", (sendTarget as HglParameter).name)

        configureLocalAt("<caret_option>")
        assertEquals("factor", (resolveAtCaret().single() as HglConfigurationParameter).name)

        configureLocalAt("<caret_stub>")
        assertEquals("local_stub", (resolveAtCaret().single() as HglAdaptorDecl).name)
    }

    fun testBurstAndConflateHighlightOnlyInAdaptorBodiesAndContextualWordsStayOrdinaryElsewhere() {
        myFixture.addFileToProject("dep.hgl", "module dep\nexport fn burst(x: i64) -> i64 => x\n")
        val source = """
            module demo.receiving
            use dep as dep

            export feed ticks() -> i64
            channel wire(send: i64) -> i64

            fn burst(x: i64) -> i64 => x
            fn conflate(x: i64) -> i64 => x
            fn feed(at: i64) -> i64 => at
            fn bind{limit: i64 = 1}(x: i64) -> i64 => x + limit

            export adaptor handler{burst: i64 = 10} serves ticks {
                let a = burst(wire(1))
                let b = burst{max_burst: burst}(wire(2))
                let c = conflate(wire(3))
                let d = if true { burst(wire(4)) } else { conflate(wire(5)) }
                let e = dep::burst(1)
                let f = map(fn(x) => burst(x), [1])
                let g = burst
                ticks = a
            }

            fn ordinary() -> i64 {
                let a = burst(1)
                let b = conflate(2)
                let c = feed(3)
                let d = bind{limit: 4}(5)
                return a + b + c + d
            }

            test check {
                bind handler at "main"
                assert burst(1) == 1
                assert conflate(2) == 2
            }
        """.trimIndent()
        myFixture.configureByText("receiving.hgl", source)

        // Contextual keywords in declaration / bind positions.
        assertContainsElements(coloursAt(source, source.indexOf("feed ticks"), 4), HglColors.CONTEXTUAL_KEYWORD)
        assertContainsElements(coloursAt(source, source.indexOf("channel wire"), 7), HglColors.CONTEXTUAL_KEYWORD)
        assertContainsElements(coloursAt(source, source.indexOf("adaptor handler"), 7), HglColors.CONTEXTUAL_KEYWORD)
        assertContainsElements(coloursAt(source, source.indexOf("serves ticks"), 6), HglColors.CONTEXTUAL_KEYWORD)
        assertContainsElements(coloursAt(source, source.indexOf("bind handler"), 4), HglColors.CONTEXTUAL_KEYWORD)
        assertContainsElements(coloursAt(source, source.indexOf("at \"main\""), 2), HglColors.CONTEXTUAL_KEYWORD)

        // Ordinary declarations/uses of contextual words must NOT get CONTEXTUAL_KEYWORD.
        assertFalse(HglColors.CONTEXTUAL_KEYWORD in coloursAt(source, source.indexOf("fn feed") + 3, 4))
        assertFalse(HglColors.CONTEXTUAL_KEYWORD in coloursAt(source, source.indexOf("fn bind") + 3, 4))
        assertFalse(HglColors.CONTEXTUAL_KEYWORD in coloursAt(source, source.indexOf("let d = bind") + 8, 4))
        assertFalse(HglColors.CONTEXTUAL_KEYWORD in coloursAt(source, source.indexOf("(at: i64)") + 1, 2))

        // Receiving forms inside adaptor body -> CONTEXTUAL_KEYWORD.
        assertContainsElements(coloursAt(source, source.indexOf("burst(wire(1))"), 5), HglColors.CONTEXTUAL_KEYWORD)
        assertContainsElements(coloursAt(source, source.indexOf("burst{max_burst"), 5), HglColors.CONTEXTUAL_KEYWORD)
        assertContainsElements(coloursAt(source, source.indexOf("conflate(wire(3))"), 8), HglColors.CONTEXTUAL_KEYWORD)
        assertContainsElements(coloursAt(source, source.indexOf("burst(wire(4))"), 5), HglColors.CONTEXTUAL_KEYWORD)
        assertContainsElements(coloursAt(source, source.indexOf("conflate(wire(5))"), 8), HglColors.CONTEXTUAL_KEYWORD)

        // Second `burst` in `burst{max_burst: burst}` is an ordinary parameter reference (SVC-16).
        val optionReadOffset = source.indexOf("max_burst: burst") + "max_burst: ".length
        assertFalse(HglColors.CONTEXTUAL_KEYWORD in coloursAt(source, optionReadOffset, 5))
        assertContainsElements(coloursAt(source, optionReadOffset, 5), HglColors.PARAMETER)

        // Qualified `dep::burst`, anonymous `fn(x) => burst(x)`, non-callee `let g = burst`,
        // and calls in `fn ordinary` and `test check` must NOT get CONTEXTUAL_KEYWORD.
        assertFalse(HglColors.CONTEXTUAL_KEYWORD in coloursAt(source, source.indexOf("dep::burst") + 5, 5))
        assertFalse(HglColors.CONTEXTUAL_KEYWORD in coloursAt(source, source.indexOf("=> burst(x)") + 3, 5))
        assertFalse(HglColors.CONTEXTUAL_KEYWORD in coloursAt(source, source.indexOf("let g = burst") + 8, 5))
        assertFalse(HglColors.CONTEXTUAL_KEYWORD in coloursAt(source, source.indexOf("let a = burst(1)") + 8, 5))
        assertFalse(HglColors.CONTEXTUAL_KEYWORD in coloursAt(source, source.indexOf("let b = conflate(2)") + 8, 8))
        assertFalse(HglColors.CONTEXTUAL_KEYWORD in coloursAt(source, source.indexOf("assert burst(1)") + 7, 5))
        assertFalse(HglColors.CONTEXTUAL_KEYWORD in coloursAt(source, source.indexOf("assert conflate(2)") + 7, 8))
    }

    private fun assertNoErrors(file: PsiElement) {
        val errors = PsiTreeUtil.findChildrenOfType(file, PsiErrorElement::class.java).map { it.errorDescription }
        assertEmpty(errors)
    }

    /** `status` after `.status =` is a member name that no channel parameter declares: no target. */
    private fun assertStatusHasNoTarget() {
        val text = myFixture.file.text
        val offset = text.indexOf(".status =") + 1
        assertTrue("no `.status =` in the file", offset > 0)
        val leaf = myFixture.file.findElementAt(offset)
        assertEquals("status", leaf?.text)
        assertInstanceOf(leaf?.parent?.parent, HglMemberName::class.java)
        assertNull(myFixture.file.findReferenceAt(offset + 1)?.resolve())
    }

    /** SVC-10 item 5, SVC-49 item 1: one statement shape; what it is depends on what the name resolves to. */
    fun testStatusAssignmentInAdaptorBodyParsesPlainAndThroughAnAlias() {
        myFixture.addFileToProject(
            "market.hgl",
            """
            module examples.market
            export feed ticks() -> i64
            export channel wire(send: i64) -> i64
            """.trimIndent(),
        )
        val file = myFixture.configureByText(
            "status.hgl",
            """
            module examples.status
            use examples.market as market
            channel wire(send: i64) -> i64
            feed ticks() -> i64

            adaptor plain serves wire {
                wire.status = link(wire.send)
            }
            adaptor qualified serves market::wire {
                market::wire.status = link
            }
            adaptor feed_out serves market::ticks {
                market::ticks = x
            }
            adaptor local_value serves ticks {
                let p = 1
                p.status = 1
            }
            """.trimIndent(),
        )
        assertNoErrors(file)
        // One tree shape: an expression statement with an assignment tail, whatever the name resolves to.
        val statements = PsiTreeUtil.findChildrenOfType(file, HglExpressionStmt::class.java)
            .filter { it.text.contains(" = ") && it.text.contains("status") || it.text == "market::ticks = x" }
        assertEquals(
            listOf("wire.status = link(wire.send)", "market::wire.status = link", "market::ticks = x", "p.status = 1"),
            statements.map { it.text },
        )
        statements.forEach { assertNotNull(it.text, PsiTreeUtil.getChildOfType(it, HglAssignmentTail::class.java)) }
    }

    fun testStatusOfAnAliasQualifiedChannelResolvesToItsDeclaration() {
        myFixture.addFileToProject(
            "market.hgl",
            """
            module examples.market
            export channel wire(send: i64) -> i64
            """.trimIndent(),
        )
        myFixture.configureByText(
            "status.hgl",
            """
            module examples.status
            use examples.market as market
            adaptor qualified serves market::wire {
                market::wi<caret>re.status = link
            }
            """.trimIndent(),
        )
        assertNoErrors(myFixture.file)
        assertEquals("wire", (resolveAtCaret().single() as HglInterfaceDecl).name)
        assertStatusHasNoTarget()
        assertEmpty(myFixture.doHighlighting(HighlightSeverity.ERROR))
    }

    fun testStatusOfServedChannelResolvesToTheChannelAndStatusIsNotUnresolved() {
        val source = """
            module examples.status
            channel wire(send: i64) -> i64
            adaptor plain serves wire {
                wi<caret>re.status = link(wire.send)
            }
        """.trimIndent()
        myFixture.configureByText("status.hgl", source)
        assertNoErrors(myFixture.file)
        assertEquals("wire", (resolveAtCaret().single() as HglInterfaceDecl).name)
        assertStatusHasNoTarget()
        assertEmpty(myFixture.doHighlighting(HighlightSeverity.ERROR))
    }

    /** SVC-50, SVC-51: `publish` takes the structure view, completion and highlighting of the other four kinds. */
    fun testPublishInStructureViewCompletionAndHighlighting() {
        val source = """
            module examples.publish
            struct Event {
                who: str
            }
            export publish audit(event: Event)
            export feed seen() -> i64
            fn publish(x: i64) -> i64 => x
            fn ordinary() -> i64 {
                let publish = 1
                return publish
            }
        """.trimIndent()
        val file = myFixture.configureByText("publish.hgl", source) as HglFile
        assertNoErrors(file)
        assertEquals(
            """
            -publish.hgl
             -Event
              who [: str]
             audit [(event)]
             seen [() -> i64]
             publish [(x) -> i64]
             ordinary [() -> i64]

            """.trimIndent(),
            renderStructure(file),
        )
        val audit = PsiTreeUtil.findChildrenOfType(file, HglInterfaceDecl::class.java).first { it.name == "audit" }
        assertEquals("publish", io.github.hhenson.hgl.structure.HglPresentation.kindOf(audit))
        assertContainsElements(coloursAt(source, source.indexOf("publish audit"), 7), HglColors.CONTEXTUAL_KEYWORD)
        assertFalse(HglColors.CONTEXTUAL_KEYWORD in coloursAt(source, source.indexOf("fn publish") + 3, 7))
        assertFalse(HglColors.CONTEXTUAL_KEYWORD in coloursAt(source, source.indexOf("let publish") + 4, 7))

        assertContainsElements(completionsOf("declare.hgl", "module examples.declare\n<caret>"), "publish")
        assertContainsElements(completionsOf("declare.hgl", "module examples.declare\npubl<caret>"), "publish")
        assertContainsElements(completionsOf("declare_app.hgl", "application examples.declare.live\n<caret>"), "publish")
    }

    /** SVC-51 item 4: a client's call is a statement, and resolves to the declaration as a `request`'s call does. */
    fun testPublishStatementCallResolvesToTheDeclaration() {
        myFixture.addFileToProject(
            "market.hgl",
            """
            module examples.market
            struct Event {
                who: str
            }
            /** Audit trail. */
            export publish audit(event: Event)
            export request ask{timeout: duration = 5s}(req: i64) -> response<i64, i64>
            """.trimIndent(),
        )
        val client = """
            module examples.client
            use examples.market as market
            use examples.market::{Event}
            fn client(event: Event) {
                market::au<caret_plain>dit(event)
                market::au<caret_options>dit{path: "b"}(event)
                market::a<caret_request>sk{timeout: 1s}(1)
            }
        """.trimIndent()
        fun configureAt(marker: String) =
            myFixture.configureByText("client.hgl", client.replace(Regex("<caret_[a-z]+>")) { if (it.value == marker) "<caret>" else "" })

        for (marker in listOf("<caret_plain>", "<caret_options>")) {
            configureAt(marker)
            assertNoErrors(myFixture.file)
            val target = resolveAtCaret().single()
            assertInstanceOf(target, HglInterfaceDecl::class.java)
            assertEquals("audit", (target as HglInterfaceDecl).name)
            val hover = hoverHtmlAtCaret()
            assertTrue(hover, hover.contains("export publish audit(event: Event)"))
            assertTrue(hover, hover.contains("Audit trail."))
        }
        configureAt("<caret_request>")
        assertEquals("ask", (resolveAtCaret().single() as HglInterfaceDecl).name)

        val local = """
            module examples.local
            struct Event {
                who: str
            }
            publish audit(event: Event)
            fn client(event: Event) {
                au<caret>dit(event)
                audit{path: "b"}(event)
            }
        """.trimIndent()
        myFixture.configureByText("local.hgl", local)
        assertNoErrors(myFixture.file)
        assertEquals("audit", (resolveAtCaret().single() as HglInterfaceDecl).name)
    }

    /** SVC-52: `audit.event` reads the member the parameter's name gives; it is not unresolved and nothing else completes. */
    fun testPublishMemberByTheParametersNameResolvesAndCompletes() {
        val source = """
            module examples.journal
            struct Event {
                who: str
            }
            publish audit(event: Event)
            export feed seen() -> i64
            fn count_of(events: dict<requestor_id, Event>) -> i64 { /* body left out */ }
            adaptor journal serves audit, seen {
                seen = count_of(audit.ev<caret>ent)
            }
        """.trimIndent()
        myFixture.configureByText("journal.hgl", source)
        assertNoErrors(myFixture.file)
        val target = resolveAtCaret().single()
        assertInstanceOf(target, HglParameter::class.java)
        assertEquals("event", (target as HglParameter).name)
        assertInstanceOf(target.parent, HglFunctionSignature::class.java)
        val owner = target.parent.parent
        assertInstanceOf(owner, HglInterfaceDecl::class.java)
        assertEquals("audit", (owner as HglInterfaceDecl).name)
        assertEmpty(myFixture.doHighlighting(HighlightSeverity.ERROR))

        assertEquals(listOf("event"), completionsOf("journal.hgl", source.replace("audit.ev<caret>ent", "audit.<caret>")))

        // Through an alias: the member of an alias-qualified publish.
        myFixture.addFileToProject("market.hgl", "module examples.market\nexport publish audit(event: i64)\n")
        val aliased = """
            module examples.aliased
            use examples.market as market
            export feed seen() -> i64
            adaptor journal serves market::audit, seen {
                seen = count(market::audit.ev<caret>ent)
            }
        """.trimIndent()
        myFixture.configureByText("aliased.hgl", aliased)
        val aliasedTarget = resolveAtCaret().single() as HglParameter
        assertEquals("event", aliasedTarget.name)
        assertEquals("audit", (aliasedTarget.parent.parent as HglInterfaceDecl).name)
        assertEquals(listOf("event"), completionsOf("aliased.hgl", aliased.replace("audit.ev<caret>ent", "audit.<caret>")))
    }

    /** SVC-10 item 3, SVC-52: only the adaptor that serves a `publish` has the member; a client or another adaptor has none. */
    fun testPublishMemberIsOfferedOnlyInAnAdaptorThatServesIt() {
        val source = """
            module examples.scoped
            publish audit(event: i64)
            export feed seen() -> i64
            export feed other() -> i64
            fn client(x: i64) {
                audit.<caret>
            }
            adaptor elsewhere serves other {
                other = audit.event
            }
            adaptor journal serves audit, seen {
                seen = audit.event
            }
        """.trimIndent()
        assertEquals(emptyList<String>(), completionsOf("scoped.hgl", source).filter { it == "event" })

        val adaptorOnly = source.replace("audit.<caret>", "audit.event").replace("other = audit.event", "other = audit.<caret>")
        assertEquals(emptyList<String>(), completionsOf("scoped.hgl", adaptorOnly).filter { it == "event" })

        for ((marker, served) in listOf("audit.event" to "client", "other = audit.event" to "other adaptor")) {
            val plain = source.replace("audit.<caret>", "audit.event")
            val offset = plain.indexOf(marker) + marker.length - "event".length
            myFixture.configureByText("scoped.hgl", plain)
            assertNull(served, myFixture.file.findReferenceAt(offset + 1)?.resolve())
        }
        // The serving adaptor still resolves it.
        val inServing = source.replace("audit.<caret>", "audit.event").replace("seen = audit.event", "seen = audit.ev<caret>ent")
        myFixture.configureByText("scoped.hgl", inServing)
        assertEquals("event", (resolveAtCaret().single() as HglParameter).name)
    }

    fun testBreadcrumbsForAdaptor() {
        val source = """
            module demo.crumbs
            export feed ticks() -> i64
            export adaptor handler serves ticks {
                ti<caret>cks = 1
            }
        """.trimIndent()
        myFixture.configureByText("crumbs.hgl", source)
        val crumbs = myFixture.breadcrumbsAtCaret
        assertEquals(listOf("handler"), crumbs.map { it.text })
        assertEquals(listOf("adaptor handler serves ticks"), crumbs.map { it.tooltip })
    }
}
