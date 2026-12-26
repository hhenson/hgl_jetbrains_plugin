package io.github.hhenson.hgl

import com.intellij.ide.structureView.StructureViewTreeElement
import com.intellij.lang.LanguageStructureViewBuilder
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.refactoring.BaseRefactoringProcessor.ConflictsInTestsException
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.util.IncorrectOperationException
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.tree.TreeUtil
import io.github.hhenson.hgl.highlighting.HglColors
import io.github.hhenson.hgl.psi.HglOperatorDecl
import io.github.hhenson.hgl.psi.HglFile
import io.github.hhenson.hgl.psi.HglFunctionDecl
import io.github.hhenson.hgl.psi.HglImportItem
import io.github.hhenson.hgl.psi.HglLocalDecl
import io.github.hhenson.hgl.psi.HglNamedElement
import io.github.hhenson.hgl.psi.HglParameter
import io.github.hhenson.hgl.psi.HglStateDecl
import io.github.hhenson.hgl.psi.HglStructDecl
import io.github.hhenson.hgl.psi.HglUseAlias
import io.github.hhenson.hgl.structure.HglStructureViewModel
import javax.swing.JTree

/**
 * End-to-end checks in a headless IDE: the plugin descriptor loads, the
 * parser definition, references, module index, completion, annotator and
 * structure view are wired, and they behave as docs/design.md says.
 */
class HglPlatformTest : HglEditorFixture() {

    fun testDocumentationAtDeclarationAndReference() {
        myFixture.configureByText("docs.hgl", """
            module docs
            /**
            Preserve α and <tag>.

            Args:
                value: Input.

            Notes:
                .. math::

                    y = x
            */
            fn keep(value: i64) -> i64 => value
            fn consume(value: i64) -> i64 => ke<caret>ep(value)
        """.trimIndent())
        val target = resolveAtCaret().single()
        val text = io.github.hhenson.hgl.documentation.HglDocumentation.attached(target)
        assertNotNull(text)
        assertTrue(text!!.contains("        y = x"))
        val html = io.github.hhenson.hgl.documentation.HglDocumentation.html(target)!!
        assertTrue(html.contains("&lt;tag&gt;"))
        assertFalse(html.contains("<tag>"))
        assertTrue(com.intellij.platform.backend.documentation.DocumentationTargetProvider.EP_NAME.extensionList
            .any { it is io.github.hhenson.hgl.documentation.HglDocumentationTargetProvider })
        val provider = io.github.hhenson.hgl.documentation.HglDocumentationTargetProvider()
        val targets = provider.documentationTargets(myFixture.file, myFixture.caretOffset)
        assertEquals(1, targets.size)
        assertNotNull(targets.single().computeDocumentation())
        assertNotNull(targets.single().createPointer().dereference())
    }

    fun testDocumentationPreservesMultibyteLeadingText() {
        myFixture.configureByText("docs.hgl", "module docs\n/**\n a\n　b\n*/\nfn f() {}")
        val function = com.intellij.psi.util.PsiTreeUtil.findChildOfType(myFixture.file, HglFunctionDecl::class.java)!!
        assertEquals(" a\n　b", io.github.hhenson.hgl.documentation.HglDocumentation.attached(function))
    }

    fun testDocumentationOnDeclarationNames() {
        for (declaration in listOf(
            "fn na<caret>me(value: i64) -> i64 => value",
            "native fn na<caret>me(value: i64) -> i64",
            "operator na<caret>me(value: i64) -> i64",
            "struct Na<caret>me { value: i64 }",
            "test na<caret>me {}",
            "struct Outer {\n/** Field. */\nna<caret>me: i64\n}",
        )) {
            myFixture.configureByText("docs.hgl", "module docs\n/** Declaration. */\n$declaration\n")
            val targets = io.github.hhenson.hgl.documentation.HglDocumentationTargetProvider()
                .documentationTargets(myFixture.file, myFixture.caretOffset)
            assertEquals(declaration, 1, targets.size)
            assertNotNull(targets.single().computeDocumentation())
        }
    }

    fun testDocumentationDoesNotFallBackFromDeclarationBodies() {
        for (declaration in listOf(
            "fn f() => mis<caret>sing()",
            "fn f() => <caret>42",
            "test example {\nmis<caret>sing()\n}",
        )) {
            myFixture.configureByText("docs.hgl", "module docs\n/** Enclosing declaration. */\n$declaration\n")
            val targets = io.github.hhenson.hgl.documentation.HglDocumentationTargetProvider()
                .documentationTargets(myFixture.file, myFixture.caretOffset)
            assertTrue(declaration, targets.isEmpty())
        }
    }

    fun testDocumentationOnModuleDeclaration() {
        myFixture.configureByText("docs.hgl", "/** Module. */\nmodule do<caret>cs\n")
        val targets = io.github.hhenson.hgl.documentation.HglDocumentationTargetProvider()
            .documentationTargets(myFixture.file, myFixture.caretOffset)
        assertEquals(1, targets.size)
        assertNotNull(targets.single().computeDocumentation())
    }

    fun testModuleDocumentationFromAnImport() {
        myFixture.addFileToProject("foo/bar.hgl", "/** Module overview. */\nmodule foo.bar\n")
        myFixture.configureByText("consumer.hgl", "module consumer\nuse foo.b<caret>ar\n")
        assertTrue(resolveAtCaret().single() is HglFile)
        val targets = io.github.hhenson.hgl.documentation.HglDocumentationTargetProvider()
            .documentationTargets(myFixture.file, myFixture.caretOffset)
        assertEquals(1, targets.size)
        assertNotNull(targets.single().computeDocumentation())
        assertNotNull(targets.single().createPointer().dereference())
    }

    fun testOrdinaryCommentsDoNotAttachDocumentation() {
        myFixture.configureByText("docs.hgl", "module docs\n/** Hidden. */\n# barrier\nfn f() {}\n")
        val function = com.intellij.psi.util.PsiTreeUtil.findChildOfType(myFixture.file, HglFunctionDecl::class.java)!!
        assertNull(io.github.hhenson.hgl.documentation.HglDocumentation.attached(function))
    }

    private val marketData = """
        module examples.market_data

        export abstract struct Instrument {
            symbol: str
        }

        export struct Quote {
            bid: f64
            ask: f64
        }

        export fn spread(quote: atomic<Quote>) -> f64 => quote.ask - quote.bid
    """.trimIndent()

    private fun resolveAtCaret(): List<PsiElement> {
        val reference = myFixture.file.findReferenceAt(myFixture.caretOffset)
            ?: error("no reference at caret")
        return (reference as PsiPolyVariantReference).multiResolve(false).mapNotNull { it.element }
    }

    fun testConfigurationAndLoopBindingsResolveWhereVisible() {
        fun target(code: String): PsiElement {
            myFixture.configureByText("scope.hgl", "module scopes\n$code")
            return resolveAtCaret().single()
        }
        assertTrue(target("fn scale{places: i64}(x: i64) => x * pla<caret>ces") is io.github.hhenson.hgl.psi.HglConfigurationParameter)
        assertTrue(target("operator apply<...Ps, const key: str>(f: fn(...{Ps}), args: ...{Ps for f without <caret>key})") is io.github.hhenson.hgl.psi.HglGenericParameter)
        assertTrue(target("fn loop(items: list<i64>) => [for k in items: <caret>k]") is io.github.hhenson.hgl.psi.HglForBinding)
        assertTrue(target("fn loop(k: list<i64>) => [for k in <caret>k: k]") is HglParameter)
        assertTrue(target("operator f<...Ps>(x: ...{Ps}) requires any k in arg_keys(Ps) { Ps[<caret>k] == i64 }") is io.github.hhenson.hgl.psi.HglForBinding)
        assertTrue(target("fn packed<R, ...Ps>(f: fn(...{Ps}) -> R, args: ...{Ps}) -> R => f(...{for arg in arg_keys(Ps): args[<caret>arg]})") is io.github.hhenson.hgl.psi.HglForBinding)

        val keyTarget = target("const fn doubled_dict(prices: dict<str, f64>) -> list<f64> =>\n    [for key, price in prices: <caret>key]")
        val priceTarget = target("const fn doubled_dict(prices: dict<str, f64>) -> list<f64> =>\n    [for key, price in prices: <caret>price * 2.0]")
        assertTrue(keyTarget is io.github.hhenson.hgl.psi.HglForBinding)
        assertTrue(priceTarget is io.github.hhenson.hgl.psi.HglForBinding)
        assertEquals("key", (keyTarget as HglNamedElement).name)
        assertEquals("price", (priceTarget as HglNamedElement).name)
        assertEquals("loop binding", io.github.hhenson.hgl.structure.HglPresentation.kindOf(keyTarget))
        assertEquals("loop binding", io.github.hhenson.hgl.structure.HglPresentation.kindOf(priceTarget))
        assertTrue(target("const fn shadowed(key: dict<str, f64>, price: f64) -> list<f64> =>\n    [for key, price in <caret>key: price * 2.0]") is HglParameter)
    }

    fun testTwoNameListLoopHighlightingAndRename() {
        val code = """
            module loops
            const fn doubled_dict(prices: dict<str, f64>) -> list<str> =>
                [for key, price in prices: convert<str>(<caret>key) + convert<str>(price)]
        """.trimIndent()
        myFixture.configureByText("loops.hgl", code)
        val highlights = myFixture.doHighlighting(HighlightSeverity.INFORMATION)
        fun coloursAt(offset: Int, length: Int) = highlights
            .filter { it.startOffset == offset && it.endOffset == offset + length }
            .mapNotNull { it.forcedTextAttributesKey }
        val clean = code.replace("<caret>", "")
        val keyDecl = clean.indexOf("key,")
        val priceDecl = clean.indexOf("price in")
        val keyUse = clean.lastIndexOf("key)")
        val priceUse = clean.lastIndexOf("price)")
        assertContainsElements(coloursAt(keyDecl, 3), HglColors.LOCAL_VARIABLE)
        assertContainsElements(coloursAt(priceDecl, 5), HglColors.LOCAL_VARIABLE)
        assertContainsElements(coloursAt(keyUse, 3), HglColors.LOCAL_VARIABLE)
        assertContainsElements(coloursAt(priceUse, 5), HglColors.LOCAL_VARIABLE)

        myFixture.renameElementAtCaret("entry_key")
        assertTrue(myFixture.file.text.contains("[for entry_key, price in prices: convert<str>(entry_key) + convert<str>(price)]"))
    }

    fun testParameterResolves() {
        myFixture.configureByText("a.hgl", "module a\n\nfn f(value: f64) -> f64 => val<caret>ue * 2.0\n")
        val target = resolveAtCaret().single()
        assertTrue(target is HglParameter)
        assertEquals("value", (target as HglNamedElement).name)
    }

    fun testStateAndLocalResolveInsideBlocks() {
        myFixture.configureByText(
            "a.hgl",
            """
            module a

            fn total(a: f64) -> f64 {
                state total: f64 = 0.0
                inject out
                when modified(a) && valid(a) {
                    let scaled = a * 2.0
                    total += sca<caret>led
                    out = total
                }
            }
            """.trimIndent(),
        )
        assertTrue(resolveAtCaret().single() is HglLocalDecl)

        myFixture.configureByText(
            "b.hgl",
            """
            module b

            fn total(a: f64) -> f64 {
                state total: f64 = 0.0
                when modified(a) {
                    tot<caret>al += a
                }
            }
            """.trimIndent(),
        )
        assertTrue(resolveAtCaret().single() is HglStateDecl)
    }

    fun testLocalDeclaredLaterDoesNotResolve() {
        myFixture.configureByText("a.hgl", "module a\n\nfn f() -> f64 {\n    let x = lat<caret>er\n    let later = 1.0\n    x\n}\n")
        assertTrue(resolveAtCaret().isEmpty())
    }

    fun testLocalHidesAnOuterNameAfterItsInitializerAndAcrossSwitchCases() {
        val code = """
            module sample
            const scale: i64 = 2
            const fn example(n: i64) -> i64 {
                switch n {
                    case 0:
                        let scale = scale + 1
                    default:
                        return scale
                }
                return scale
            }
        """.trimIndent()
        fun target(at: String, marked: String): PsiElement {
            myFixture.configureByText("sample.hgl", code.replace(at, marked))
            return resolveAtCaret().single()
        }
        assertInstanceOf(target("= scale +", "= sc<caret>ale +"), io.github.hhenson.hgl.psi.HglConstantDecl::class.java)
        assertInstanceOf(target("return scale\n    }", "return sc<caret>ale\n    }"), HglLocalDecl::class.java)
        assertInstanceOf(target("return scale\n}", "return sc<caret>ale\n}"), HglLocalDecl::class.java)
    }

    fun testCallbackHidesModuleFunctionOnlyInTheBody() {
        val code = """
            module sample
            const fn seed() -> i64 => 7
            const fn apply(seed: const fn(count: i64) -> i64, n: i64 = seed()) -> i64 =>
                seed(count: n)
        """.trimIndent()
        myFixture.configureByText("sample.hgl", code.replace("= seed()", "= se<caret>ed()"))
        assertInstanceOf(resolveAtCaret().single(), HglFunctionDecl::class.java)
        myFixture.configureByText("sample.hgl", code.replace("seed(count:", "se<caret>ed(count:"))
        assertInstanceOf(resolveAtCaret().single(), HglParameter::class.java)

        myFixture.configureByText("sample.hgl",
            "module sample\nstruct Item {}\nfn f(Item: i64, value: I<caret>tem) {}")
        assertInstanceOf(resolveAtCaret().single(), HglStructDecl::class.java)
    }

    fun testReflectedPackAndGenericLawDefaultStillResolveTheCallback() {
        for (declaration in listOf(
            "operator apply<...Ps, ...As>(f: fn(...{Ps}), args: ...{As for <caret>f})",
            "const fn combine<T, const law: bool = associative(<caret>f)>(f: const fn(T, T) -> T) -> bool => law",
        )) {
            myFixture.configureByText("sample.hgl", "module sample\n$declaration")
            assertInstanceOf(resolveAtCaret().single(), HglParameter::class.java)
        }
    }

    fun testHiddenAliasCannotQualifyASourceReference() {
        myFixture.addFileToProject("market_data.hgl", marketData)
        val code = """
            module sample
            use examples.market_data as market
            fn inside(market: i64) => market::spread()
            fn outside() => market::spread()
        """.trimIndent()
        myFixture.configureByText("sample.hgl", code.replace("i64) => market::spread", "i64) => market::spr<caret>ead"))
        assertEmpty(resolveAtCaret())
        myFixture.configureByText("sample.hgl", code.replace("outside() => market::spread", "outside() => market::spr<caret>ead"))
        assertInstanceOf(resolveAtCaret().single(), HglFunctionDecl::class.java)
    }

    fun testLocalCompletionAndNavigationPreferTheBindingOverImportAndPrelude() {
        myFixture.addFileToProject("library.hgl", "module library\nexport const selected: i64 = 1")
        myFixture.addFileToProject("core.hgl", "module core\nexport const fallback: i64 = 2")
        val source = """
            module sample
            use library::{selected}
            const fn read() -> i64 {
                let selected = 3
                let fallback = 4
                return selected + fallback
            }
        """.trimIndent()
        for (name in listOf("selected", "fallback")) {
            myFixture.configureByText("sample.hgl", source.replace("return selected + fallback",
                "return " + "selected + fallback".replace(name, "<caret>$name")))
            val local = resolveAtCaret().single()
            assertInstanceOf(local, HglLocalDecl::class.java)
            val reference = myFixture.file.findReferenceAt(myFixture.caretOffset)!!
            val variant = reference.variants.filterIsInstance<com.intellij.codeInsight.lookup.LookupElement>()
                .single { it.lookupString == name }
            assertEquals(local, variant.psiElement)
        }
    }

    fun testOverloadsResolveToEveryCandidate() {
        myFixture.configureByText(
            "a.hgl",
            """
            module a

            operator len<T>(value: list<T>) -> i64
            impl fn len(value: list<f64>) -> i64 => 1
            impl fn len(value: list<str>) -> i64 => 1

            fn use_it(v: list<f64>) -> i64 => le<caret>n(v)
            """.trimIndent(),
        )
        assertEquals(3, resolveAtCaret().size)
    }

    fun testImportResolvesAcrossModules() {
        myFixture.addFileToProject("market_data.hgl", marketData)
        myFixture.configureByText(
            "book.hgl",
            """
            module examples.instrument_book

            use examples.market_data::{Quote}

            export fn mid(quote: atomic<Quo<caret>te>) -> f64 => (quote.bid + quote.ask) / 2.0
            """.trimIndent(),
        )
        val target = resolveAtCaret().single()
        assertTrue("expected the struct, got $target", target is HglStructDecl)
        assertEquals("market_data.hgl", target.containingFile.name)
    }

    fun testImportItemItselfResolvesToTheExport() {
        myFixture.addFileToProject("market_data.hgl", marketData)
        myFixture.configureByText("book.hgl", "module b\n\nuse examples.market_data::{spr<caret>ead}\n")
        val item = myFixture.file.findElementAt(myFixture.caretOffset)?.parent?.parent
        assertTrue("expected an import item, got $item", item is HglImportItem)
        val target = resolveAtCaret().single()
        assertTrue(target is HglFunctionDecl)
    }

    fun testRenameImportAliasInTypeAndValueReferences() {
        val library = myFixture.addFileToProject("market_data.hgl", marketData)
        myFixture.addFileToProject("core.hgl", "module core\nconst prices: i64 = 0")
        val otherSource = """
            module book part other
            use examples.market_data as market
            fn other(q: market::Quote) => market::spread(q)
        """.trimIndent()
        val other = myFixture.addFileToProject("other.hgl", otherSource)
        fun source(alias: String) = """
            module book
            use examples.market_data as $alias
            fn read(q: $alias::Quote) => $alias::spread(q)
            fn unrelated(prices: i64) => prices
        """.trimIndent()
        myFixture.configureByText("book.hgl", source("market").replace("as market", "as mar<caret>ket"))
        val alias = myFixture.elementAtCaret
        assertInstanceOf(alias, HglUseAlias::class.java)
        assertEquals(2, myFixture.findUsages(alias).size)

        myFixture.renameElementAtCaret("prices")
        myFixture.checkResult(source("prices"))
        assertEquals(otherSource, other.text)

        val file = myFixture.file as HglFile
        val renamedAlias = file.useDecls.single().useAlias!!
        val highlights = myFixture.doHighlighting(HighlightSeverity.INFORMATION)
        for ((export, colour) in mapOf("Quote" to HglColors.STRUCT_REFERENCE, "spread" to HglColors.FUNCTION_CALL)) {
            val qualifierOffset = file.text.indexOf("prices::$export")
            val exportOffset = qualifierOffset + "prices::".length
            assertEquals(renamedAlias, file.findReferenceAt(qualifierOffset)?.resolve())
            val reference = file.findReferenceAt(exportOffset) as PsiPolyVariantReference
            val target = reference.multiResolve(false).single().element as HglNamedElement
            assertEquals(export, target.name)
            assertEquals(library, target.containingFile)
            assertTrue(highlights.any { it.startOffset == qualifierOffset && it.forcedTextAttributesKey == HglColors.MODULE_PATH })
            assertTrue(highlights.any { it.startOffset == exportOffset && it.forcedTextAttributesKey == colour })
        }
    }

    fun testRenameImportAliasRejectsPreludeNameEvenWithoutUsages() {
        myFixture.addFileToProject("core_prices.hgl", "module core part pricing\nexport const prices: i64 = 0")
        myFixture.addFileToProject("library.hgl", "module library\nexport const tick: i64 = 1")
        for (body in listOf("", "\nconst fn read() -> i64 => market::tick")) {
            val source = "module book\nuse library as mar<caret>ket$body"
            myFixture.configureByText("book.hgl", source)
            val conflict = org.junit.Assert.assertThrows(ConflictsInTestsException::class.java) {
                myFixture.renameElementAtCaret("prices")
            }
            assertEquals("'prices' is already bound at the declaration of import alias 'market'.", conflict.message)
            myFixture.checkResult(source.replace("<caret>", ""))
        }
    }

    fun testRenameImportAliasReportsShadowingBeforeEditingAnyUse() {
        myFixture.addFileToProject("library.hgl", "module library\nexport const tick: i64 = 1")
        val source = """
            module book
            use library as mar<caret>ket
            const fn first() -> i64 => market::tick
            const fn read(prices: i64) -> i64 => market::tick + prices
        """.trimIndent()
        myFixture.configureByText("book.hgl", source)
        val conflict = org.junit.Assert.assertThrows(ConflictsInTestsException::class.java) {
            myFixture.renameElementAtCaret("prices")
        }
        assertEquals("Renaming 'market' to 'prices' conflicts with the parameter 'prices' at this use.", conflict.message)
        myFixture.checkResult(source.replace("<caret>", ""))
    }

    fun testModulePathResolvesToTheFile() {
        myFixture.addFileToProject("market_data.hgl", marketData)
        myFixture.configureByText("book.hgl", "module b\n\nuse examples.mark<caret>et_data::{Quote}\n")
        val target = resolveAtCaret().single()
        assertEquals("market_data.hgl", target.containingFile.name)
    }

    fun testPrivateConstantResolvesAcrossPartsAndImportsStayFileLocal() {
        myFixture.addFileToProject("config.hgl", "module demo part config\nuse remote::{foreign}\nconst limit: i64 = 4\n")
        myFixture.configureByText("main.hgl", "module demo\nfn read() -> i64 => li<caret>mit\n")
        assertEquals("config.hgl", resolveAtCaret().single().containingFile.name)
        myFixture.configureByText("main.hgl", "module demo\nfn read() -> i64 => fo<caret>reign\n")
        assertEmpty(resolveAtCaret())
    }

    fun testCorePreludeExposesExportsAndOperators() {
        myFixture.addFileToProject("core.hgl", "module core\nconst hidden: i64 = 2\n")
        myFixture.addFileToProject("core_native.hgl", """
            module core part native_ops
            export native fn snapshot(input: endpoint<i64>) -> i64
            export operator plus(a: i64, b: i64) -> i64
        """.trimIndent())
        for (name in listOf("sn<caret>apshot", "pl<caret>us", "hi<caret>dden")) {
            myFixture.configureByText("user.hgl", "module user\nfn read() => $name\n")
            val targets = resolveAtCaret()
            if (name.startsWith("hi")) assertEmpty(targets)
            else assertEquals("core_native.hgl", targets.single().containingFile.name)
        }
    }

    fun testHelpersAreSharedOnlyWithinTheModuleTestScope() {
        myFixture.addFileToProject("helpers.hgl", "module suite part helpers\ntest { fn helper() -> bool => true }\n")
        myFixture.configureByText("checks.hgl", "module suite\ntest check { assert hel<caret>per() }\n")
        assertEquals("helpers.hgl", resolveAtCaret().single().containingFile.name)
        myFixture.configureByText("checks.hgl", "module suite\nfn live() -> bool => hel<caret>per()\n")
        assertEmpty(resolveAtCaret())
    }

    fun testOperatorCandidatesFollowTheirBindingAcrossTestModuleParts() {
        myFixture.addFileToProject("api.hgl", """
            module api
            export operator score<T>(x: T) -> i64
            impl const fn score(x: i64) -> i64 => x
        """.trimIndent())
        myFixture.addFileToProject("other.hgl", "module other\nexport operator score<T>(x: T) -> i64")
        myFixture.addFileToProject("scores.hgl", """
            module suite part scores
            use api::{score}
            test {
                test contribute {
                    struct Ticket { paid: bool }
                    impl const fn score(x: bool) -> i64 => if x { 7 } else { 0 }
                    assert score(Ticket(paid: true).paid) == 7
                }
            }
        """.trimIndent())
        myFixture.addFileToProject("other_scores.hgl", """
            module suite part other_scores
            use other::{score}
            test contribute_other {
                impl const fn score(x: str) -> i64 => 1
                assert score("one") == 1
            }
        """.trimIndent())
        fun targets(module: String, use: String, source: String): List<String> {
            myFixture.configureByText("checks.hgl", "module $module\nuse $use\n$source")
            return resolveAtCaret().map { it.containingFile.name }.sorted()
        }
        val shared = listOf("api.hgl", "scores.hgl")
        assertEquals(shared, targets("suite", "api::{score}", "test sibling { assert sc<caret>ore(true) == 7 }"))
        assertEquals(shared, targets("suite", "api as a", "test { fn helper() => a::sc<caret>ore(true) }"))
        assertEquals(listOf("other.hgl", "other_scores.hgl"),
            targets("suite", "other::{score}", "integration_test t { assert sc<caret>ore(\"one\") == 1 }"))
        assertEquals(listOf("api.hgl"), targets("suite", "api::{score}", "fn published() => sc<caret>ore(1)"))
        assertEquals(listOf("api.hgl"), targets("consumer", "api::{score}", "test t { assert sc<caret>ore(1) == 1 }"))
        assertEmpty(targets("suite", "api::{score}", "test t { let x = Tic<caret>ket(paid: true) }"))
    }

    fun testAnApplicationIsNotAnImportableModule() {
        myFixture.addFileToProject("app.hgl", "/*\nmodule phantom\n*/\napplication demo.app\nrun work()\n")
        myFixture.configureByText("consumer.hgl", "module client\nuse demo.a<caret>pp as app\n")
        assertEmpty(resolveAtCaret())
        myFixture.configureByText("consumer.hgl", "module client\nuse phan<caret>tom as ghost\n")
        assertEmpty(resolveAtCaret())
    }

    /** GEN-10 (#71): the pack after `...` among type arguments is the declaration's type pack. */
    fun testTypePackExpansionResolvesAndRenames() {
        val source = "module packs\nstruct Pair<A, B> { first: A }\n" +
            "const fn echo<...Ts>(value: tuple<...Ts>) -> tuple<str, ...Ts> {\n" +
            "    let pair: Pair<...Ts>? = null\n    return echo<...Ts>(value)\n}\n"
        for (marked in listOf("tuple<...<caret>Ts>)", "Pair<...<caret>Ts>?", "echo<...<caret>Ts>(value)")) {
            myFixture.configureByText("packs.hgl", source.replaceFirst(marked.replace("<caret>", ""), marked))
            assertEquals("Ts", (resolveAtCaret().single() as io.github.hhenson.hgl.psi.HglGenericParameter).name)
        }
        myFixture.renameElementAtCaret("Vs")
        myFixture.checkResult(source.replace("Ts", "Vs"))
    }

    fun testRenameParameter() {
        myFixture.configureByText("a.hgl", "module a\n\nfn f(value: f64) -> f64 => val<caret>ue * 2.0\n")
        myFixture.renameElementAtCaret("price")
        myFixture.checkResult("module a\n\nfn f(price: f64) -> f64 => price * 2.0\n")
    }

    fun testRenameRejectsDottedIdentifierBeforeMutation() {
        assertRenameRejected("new.name")
    }

    fun testRenameRejectsReservedIdentifierBeforeMutation() {
        assertRenameRejected("fn")
    }

    private fun assertRenameRejected(newName: String) {
        val source = "module a\n\nfn f(value: f64) -> f64 => val<caret>ue * 2.0\n"
        myFixture.configureByText("a.hgl", source)
        val exception = org.junit.Assert.assertThrows(RuntimeException::class.java) {
            myFixture.renameElementAtCaret(newName)
        }
        val cause = assertInstanceOf(exception.cause, IncorrectOperationException::class.java)
        assertEquals("Invalid HGL identifier: $newName", cause.message)
        myFixture.checkResult(source.replace("<caret>", ""))
    }

    fun testFindUsages() {
        myFixture.configureByText(
            "a.hgl",
            """
            module a

            fn mid<caret>point(a: f64, b: f64) -> f64 => (a + b) / 2.0

            export fn twice(a: f64) -> f64 => midpoint(a, a) + midpoint(a, a)

            test t {
                assert eval midpoint(a: [1.0], b: [2.0]) == [1.5]
            }
            """.trimIndent(),
        )
        val declaration = myFixture.elementAtCaret
        assertTrue(declaration is HglFunctionDecl)
        assertEquals(3, myFixture.findUsages(declaration).size)
    }

    fun testCompletionOffersKeywordsAndNamesInScope() {
        myFixture.configureByText(
            "a.hgl",
            """
            module a

            fn helper(x: f64) -> f64 => x

            fn f(price: f64) -> f64 {
                let scaled = price * 2.0
                <caret>
            }
            """.trimIndent(),
        )
        myFixture.completeBasic()
        val strings = myFixture.lookupElementStrings ?: emptyList()
        assertTrue("got $strings", strings.containsAll(listOf("price", "helper", "scaled", "return", "let", "when")))
    }

    private fun completionsInModule(body: String): List<String> {
        myFixture.configureByText("arrow.hgl", "module arrow\n$body")
        myFixture.completeBasic()
        return myFixture.lookupElementStrings.orEmpty()
    }

    fun testRaisesCompletionAtTheStartOfAnAssertion() {
        assertContainsElements(completionsInModule("test t { assert /* check */ <caret> }"), "raises", "eval", "true")
        val statement = completionsInModule("test t { <caret> }")
        assertContainsElements(statement, "switch", "assert")
        assertDoesntContain(statement, "raises")
        assertDoesntContain(completionsInModule("test t { assert true == <caret> }"), "raises")
    }

    fun testCategoryCompletionIsLimitedToMembership() {
        fun suggestions(constraint: String) =
            completionsInModule("const fn f<T>(x: T) -> T requires $constraint => x")

        assertContainsElements(suggestions("T in /* category */ <caret>"), "struct", "abstract struct", "enum", "i64")
        for (constraint in listOf("T is <caret>", "T == <caret>", "T in {<caret>}", "<caret> in {T}")) {
            val names = suggestions(constraint)
            assertContainsElements(names, "i64")
            assertDoesntContain(names, "struct", "abstract struct", "enum")
        }
    }

    fun testArrowExpressionStartersAndNames() {
        val names = completionsInModule("""
            fn helper(x: str) -> str => x
            fn render(value: str) -> str => <caret>
        """.trimIndent())
        assertContainsElements(names, "if", "fn", "true", "false", "null", "delta", "error",
            "value", "helper")
        assertDoesntContain(names, "module", "integration_test", "operator", "native", "export", "struct", "requires",
            "const", "eval", "run", "str", "list", "i64", "let", "return", "bytes", "any")
    }

    fun testTextConversionCompletion() {
        val operand = completionsInModule("const fn text(x: i64) -> str { return <caret> }")
        assertContainsElements(operand, "error", "x")
        assertDoesntContain(operand, "str", "bytes", "any")
        assertDoesntContain(completionsInModule("test text { <caret> }"), "str")
        val call = "const fn text(x: i64) -> str => convert<<caret>>(x)"
        assertContainsElements(completionsInModule(call), "str")
        myFixture.addFileToProject("core.hgl", java.io.File("src/test/testData/parser/core/hgl_core_core.hgl").readText())
        assertContainsElements(completionsInModule(call), "str")
        assertContainsElements(completionsInModule("const fn text(x: i64) -> str => <caret>"), "convert")
    }

    fun testArrowCompletionWithTypedPrefix() {
        val names = completionsInModule("fn f(truth: bool) -> bool => tr<caret>")
        assertContainsElements(names, "true", "truth")
    }

    fun testArrowCompletionInsideImplementationAndAnonymousFunction() {
        val operand = completionsInModule("impl fn echo(input: i64) -> i64 => # on the next line\n input + <caret>")
        assertContainsElements(operand, "if", "null", "input", "type")
        assertDoesntContain(operand, "module", "return", "i64")

        val argument = completionsInModule("""
            fn apply_one(x: i64) -> i64 => x
            fn outer(value: i64) -> i64 {
                let apply = fn(x: i64) => apply_one(<caret>)
                return apply(value)
            }
        """.trimIndent())
        assertContainsElements(argument, "if", "false", "x", "value", "apply_one")
        assertDoesntContain(argument, "let", "return", "state", "eval", "list")
    }

    fun testArrowCompletionRespectsNestedAndFollowingContexts() {
        assertContainsElements(completionsInModule("fn f(x: i64) -> i64 => if true { <caret> }"), "let", "return")
        assertContainsElements(completionsInModule("fn f(x: i64) -> i64 => delta<<caret>>(x)"), "i64", "list")
        assertContainsElements(completionsInModule("fn f() -> i64 => 1\n<caret>"), "module", "operator")
        val field = completionsInModule("fn f(x: i64) -> i64 => x.<caret>")
        assertDoesntContain(field, "if", "null", "module")
    }

    fun testArrowCompletionInTestBodies() {
        val unit = completionsInModule("test replay { let probe = fn() => <caret> }")
        assertContainsElements(unit, "eval", "if")
        assertDoesntContain(unit, "run", "return")
        val integration = completionsInModule("integration_test live { let probe = fn() => <caret> }")
        assertContainsElements(integration, "run", "eval", "if")
        assertDoesntContain(integration, "return")
    }

    fun testIntegrationTestCompletion() {
        fun suggestions(source: String): List<String> {
            myFixture.configureByText("live.hgl", source)
            myFixture.completeBasic()
            return myFixture.lookupElementStrings.orEmpty()
        }
        assertContainsElements(suggestions("module live\n<caret>"), "test", "integration_test")
        assertContainsElements(suggestions("module live\n@<caret>"), "timeout", "suppress_warning")
        assertContainsElements(suggestions("module live\nintegration_test pulses { <caret> }"), "run", "assert")
    }

    /** CTRL-13: the brace directly after `if` offers the option's name; a body does not. */
    fun testIfOptionCompletion() {
        fun lookups(body: String): List<String> {
            myFixture.configureByText("option.hgl", "module option\nfn f(side: bool) { $body }")
            myFixture.completeBasic()
            // A single match is inserted without a lookup.
            return myFixture.lookupElementStrings ?: listOf(myFixture.file.text)
        }
        assertTrue(lookups("if{<caret>}").any { "tick_on_change" in it })
        assertFalse(lookups("if side {<caret>}").any { "tick_on_change" in it })
    }

    fun testDictionaryKeysUsesOperatorHighlightingAndResolvesToCore() {
        val source = "module prices\nfn watched(book: dict<str, i64>) -> set<str> => ke<caret>ys(book)"
        fun checkCall() {
            myFixture.configureByText("prices.hgl", source)
            val start = myFixture.file.text.indexOf("keys(book)")
            val colours = myFixture.doHighlighting(HighlightSeverity.INFORMATION)
                .filter { it.startOffset == start && it.endOffset == start + "keys".length }
                .map { it.forcedTextAttributesKey }
            assertContainsElements(colours, HglColors.FUNCTION_CALL)
            assertFalse(HglColors.INTRINSIC in colours)
        }
        checkCall()
        val core = java.io.File("src/test/testData/parser/core/hgl_native_key_sets.hgl")
        myFixture.addFileToProject("key_sets.hgl", core.readText())
        checkCall()
        val operator = resolveAtCaret().filterIsInstance<HglOperatorDecl>().single()
        assertEquals("key_sets.hgl", operator.containingFile.name)
    }

    fun testCollectionLenHasAndRemoveResolveCompleteHighlightAndHaveNoErrors() {
        // Without core sources, unresolved `len` is not highlighted as an intrinsic; neither are removed legacy names.
        val unresolved = """
            module unresolved
            const fn check(limits: dict<str, i64>) -> i64 {
                let n = len
                let legacy = (key_set, elements, values, type_at, fields, has_fields, field_type)
                return len(limits)
            }
        """.trimIndent()
        myFixture.configureByText("unresolved.hgl", unresolved)
        val unresolvedHighlights = myFixture.doHighlighting(HighlightSeverity.INFORMATION)
        fun unresolvedColours(name: String, start: Int) = unresolvedHighlights
            .filter { it.startOffset == start && it.endOffset == start + name.length }
            .map { it.forcedTextAttributesKey }
        assertFalse(HglColors.INTRINSIC in unresolvedColours("len", unresolved.indexOf("= len") + 2))
        val bareCallColours = unresolvedColours("len", unresolved.indexOf("len(limits)"))
        assertContainsElements(bareCallColours, HglColors.FUNCTION_CALL)
        assertFalse(HglColors.INTRINSIC in bareCallColours)
        for (name in listOf("key_set", "elements", "values", "type_at", "fields", "has_fields", "field_type")) {
            assertFalse("$name should not get intrinsic colour", HglColors.INTRINSIC in unresolvedColours(name, unresolved.indexOf(name)))
        }

        // With pinned core sources, `len`, `has` (dict and set) and `remove` resolve, complete, highlight as
        // core operators and report no errors.
        myFixture.addFileToProject("core/core.hgl", java.io.File("src/test/testData/parser/core/hgl_core_core.hgl").readText())
        myFixture.addFileToProject(
            "core/collection_operations.hgl",
            java.io.File("src/test/testData/parser/core/hgl_native_collection_operations.hgl").readText(),
        )
        val body = """
            module collections
            const fn check(var limits: dict<str, i64>, holidays: set<date>, day: date) -> bool {
                let count = len(limits)
                let present = has(limits, "bid")
                let holiday = has(holidays, day)
                remove(limits, "bid")
                return count >= 0 && present && holiday
            }
        """.trimIndent()
        myFixture.configureByText("collections.hgl", body)
        val errors = myFixture.doHighlighting().filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("unexpected errors: $errors", errors.isEmpty())
        val lenStart = body.indexOf("len(limits)")
        val lenColours = myFixture.doHighlighting(HighlightSeverity.INFORMATION)
            .filter { it.startOffset == lenStart && it.endOffset == lenStart + "len".length }
            .map { it.forcedTextAttributesKey }
        assertContainsElements(lenColours, HglColors.FUNCTION_CALL)
        assertFalse(HglColors.INTRINSIC in lenColours)

        for ((call, marked, fileName) in listOf(
            Triple("len(limits)", "le<caret>n(limits)", "collection_operations.hgl"),
            Triple("""has(limits, "bid")""", """ha<caret>s(limits, "bid")""", "core.hgl"),
            Triple("has(holidays, day)", "ha<caret>s(holidays, day)", "core.hgl"),
            Triple("""remove(limits, "bid")""", """re<caret>move(limits, "bid")""", "collection_operations.hgl"),
        )) {
            myFixture.configureByText("collections.hgl", body.replace(call, marked))
            val target = resolveAtCaret().filterIsInstance<HglOperatorDecl>().single()
            assertEquals(call, fileName, target.containingFile.name)
        }

        val completed = completionsInModule("const fn check(var limits: dict<str, i64>) {\n    <caret>\n}")
        assertContainsElements(completed, "len", "has", "remove")
    }

    fun testPreludeIntrinsicFallbackAppliesToUnqualifiedCalls() {
        myFixture.addFileToProject("other.hgl", "module other\nexport const fn identity(x: i64) -> i64 => x")
        val source = """
            module consumer
            use other as dep
            fn bare(x: i64) -> datetime? => last_modified(x)
            fn qualified(x: i64) -> datetime? => dep::last_modified(x)
        """.trimIndent()
        myFixture.configureByText("consumer.hgl", source)
        val highlights = myFixture.doHighlighting(HighlightSeverity.INFORMATION)
        val name = "last_modified"
        fun coloursAt(start: Int) = highlights
            .filter { it.startOffset == start && it.endOffset == start + name.length }
            .map { it.forcedTextAttributesKey }

        assertContainsElements(coloursAt(source.indexOf(name)), HglColors.INTRINSIC)
        val qualifiedColours = coloursAt(source.lastIndexOf(name))
        assertContainsElements(qualifiedColours, HglColors.FUNCTION_CALL)
        assertDoesntContain(qualifiedColours, HglColors.INTRINSIC)
    }

    fun testValidModuleHasNoErrorHighlights() {
        myFixture.configureByText("a.hgl", marketData)
        val errors = myFixture.doHighlighting().filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("unexpected errors: $errors", errors.isEmpty())
    }

    fun testBrokenModuleHasErrorHighlightOnItsLine() {
        myFixture.configureByText("a.hgl", "module a\n\nfn f(value: f64) -> f64 {\n    let x = )\n    value\n}\n\nfn g() -> i64 => 1\n")
        val errors = myFixture.doHighlighting().filter { it.severity == HighlightSeverity.ERROR }
        assertEquals("expected exactly one error, got $errors", 1, errors.size)
        val line = myFixture.editor.document.getLineNumber(errors.single().startOffset)
        assertEquals(3, line)
    }

    fun testStructureView() {
        myFixture.configureByText(
            "a.hgl",
            """
            module examples.structure

            export struct Quote {
                bid: f64
                ask: f64
            }

            operator summarize<T>(window: rolling_window<T, 20>) -> T

            fn midpoint(quote: atomic<Quote>) -> f64 => (quote.bid + quote.ask) / 2.0

            test {
                fn fixture(v: f64) -> f64 => v
                test fixture_ticks {
                    assert eval fixture(v: [1.0]) == [1.0]
                }
                test context_ticks {
                    const expected_context: f64 = 1.0
                    assert eval fixture(v: [1.0]) == [expected_context]
                }
            }

            test midpoint_ticks {
                const expected_midpoint: f64 = 1.5
                assert eval midpoint(quote: [Quote(bid: 1.0, ask: 2.0)]) == [expected_midpoint]
            }

            test range_ticks {
                const expected_range: f64 = 1.0
                assert eval midpoint(quote: [Quote(bid: 0.5, ask: 1.5)]) == [expected_range]
            }
            """.trimIndent(),
        )
        val model = HglStructureViewModel(myFixture.file as HglFile, null)
        fun childrenOf(element: StructureViewTreeElement) = element.children.map { it as StructureViewTreeElement }
        val topLevel = childrenOf(model.root).associateBy { it.presentation.presentableText }
        val midpointTicks = topLevel.getValue("midpoint_ticks")
        val fixtureTicks = childrenOf(topLevel.getValue("test context"))
            .single { it.presentation.presentableText == "fixture_ticks" }
        assertFalse(model.isAlwaysLeaf(midpointTicks))
        assertTrue(model.isAlwaysLeaf(fixtureTicks))

        fun render(element: StructureViewTreeElement, depth: Int): String {
            val children = childrenOf(element)
            val prefix = " ".repeat(depth) + (if (children.isEmpty()) "" else "-")
            return prefix + element.presentation.presentableText + "\n" +
                children.joinToString("") { render(it, depth + 1) }
        }
        assertEquals(
            """
            -a.hgl
             -Quote
              bid
              ask
             summarize
             midpoint
             -test context
              fixture
              fixture_ticks
              -context_ticks
               expected_context
             -midpoint_ticks
              expected_midpoint
             -range_ticks
              expected_range

            """.trimIndent(),
            render(model.root, 0),
        )

        val file = myFixture.file
        val builder = requireNotNull(LanguageStructureViewBuilder.INSTANCE.getStructureViewBuilder(file))
        val fileEditor = FileEditorManager.getInstance(project).getSelectedEditor(file.virtualFile)
        val view = builder.createStructureView(fileEditor, project)
        try {
            val tree = requireNotNull(UIUtil.findComponentOfType(view.component, JTree::class.java))
            PlatformTestUtil.expandAll(tree)
            val expanded = PlatformTestUtil.print(tree, false)
            fun nodeText(node: Any?): String =
                requireNotNull(PlatformTestUtil.toString(TreeUtil.getUserObject(node), null))
            fun expandedPaths(text: String): List<List<String>> = (0 until tree.rowCount)
                .map { tree.getPathForRow(it).path.toList() }
                .filter { nodeText(it.last()) == text }
                .map { path -> path.map { nodeText(it) } }

            assertEquals(expanded, listOf(listOf("a.hgl", "test context", "context_ticks", "expected_context")),
                expandedPaths("expected_context"))
            assertEquals(expanded, listOf(listOf("a.hgl", "midpoint_ticks", "expected_midpoint")),
                expandedPaths("expected_midpoint"))
            assertEquals(expanded, listOf(listOf("a.hgl", "range_ticks", "expected_range")),
                expandedPaths("expected_range"))
        } finally {
            Disposer.dispose(view)
        }
    }

    fun testErrorsBlockStructureHighlightingFoldingCompletionAndNoUsages() {
        val source = """
            module examples.orders

            errors {
                /** The quantity is not a whole number of lots. */
                "order.lot",
                /** The order is refused for a reason given elsewhere. */
                "order.refused",
            }

            const fn spare(quantity: i64) -> i64 {
                let errors = quantity % 100
                return errors
            }
        """.trimIndent()
        myFixture.configureByText("orders.hgl", source)
        val highlights = myFixture.doHighlighting(HighlightSeverity.INFORMATION)
        fun coloursAt(offset: Int, length: Int) = highlights
            .filter { it.startOffset == offset && it.endOffset == offset + length }
            .mapNotNull { it.forcedTextAttributesKey }

        val blockKeywordOffset = source.indexOf("errors {")
        assertContainsElements(coloursAt(blockKeywordOffset, "errors".length), HglColors.CONTEXTUAL_KEYWORD)
        val localOffset = source.indexOf("let errors") + "let ".length
        assertFalse(HglColors.CONTEXTUAL_KEYWORD in coloursAt(localOffset, "errors".length))
        assertContainsElements(coloursAt(localOffset, "errors".length), HglColors.LOCAL_VARIABLE)

        val code = com.intellij.psi.util.PsiTreeUtil.findChildOfType(myFixture.file, io.github.hhenson.hgl.psi.HglErrorCode::class.java)!!
        assertFalse(io.github.hhenson.hgl.reference.HglFindUsagesProvider().canFindUsagesFor(code))
        assertNull(myFixture.file.findReferenceAt(code.textOffset))

        val foldingBuilder = io.github.hhenson.hgl.editor.HglFoldingBuilder()
        val folding = foldingBuilder.buildFoldRegions(myFixture.file, myFixture.editor.document, false)
        assertTrue(folding.any {
            it.range.substring(source).startsWith("/** The quantity") &&
                foldingBuilder.getPlaceholderText(it.element) == "/**...*/" &&
                foldingBuilder.isCollapsedByDefault(it.element)
        })
        assertTrue(folding.any {
            it.range.substring(source).startsWith("{\n    /** The quantity") &&
                foldingBuilder.getPlaceholderText(it.element) == "{...}" &&
                !foldingBuilder.isCollapsedByDefault(it.element)
        })

        val model = HglStructureViewModel(myFixture.file as HglFile, null)
        fun render(element: StructureViewTreeElement, depth: Int): String {
            val children = element.children.map { it as StructureViewTreeElement }
            val prefix = " ".repeat(depth) + (if (children.isEmpty()) "" else "-")
            return prefix + element.presentation.presentableText + "\n" +
                children.joinToString("") { render(it, depth + 1) }
        }
        assertEquals(
            """
            -orders.hgl
             -errors
              order.lot
              order.refused
             spare

            """.trimIndent(),
            render(model.root, 0),
        )

        assertContainsElements(completionsInModule("<caret>"), "errors")
        myFixture.configureByText("app.hgl", "application examples.live\n<caret>")
        myFixture.completeBasic()
        assertContainsElements(myFixture.lookupElementStrings.orEmpty(), "errors")
        assertEmpty(completionsInModule("errors { <caret> }"))
        assertContainsElements(completionsInModule("errors { \"order.lot\" }\n<caret>"), "fn")
    }

    fun testExpectClauseHighlightingResolutionFoldingAndCompletion() {
        val source = """
            module examples.expect_editor

            const fn rounded<const limit: i64>{places: i64 = 2}(value: f64) -> f64
                expect places >= 0 && places <= limit && value >= 0.0 raises "numeric.out_of_range"
            {
                let expect = places
                return value
            }
        """.trimIndent()
        myFixture.configureByText("expect.hgl", source)
        val highlights = myFixture.doHighlighting(HighlightSeverity.INFORMATION)
        fun coloursAt(offset: Int, length: Int) = highlights
            .filter { it.startOffset == offset && it.endOffset == offset + length }
            .mapNotNull { it.forcedTextAttributesKey }

        val clauseOffset = source.indexOf("expect places")
        assertContainsElements(coloursAt(clauseOffset, "expect".length), HglColors.CONTEXTUAL_KEYWORD)
        val localOffset = source.indexOf("let expect") + "let ".length
        assertFalse(HglColors.CONTEXTUAL_KEYWORD in coloursAt(localOffset, "expect".length))
        assertContainsElements(coloursAt(localOffset, "expect".length), HglColors.LOCAL_VARIABLE)

        fun resolveInCondition(name: String): PsiElement {
            myFixture.configureByText("expect.hgl", source.replace("expect places >= 0 && places <= limit && value >= 0.0",
                "expect places >= 0 && places <= limit && value >= 0.0".replaceFirst(name, "<caret>$name")))
            return resolveAtCaret().single()
        }
        assertInstanceOf(resolveInCondition("places"), io.github.hhenson.hgl.psi.HglConfigurationParameter::class.java)
        assertInstanceOf(resolveInCondition("limit"), io.github.hhenson.hgl.psi.HglGenericParameter::class.java)
        assertInstanceOf(resolveInCondition("value"), HglParameter::class.java)

        myFixture.configureByText("expect.hgl", source)
        val folding = io.github.hhenson.hgl.editor.HglFoldingBuilder()
            .buildFoldRegions(myFixture.file, myFixture.editor.document, false)
        assertSize(1, folding)
        assertTrue(folding.single().range.substring(source).startsWith("{\n    let expect"))

        val afterSignature = completionsInModule("const fn rounded(value: f64) -> f64\n    <caret>\n{\n    return value\n}")
        assertContainsElements(afterSignature, "expect", "requires")
        val insideCondition = completionsInModule("const fn rounded{places: i64 = 2}(value: f64) -> f64\n    expect <caret>\n{\n    return value\n}")
        assertContainsElements(insideCondition, "places", "value", "true", "false")
        assertDoesntContain(insideCondition, "module", "struct")
        val afterExpect = completionsInModule("const fn rounded(value: f64) -> f64\n    expect value >= 0.0 raises \"numeric.out_of_range\"\n    <caret>\n{\n    return value\n}")
        assertContainsElements(afterExpect, "expect")
        val beforeRaises = completionsInModule("const fn rounded(value: f64) -> f64\n    expect value >= 0.0 <caret>\n{\n    return value\n}")
        assertTrue(beforeRaises.contains("raises") || myFixture.file.text.contains("expect value >= 0.0 raises"))
    }
}
