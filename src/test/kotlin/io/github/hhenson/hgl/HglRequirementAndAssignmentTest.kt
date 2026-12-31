package io.github.hhenson.hgl

import com.intellij.codeInsight.lookup.Lookup
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.platform.backend.documentation.DocumentationData
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.parentOfType
import io.github.hhenson.hgl.documentation.HglDocumentation
import io.github.hhenson.hgl.documentation.HglDocumentationTargetProvider
import io.github.hhenson.hgl.highlighting.HglColors
import io.github.hhenson.hgl.highlighting.HglSyntaxHighlighter
import io.github.hhenson.hgl.psi.HglConfigurationParameter
import io.github.hhenson.hgl.psi.HglConstantDecl
import io.github.hhenson.hgl.psi.HglForBinding
import io.github.hhenson.hgl.psi.HglFunctionDecl
import io.github.hhenson.hgl.psi.HglGenericParameter
import io.github.hhenson.hgl.psi.HglNamedElement
import io.github.hhenson.hgl.psi.HglOperatorDecl
import io.github.hhenson.hgl.psi.HglParameter
import io.github.hhenson.hgl.psi.HglReferenceExpr
import io.github.hhenson.hgl.reference.CompoundConstants
import io.github.hhenson.hgl.reference.valueExpression
import java.io.File
import org.junit.Assert.assertThrows

class HglRequirementAndAssignmentTest : HglEditorFixture() {
    private fun completions(body: String): List<String> {
        myFixture.configureByText("sample.hgl", "module sample\n" + body.trimIndent())
        myFixture.completeBasic()
        return myFixture.lookupElementStrings.orEmpty()
    }

    private fun highlightKeysAt(source: String, word: String, index: Int): List<com.intellij.openapi.editor.colors.TextAttributesKey?> {
        val highlights = myFixture.doHighlighting(HighlightSeverity.INFORMATION)
        val match = Regex("\\b${Regex.escape(word)}\\b").findAll(source).elementAt(index)
        return highlights.filter {
            it.startOffset == match.range.first && it.endOffset == match.range.last + 1
        }.map { it.forcedTextAttributesKey }
    }

    private fun lexerKeysAt(source: String, word: String, index: Int): List<com.intellij.openapi.editor.colors.TextAttributesKey> {
        val match = Regex("\\b${Regex.escape(word)}\\b").findAll(source).elementAt(index)
        val leaf = myFixture.file.findElementAt(match.range.first)!!
        return HglSyntaxHighlighter().getTokenHighlights(leaf.node.elementType).toList()
    }

    fun testCategoryCompletionOffersAbstractStructOnlyAfterIn() {
        fun suggestions(constraint: String) =
            completions("const fn f<T>(x: T) -> T requires $constraint => x")

        assertContainsElements(suggestions("T in <caret>"), "struct", "abstract struct", "enum", "i64")
        assertContainsElements(suggestions("T in abstract <caret>"), "struct")
        for (constraint in listOf("T is <caret>", "T == <caret>", "T != <caret>", "T in {<caret>}", "<caret> in {T}")) {
            val names = suggestions(constraint)
            assertDoesntContain(names, "struct", "abstract struct", "enum")
        }
    }

    fun testOperatorRequirementArgumentStartOffersVarAndConst() {
        val header = """
            operator bump<T>(var value: T, by: T)
            operator getattr_<S, V>(value: S, const name: str) -> V
        """.trimIndent() + "\n"

        for (constraint in listOf(
            "bump(<caret>)",
            "bump(T, <caret>)",
            "bump(var T, <caret>)",
            "!bump(<caret>)",
            "bump(<caret>) -> T",
            "api::bump(<caret>)",
            "getattr_(T, <caret>)",
            "has_fields(<caret>)",
            "has_fields(<caret>) -> T",
            "fields(<caret>)",
            "field_type(<caret>)",
            "type_at(<caret>)",
            "associative(<caret>) -> T",
            "field_types(<caret>) -> T",
        )) {
            val names = completions(header + "const fn f<T>(var x: T) -> T requires $constraint => x")
            assertContainsElements(names, "var", "const")
        }

        for (constraint in listOf(
            "bump(var <caret>)",
            "bump(const <caret>)",
            "associative(<caret>)",
            "commutative(<caret>)",
            "field_types(<caret>)",
            "type(<caret>) in {i64, f64}",
            "each U in field_types(<caret>) { bump(U) }",
            "T == field_type(<caret>)",
            "<caret>",
        )) {
            val names = completions(header + "const fn f<T>(x: T) -> T requires $constraint => x")
            assertDoesntContain(names, "var", "const")
        }

        val defaultLaw = completions("const fn combine<T, const law: bool = associative(<caret>)>(f: const fn(T, T) -> T) -> bool => law")
        assertDoesntContain(defaultLaw, "var", "const")
    }

    fun testBraceOptionsIdentifyAnOperatorRequirementWithoutAnArrow() {
        val names = completions("const fn f<T>(x: T) -> T requires field_types{mode: bool}(<caret>) => x")
        assertContainsElements(names, "var", "const")
    }

    fun testRequirementArgumentModifiersSkipComments() {
        fun suggestions(arguments: String) =
            completions("const fn f<T>(x: T) -> T requires bump($arguments) -> T => x")

        assertContainsElements(suggestions("/* input */ <caret>"), "var", "const")
        assertContainsElements(suggestions("T, /* next */ /* input */ <caret>"), "var", "const")
        assertDoesntContain(suggestions("var /* input */ <caret>"), "var", "const")
        assertDoesntContain(suggestions("const /* input */ <caret>"), "var", "const")
    }

    fun testFieldTypesCompletionIsLimitedToEachAndAnyInRequires() {
        for (constraint in listOf(
            "each T in <caret> { leaf(T) -> str }",
            "any T in <caret> { leaf(T) -> str }",
            "S in struct && each T in <caret> { leaf(T) -> str }",
            "each T in <caret>",
        )) {
            val names = completions("const fn f<S>(x: S) -> bool requires $constraint => true")
            assertContainsElements(names, "field_types")
        }

        for (declaration in listOf(
            "const fn f<S>(x: S) -> bool requires <caret> => true",
            "const fn f<S>(x: S) -> bool requires S in <caret> => true",
            "const fn f<S>(x: S) -> bool requires S in {<caret>} => true",
            "const fn f<S>(x: S) -> bool requires each T in field_types(S) { <caret> } => true",
            "const fn f<S>(x: S) -> bool requires each T in field_types(<caret>) { leaf(T) -> str } => true",
            "fn f(items: list<i64>) { for x in <caret> {} }",
            "fn f(items: list<i64>) => [for x in <caret>: x]",
            "fn f(x: <caret>) {}",
            "fn f() -> i64 => <caret>",
            "<caret>",
        )) {
            assertDoesntContain(completions(declaration), "field_types")
        }
    }

    /** GEN-16h: the labels in a requirement's braces are the options its operator's candidates declare. */
    fun testRequirementOptionsCompleteInsertAndNavigate() {
        val library = """
            enum Mode { fast, exact }
            operator paced<T>(x: T, limit: i64 = 1) -> T
            impl const fn paced<const mode: Mode = .exact>(x: i64, limit: i64 = 1, strict: bool = false) -> i64 => x
            impl const fn paced(x: f64, limit: i64 = 1, scale: f64 = 1.0) -> f64 => x
        """.trimIndent() + "\n"
        fun client(constraint: String) = library + "const fn f<T>(x: T) -> T requires $constraint => x"

        val names = completions(client("paced{<caret>}(T) -> T"))
        assertContainsElements(names, "limit", "mode", "strict", "scale")
        assertDoesntContain(names, "x", "T", "i64")
        val second = completions(client("paced{strict: bool, <caret>}(T) -> T"))
        assertContainsElements(second, "limit", "mode")
        assertDoesntContain(second, "strict", "scale")
        assertDoesntContain(completions(client("paced{strict: <caret>}(T) -> T")), "limit", "mode", "scale")

        myFixture.configureByText("sample.hgl", "module sample\n" + client("paced{stri<caret>}(T) -> T"))
        if (myFixture.completeBasic() != null) myFixture.finishLookup(Lookup.NORMAL_SELECT_CHAR)
        myFixture.checkResult("module sample\n" + client("paced{strict: <caret>}(T) -> T"))

        myFixture.configureByText("sample.hgl", "module sample\n" + client("paced{mo<caret>de: .fast}(T) -> T"))
        assertEquals("mode", (myFixture.elementAtCaret as HglGenericParameter).name)
        myFixture.renameElementAtCaret("pace")
        myFixture.checkResult("module sample\n" + client("paced{pace: .fast}(T) -> T").replace("const mode:", "const pace:"))

        myFixture.configureByText("sample.hgl", "module sample\n" + client("paced{x<caret>: i64}(T) -> T"))
        assertNull(myFixture.file.findReferenceAt(myFixture.caretOffset - 1)?.resolve())
    }

    /** GEN-16h: an option resolves to the candidates that answer; completion still offers those one more option would admit. */
    fun testRequirementOptionResolvesOnlyWhereMandatoryOptionsAreWritten() {
        fun client(signatures: String, constraint: String) =
            "module sample\noperator p(x: i64) -> i64\n" + signatures.trimIndent() + "\nconst fn f() -> i64 requires $constraint => 1"
        fun targets(source: String): List<HglNamedElement> {
            myFixture.configureByText("sample.hgl", source)
            val reference = myFixture.file.findReferenceAt(myFixture.caretOffset) as PsiPolyVariantReference
            return reference.multiResolve(false).map { it.element as HglNamedElement }
        }
        val configured = """
            impl const fn p{mode: bool}(x: i64) -> i64 => x
            impl const fn p{mode: bool, limit: i64}(x: i64) -> i64 => x
        """
        assertEquals(listOf("{mode: bool}"), targets(client(configured, "p{mo<caret>de: bool}(i64)")).map { it.parent.text })
        assertEquals(listOf("{mode: bool, limit: i64}"),
            targets(client(configured, "p{mo<caret>de: bool, limit: i64}(i64)")).map { it.parent.text })
        myFixture.configureByText("sample.hgl", client(configured, "p{mode: bool, <caret>}(i64)"))
        if (myFixture.completeBasic() != null) assertContainsElements(myFixture.lookupElementStrings.orEmpty(), "limit")
        else assertTrue(myFixture.file.text.contains("limit: }"))

        // An input past the types given is mandatory too, and so is a value that no type can supply.
        val trailing = """
            impl const fn p(x: i64, mode: bool) -> i64 => x
            impl const fn p(x: i64, mode: bool, limit: i64) -> i64 => x
            impl const fn p<const size: i64>(x: i64, mode: bool) -> i64 => x
        """
        assertSize(1, targets(client(trailing, "p{mo<caret>de: bool}(i64)")))
        assertSize(1, targets(client(trailing, "p{mo<caret>de: bool, size: 1}(i64)")))
    }

    /** GEN-2/3c: only a type given or a positive conjunct binds a generic, so any other has to be written. */
    fun testRequirementOptionResolvesOnlyWhereValueGenericsAreBound() {
        fun targets(parameters: String, signature: String, requires: String, constraint: String): List<Boolean> {
            myFixture.configureByText("sample.hgl", "module sample\noperator p(x: i64) -> i64\n" +
                "impl const fn p{mode: bool}(x: i64) -> i64 => x\n" +
                "impl const fn p<$parameters>{mode: bool}$signature requires $requires => x\n" +
                "const fn f() -> i64 requires $constraint => 1")
            val reference = myFixture.file.findReferenceAt(myFixture.caretOffset) as PsiPolyVariantReference
            val candidates = reference.multiResolve(false).map { it.element!!.parentOfType<HglFunctionDecl>()!! }
            return candidates.map { it.genericParameters != null }.sorted()
        }
        val first = listOf(false)
        val both = listOf(false, true)
        val plain = "(x: i64) -> i64"
        val asked = "p{mo<caret>de: bool}(i64)"
        for (requires in listOf("!flag", "flag", "!(flag == true)", "flag == true || flag == false", "flag != true", "flag in {true}",
            "flag == flag", "each T in {i64} { flag == true }", "!(any T in {i64} { flag == true })")) {
            assertEquals(requires, first, targets("const flag: bool", plain, requires, asked))
            assertEquals(requires, listOf(true),
                targets("const flag: bool", plain, requires, "p{mo<caret>de: bool, flag: true}(i64)"))
        }
        for (requires in listOf("flag == true", "true == flag", "(flag == true) && !flag", "any T in {i64} { flag == true }")) {
            assertEquals(requires, both, targets("const flag: bool", plain, requires, asked))
        }
        for (requires in listOf("any T in {list<i64, 2>} { T == list<i64, n> }", "any T in {list<i64, 2>} { T in {str, list<i64, n>} }",
            "list<i64, n> == list<i64, 2>")) {
            assertEquals(requires, both, targets("const n: i64", plain, requires, asked))
        }
        // An equality binds one generic, from what is known by then.
        assertEquals(first, targets("const n: i64, const m: i64", plain, "n == m", asked))
        assertEquals(both, targets("const n: i64, const m: i64", plain, "n == m && m == 2", asked))

        // The types given bind, and the result only where it is asked for.
        assertEquals(both, targets("const n: i64", "(x: list<i64, n>) -> i64", "!(n == 2)", "p{mo<caret>de: bool}(list<i64, 3>)"))
        val result = "(x: i64) -> list<i64, n>"
        assertEquals(first, targets("const n: i64", result, "!(n == 2)", asked))
        assertEquals(both, targets("const n: i64", result, "!(n == 2)", "$asked -> list<i64, 3>"))
        assertEquals(first, targets("const n: i64", result, "!(n == 2)", "($asked)"))
        assertEquals(both, targets("const n: i64", result, "!(n == 2)", "($asked -> list<i64, 3>)"))
    }

    /** GEN-13a: a bare generic used as a list's size is a value, so a requirement can name it. */
    fun testRequirementOptionNamesAnInferredValueGeneric() {
        val library = """
            operator width<T>(x: T) -> i64
            impl const fn width<N>(x: list<i64, N>) -> i64 => N
        """.trimIndent() + "\n"
        fun client(options: String) = library + "const fn f() -> i64 requires width{$options}(list<i64, 2>) -> i64 => 1"
        myFixture.configureByText("sample.hgl", "module sample\n" + client("N<caret>: 2"))
        val target = myFixture.file.findReferenceAt(myFixture.caretOffset - 1)?.resolve() as HglGenericParameter
        assertEquals("N", target.name)
        myFixture.configureByText("sample.hgl", "module sample\n" + client("<caret>"))
        if (myFixture.completeBasic() != null) assertContainsElements(myFixture.lookupElementStrings.orEmpty(), "N")
        else myFixture.checkResult("module sample\n" + client("N: <caret>"))
    }

    /** EXPR-34: types, and no other keywords, complete after `is` and `as`. */
    fun testTypeTestCompletesTypes() {
        for (op in listOf("is", "as")) {
            val names = completions("""
                struct Round { radius: f64 }
                const fn f(shape: Round) => shape $op <caret>
            """)
            assertContainsElements(names, "Round", "i64")
            assertDoesntContain(names, "application", "true", "let")
        }
    }

    fun testCompoundAssignmentOptionsCompleteInsertAndNavigateForAllSixIdentities() {
        val meter = """
            enum Mode { fast, exact }
            enum ZeroPolicy { fail, skip }
            export struct Meter { value: i64 }
            struct Counter { value: i64 }
            export operator iadd_<L, R>(var lhs: L, rhs: R)
            export operator isub_<L, R>(var lhs: L, rhs: R)
            export operator imul_<L, R>(var lhs: L, rhs: R)
            export operator idiv_<L, R>(var lhs: L, rhs: R)
            export operator ifloordiv_<L, R>(var lhs: L, rhs: R)
            export operator imod_<L, R>(var lhs: L, rhs: R)
            /** Add into a meter.
            Args:
                mode: Rounding mode for the update.
            */
            impl const fn iadd_(var lhs: Meter, rhs: Meter, mode: Mode = .exact, clamp: bool = false) {
                lhs.value += rhs.value
            }
            impl const fn iadd_(var lhs: Counter, rhs: Counter, mode: Mode = .exact, other: i64 = 0) {
                lhs.value += rhs.value
            }
            impl const fn isub_(var lhs: Meter, rhs: Meter, mode: Mode = .exact) { lhs.value -= rhs.value }
            impl const fn imul_(var lhs: Meter, rhs: Meter, scale: i64 = 1) { lhs.value *= rhs.value }
            impl const fn idiv_(var lhs: Meter, rhs: Meter, zero: ZeroPolicy = .fail) { lhs.value /= rhs.value }
            impl const fn ifloordiv_<const zero: ZeroPolicy = .fail>(var lhs: Meter, rhs: Meter) { lhs.value //= rhs.value }
            impl const fn imod_{strict: bool = true}(var lhs: Meter, rhs: Meter) { lhs.value %= rhs.value }
        """.trimIndent() + "\n"
        myFixture.addFileToProject("core.hgl", "module core\n" + meter)

        // A same-line right operand establishes the configuration: options only, no operand parameters or locals.
        for (site in listOf("total +={<caret>} step", "total +={ <caret> } step", "total += {<caret>} step")) {
            val names = completions("fn f(var total: Meter, step: Meter) {\n    $site\n}")
            assertContainsElements(names, "mode", "clamp", "other")
            assertEquals(1, names.count { it == "mode" })
            assertDoesntContain(names, "lhs", "rhs", "total", "step")
        }

        // Without a following operand the braces may be a braced right operand (EXPR-9/10), adjacent or spaced.
        for (site in listOf("total +={<caret>}", "total += {<caret>}", "total +={ <caret> }")) {
            val names = completions("fn f(var total: Meter, step: Meter) {\n    $site\n}")
            assertContainsElements(names, "step", "total", "mode", "clamp", "other")
            assertDoesntContain(names, "lhs", "rhs")
        }

        // Selecting an option inserts `: ` and moves the caret to the value.
        myFixture.configureByText("sample.hgl", "module sample\n" + "fn f(var total: Meter, step: Meter) {\n    total +={mo<caret>} step\n}")
        val variants = myFixture.completeBasic()
        if (variants != null) {
            val lookup = myFixture.lookup ?: error("expected compound option lookup")
            lookup.currentItem = lookup.items.single { it.lookupString == "mode" }
            myFixture.finishLookup(Lookup.NORMAL_SELECT_CHAR)
        }
        myFixture.checkResult("module sample\n" + "fn f(var total: Meter, step: Meter) {\n    total +={mode: <caret>} step\n}")

        // Already-used options are omitted and filter viable candidates.
        val second = completions("fn f(var total: Meter, step: Meter) {\n    total +={clamp: true, <caret>} step\n}")
        assertContainsElements(second, "mode")
        assertDoesntContain(second, "clamp", "other")

        // Go to Declaration on a shared candidate option finds all declaring candidates; filtering narrows it.
        myFixture.configureByText("sample.hgl", "module sample\n" + "fn f(var total: Meter, step: Meter) {\n    total +={mo<caret>de: .fast} step\n}")
        val sharedRef = myFixture.file.findReferenceAt(myFixture.caretOffset) as PsiPolyVariantReference
        val sharedTargets = sharedRef.multiResolve(false).mapNotNull { it.element as? HglParameter }
        assertSize(2, sharedTargets)
        assertTrue(sharedTargets.all { it.name == "mode" })

        // Quick Documentation on the option label gives one page per candidate; only Meter's has the Args entry.
        val docTargets = HglDocumentationTargetProvider().documentationTargets(myFixture.file, myFixture.caretOffset)
        val sharedPages = docTargets.map {
            (it.computeDocumentation() as com.intellij.platform.backend.documentation.DocumentationData).html
        }
        assertEquals(sharedTargets.map { io.github.hhenson.hgl.documentation.HglDocumentation.html(it) }, sharedPages)
        val documented = sharedTargets.indexOfFirst { it.parentOfType<HglFunctionDecl>()!!.text.contains("lhs: Meter") }
        sharedPages.forEachIndexed { index, page ->
            assertEquals(page, index == documented, page.contains("Rounding mode for the update."))
        }

        // Narrowed by `clamp`, `mode` resolves solely to the Meter candidate.
        myFixture.configureByText("sample.hgl", "module sample\n" + "fn f(var total: Meter, step: Meter) {\n    total +={clamp: true, mo<caret>de: .fast} step\n}")
        val narrowed = myFixture.elementAtCaret as HglParameter
        assertEquals("mode", narrowed.name)
        assertTrue(narrowed.parentOfType<HglFunctionDecl>()!!.text.contains("lhs: Meter"))
        // Its full Quick Documentation from the caret is Meter's page with the Args entry.
        val narrowedPage = (HglDocumentationTargetProvider().documentationTargets(myFixture.file, myFixture.caretOffset)
            .single().computeDocumentation() as com.intellij.platform.backend.documentation.DocumentationData).html
        assertEquals(io.github.hhenson.hgl.documentation.HglDocumentation.html(narrowed), narrowedPage)
        assertTrue(narrowedPage, narrowedPage.contains("Rounding mode for the update."))

        // All six compound operators complete and resolve (trailing parameter, const generic, configuration parameter).
        for ((op, option, expectedClass) in listOf(
            Triple("+=", "clamp", HglParameter::class.java),
            Triple("-=", "mode", HglParameter::class.java),
            Triple("*=", "scale", HglParameter::class.java),
            Triple("/=", "zero", HglParameter::class.java),
            Triple("//=", "zero", HglGenericParameter::class.java),
            Triple("%=", "strict", HglConfigurationParameter::class.java),
        )) {
            assertContainsElements(completions("fn f(var total: Meter, step: Meter) {\n    total $op{<caret>} step\n}"), option)
            myFixture.configureByText("sample.hgl", "module sample\n" + "fn f(var total: Meter, step: Meter) {\n    total $op{<caret>$option: .fail} step\n}")
            val resolved = myFixture.elementAtCaret
            assertInstanceOf(resolved, expectedClass)
            assertEquals(option, (resolved as io.github.hhenson.hgl.psi.HglNamedElement).name)
        }

        // Negative cases: plain `=`, parenthesized literal, option value, RHS expression, multi-statement block, operand names.
        for (line in listOf(
            "total = { <caret> }",
            "total += ({ <caret> })",
            "total +={mode: <caret>} step",
            "total +={mode: .fast} <caret>",
            "total += {\n        let a = 1\n        <caret>\n    }",
        )) {
            val names = completions("fn f(var total: Meter, step: Meter) {\n    $line\n}")
            assertDoesntContain(names, "mode", "clamp", "other")
        }
        myFixture.configureByText("sample.hgl", "module sample\n" + "fn f(var total: Meter, step: Meter) {\n    total +={lh<caret>s: step} step\n}")
        assertNull(myFixture.file.findReferenceAt(myFixture.caretOffset)?.resolve())
    }

    fun testCompoundAssignmentConfigurationFollowsTheLogicalLine() {
        myFixture.addFileToProject("core.hgl", """
            module core
            enum Mode { fast, exact }
            export struct Meter { value: i64 }
            export operator iadd_<L, R>(var lhs: L, rhs: R)
            impl const fn iadd_(var lhs: Meter, rhs: Meter, mode: Mode = .exact) { lhs.value += rhs.value }
            impl const fn iadd_(var lhs: i64, rhs: i64, wrap: bool = false) { lhs = lhs + rhs }
        """.trimIndent())
        fun names(line: String) = completions(
            "fn f(var total: Meter, step: Meter, steps: Meter, var count: i64) {\n    $line\n}",
        )

        // LEX-21: a block or documentation comment with a line break ends the line, so the braces are an operand.
        for (line in listOf(
            "total +={<caret>} /* break\n    */ return",
            "total +={<caret>} /** break\n    */ return",
            "total +={<caret>} /* break\r\n    */ return",
        )) {
            assertContainsElements(names(line), "mode", "step", "total")
        }
        // A comment without a break leaves the following operand on the line: options only.
        // LEX-26: a continuation keeps the operand on the next physical line on the logical line.
        for (line in listOf(
            "total +={<caret>} /* no break */ step",
            "total +={<caret>} /** no break */ step",
            "total +={<caret>} \\\n        step",
            "total +={<caret>} \\ \r\n        step",
            "total +={<caret>} /* no break */ \\\n        step",
        )) {
            val found = names(line)
            assertContainsElements(found, "mode")
            assertDoesntContain(found, "step", "total")
        }

        // EXPR-10: `{}` before a unary-minus operand is configuration, though the completion copy reads `{…} - 1`.
        for (line in listOf(
            "count +={<caret>} -1",
            "count += { <caret> } -1",
            "total +={<caret>} -step",
            "count +={<caret>} \\\n        -1",
            "total +={<caret>} /* no break */ \\\n        -step",
        )) {
            val found = names(line)
            assertContainsElements(found, if (line.startsWith("count")) "wrap" else "mode")
            assertDoesntContain(found, "step", "total", "count")
        }
        fun countNames(operator: String) = completions("""
            const fn f(var count: i64, step: i64) {
                count $operator {<caret>} - step
            }
        """.trimIndent())
        val compound = countNames("+=")
        assertContainsElements(compound, "wrap")
        assertDoesntContain(compound, "step", "if", "const")
        assertContainsElements(countNames("="), "step", "if")

        // A written block on the left of subtraction keeps expression completion.
        assertContainsElements(names("total += {ste<caret>} - step"), "step", "steps")
        assertContainsElements(names("total +={ste<caret>} - step"), "step", "steps")
    }

    /**
     * Asserts exact Go to Declaration and Quick Documentation targets for the option under the caret.
     * Each expected entry is the candidate's header and the documentation only that candidate has.
     */
    private fun assertCompoundOptionTargets(
        source: String,
        expected: List<Pair<String, String>>,
    ): List<Pair<String?, String>> {
        myFixture.configureByText("sample.hgl", "module sample\n" + source)
        val reference = myFixture.file.findReferenceAt(myFixture.caretOffset) as PsiPolyVariantReference
        val targets = reference.multiResolve(false).map { it.element as HglNamedElement }
        val documentation = HglDocumentationTargetProvider().documentationTargets(myFixture.file, myFixture.caretOffset)
        assertEquals(source, expected.size, targets.size)
        val expectedPages = expected.map { (header, text) ->
            val target = targets.single { it.parentOfType<HglFunctionDecl>()!!.text.contains(header) }
            assertEquals(reference.canonicalText, target.name)
            val page = checkNotNull(HglDocumentation.html(target))
            assertTrue(page, text in page)
            HglDocumentation.html(target, brief = true) to page
        }
        val actualPages = documentation.map { target ->
            target.computeDocumentationHint() to (target.computeDocumentation() as DocumentationData).html
        }
        assertDocumentationPages(source, expectedPages, actualPages)
        if (expected.size == 1) assertSame(targets.single(), myFixture.elementAtCaret)
        if (expected.isEmpty()) assertNull(reference.resolve())
        return actualPages
    }

    private fun assertDocumentationPages(
        source: String,
        expected: List<Pair<String?, String>>,
        actual: List<Pair<String?, String>>,
    ) {
        assertEquals(source, expected.groupingBy { it }.eachCount(), actual.groupingBy { it }.eachCount())
    }

    fun testCompoundAssignmentOmitsCandidatesMissingAMandatoryOption() {
        val meter = """
            enum Mode { fast, exact }
            export struct Meter { value: i64 }
            export operator iadd_<L, R>(var lhs: L, rhs: R)
            /** Open.
            Args:
                mode: Open rounding.
            */
            impl const fn iadd_(var lhs: Meter, rhs: Meter, mode: Mode = .exact) { lhs.value += rhs.value }
            /** Gated.
            Args:
                mode: Gated rounding.
            Options:
                - `gate`: Whether anything is added.
            */
            impl const fn iadd_{gate: bool}(var lhs: Meter, rhs: Meter, mode: Mode = .exact) { lhs.value += rhs.value }
        """.trimIndent() + "\n"
        myFixture.addFileToProject("core.hgl", "module core\n" + meter)
        val open = "impl const fn iadd_(var lhs" to "Open rounding."
        val gated = "impl const fn iadd_{gate: bool}" to "Gated rounding."
        fun body(statement: String) = "fn f(var total: Meter, step: Meter) {\n    $statement\n}"

        // GEN-6f: omitting `gate` admits the open candidate; supplying it selects the gated candidate.
        assertCompoundOptionTargets(body("total +={mo<caret>de: .fast} step"), listOf(open))
        assertCompoundOptionTargets(body("total +={gate: true, mo<caret>de: .fast} step"), listOf(gated))
        assertCompoundOptionTargets(body("total +={ga<caret>te: true} step"),
            listOf("impl const fn iadd_{gate: bool}" to "Whether anything is added."))
        // Incomplete braces still offer the option that would admit the candidate.
        assertContainsElements(completions(body("total +={mode: .fast, <caret>} step")), "gate")
        assertContainsElements(completions(body("total +={<caret>} step")), "mode", "gate")
        assertContainsElements(completions(body("total +={ga<caret>t: .fast} step")), "gate")
    }

    fun testCompoundAssignmentMandatoryTrailingAndGenericOptions() {
        val meter = """
            enum Mode { fast, exact }
            export struct Meter { value: i64 }
            export operator iadd_<L, R>(var lhs: L, rhs: R)
            /** Needs a mode.
            Args:
                clamp: Clamp with a mode.
            */
            impl const fn iadd_(var lhs: list<Meter, 2>, rhs: list<Meter, 2>, mode: Mode, clamp: bool = false) {}
            /** Needs a policy.
            Args:
                clamp: Clamp with a policy.
            */
            impl const fn iadd_<const policy: Mode>(var lhs: list<Meter, 2>, rhs: list<Meter, 2>, clamp: bool = false) {}
            /** Needs nothing: the operands bind N and `limit` is null when omitted.
            Args:
                clamp: Plain clamp.
            */
            impl const fn iadd_<const N: i64>(var lhs: list<Meter, N>, rhs: list<Meter, N>, limit: i64?, clamp: bool = false) {}
        """.trimIndent() + "\n"
        myFixture.addFileToProject("core.hgl", "module core\n" + meter)
        val plain = "const N: i64" to "Plain clamp."
        val moded = "mode: Mode, clamp" to "Clamp with a mode."
        val policed = "const policy: Mode" to "Clamp with a policy."
        fun body(braces: String) = "const fn f(var total: list<Meter, 2>, step: list<Meter, 2>) {\n    total +={$braces} step\n}"

        assertCompoundOptionTargets(body("cla<caret>mp: true"), listOf(plain))
        assertCompoundOptionTargets(body("mode: .fast, cla<caret>mp: true"), listOf(moded))
        assertCompoundOptionTargets(body("policy: .fast, cla<caret>mp: true"), listOf(policed))
        assertContainsElements(completions(body("clamp: true, <caret>")), "mode", "policy", "limit")
    }

    fun testCompoundAssignmentGenericValueNeedsAnActualBinding() {
        val meter = """
            export struct Meter { value: i64 }
            export operator iadd_<L, R>(var lhs: L, rhs: R)
            /** Ordinary update.
            Args:
                mode: Mode for an ordinary update.
            */
            impl const fn iadd_(var lhs: Meter, rhs: Meter, mode: bool = false) {}
            /** Sized update.
            Args:
                mode: Mode for a sized update.
            */
            impl const fn iadd_<const N: i64>(var lhs: Meter, rhs: Meter, data: list<i64, N>?, mode: bool = false, trace: bool = false) {}
        """.trimIndent() + "\n"
        myFixture.addFileToProject("core.hgl", "module core\n" + meter)
        val ordinary = "impl const fn iadd_(" to "Mode for an ordinary update."
        val sized = "data: list<i64, N>?" to "Mode for a sized update."
        fun body(braces: String) = """
            const fn f(var total: Meter, step: Meter, fixed: list<i64, 2>, unsized: list<i64>) {
                total +={$braces} step
            }
        """.trimIndent()

        // Omission supplies null, so only the ordinary candidate contributes `mode`.
        assertCompoundOptionTargets(body("mo<caret>de: true"), listOf(ordinary))
        val options = completions(body("<caret>"))
        assertContainsElements(options, "mode", "data", "N")
        assertDoesntContain(options, "trace")

        // A sized argument or a written generic value establishes the binding.
        for (argument in listOf("data: fixed", "N: 2", "data: fixed, N: 0x2", "data: ((null)), N: 2")) {
            assertCompoundOptionTargets(body("$argument, mo<caret>de: true"), listOf(sized))
            assertContainsElements(completions(body("$argument, <caret>")), "mode", "trace")
        }

        assertCompoundOptionTargets(body("data: ((null)), mo<caret>de: true"), emptyList())
        val unresolved = completions(body("data: ((null)), <caret>"))
        assertContainsElements(unresolved, "N")
        assertDoesntContain(unresolved, "mode", "trace")

        for (argument in listOf("data: unsized", "data: unsized, N: 2", "data: fixed, N: 3")) {
            assertCompoundOptionTargets(body("$argument, mo<caret>de: true"), emptyList())
            assertDoesntContain(completions(body("$argument, <caret>")), "N", "mode", "trace")
        }
    }

    fun testCompoundAssignmentInfersBareSizeInANestedList() {
        myFixture.addFileToProject("core.hgl", """
            module core
            export struct Meter { value: i64 }
            export operator iadd_<L, R>(var lhs: L, rhs: R)
            /** Nested update.
            Args:
                mode: Mode for nested data.
            */
            impl const fn iadd_<N>(var lhs: Meter, rhs: Meter, data: list<list<i64, N>>?, mode: bool = false) {}
        """.trimIndent())
        fun body(braces: String) = """
            const fn f(var total: Meter, step: Meter, fixed: list<list<i64, 2>>, unsized: list<list<i64, unbounded>>) {
                total +={$braces} step
            }
        """.trimIndent()
        val nested = "iadd_<N>" to "Mode for nested data."
        assertCompoundOptionTargets(body("mo<caret>de: true"), emptyList())
        val options = completions(body("<caret>"))
        assertContainsElements(options, "N", "data")
        assertDoesntContain(options, "mode")
        assertCompoundOptionTargets(body("data: fixed, mo<caret>de: true"), listOf(nested))
        assertCompoundOptionTargets(body("N: 2, mo<caret>de: true"), listOf(nested))
        val generic = compoundTargets(body("<caret>N: 2")).single() as HglGenericParameter
        assertEquals("N", generic.name)
        assertCompoundOptionTargets(body("data: fixed[:], mo<caret>de: true"), listOf(nested))
        for (argument in listOf("data: unsized", "data: unsized, N: 2", "data: fixed, N: 3",
            "data: unsized[:]", "data: fixed[:], N: 3")) {
            assertCompoundOptionTargets(body("$argument, mo<caret>de: true"), emptyList())
            assertDoesntContain(completions(body("$argument, <caret>")), "mode")
        }
    }

    fun testCompoundAssignmentChecksListSizeInANamedTypeArgument() {
        myFixture.addFileToProject("core.hgl", """
            module core
            export struct Meter { value: i64 }
            export struct Box<T> { value: T }
            export operator iadd_<L, R>(var lhs: L, rhs: R)
            /** Boxed update.
            Args:
                mode: Mode for boxed data.
            */
            impl const fn iadd_<const N: i64>(var lhs: Meter, rhs: Meter, data: Box<list<i64, N>>?, mode: bool = false) {}
        """.trimIndent())
        fun body(braces: String) = """
            const fn f(var total: Meter, step: Meter, fixed: Box<list<i64, 2>>, unsized: Box<list<i64>>) {
                total +={$braces} step
            }
        """.trimIndent()
        val boxed = "Box<list<i64, N>>?" to "Mode for boxed data."
        for (argument in listOf("data: fixed", "data: fixed, N: 2")) {
            assertCompoundOptionTargets(body("$argument, mo<caret>de: true"), listOf(boxed))
            assertContainsElements(completions(body("$argument, <caret>")), "mode")
        }
        for (argument in listOf("data: unsized", "data: unsized, N: 2", "data: fixed, N: 3")) {
            assertCompoundOptionTargets(body("$argument, mo<caret>de: true"), emptyList())
            assertDoesntContain(completions(body("$argument, <caret>")), "mode")
        }
    }

    fun testCompoundAssignmentBindsGenericsFromPlainRequiresEqualities() {
        myFixture.addFileToProject("core.hgl", """
            module core
            export struct Meter { value: i64 }
            export operator iadd_<L, R>(var lhs: L, rhs: R)
            export operator isub_<L, R>(var lhs: L, rhs: R)
            /** Update constrained to three elements.
            Args:
                mode: Mode for three elements.
            */
            impl const fn iadd_<const N: i64, const M: i64>(var lhs: Meter, rhs: Meter, data: list<i64, N>?, mode: bool = false, trace: bool = false)
                requires (N == M) && M == 1 + 2 {}
            impl const fn iadd_<const N: i64>(var lhs: Meter, rhs: Meter, other: list<i64, N>?, mode: bool = false, report: bool = false)
                requires N == 3 || N == 4 {}
            impl const fn iadd_<const N: i64>(var lhs: Meter, rhs: Meter, different: list<i64, N>?, flag: bool = false)
                requires !(N == 3) {}
            /** Update with a defaulted size input.
            Args:
                mode: Mode for the defaulted size.
            */
            impl const fn isub_<const n: i64 = 2, const m: i64>(var lhs: Meter, rhs: Meter, data: list<i64, m>?, mode: bool = false, trace: bool = false)
                requires m == n + 1 {}
        """.trimIndent())
        fun body(braces: String, operator: String = "+=") = """
            const fn f(var total: Meter, step: Meter, two: list<i64, 2>, three: list<i64, 3>) {
                total $operator{$braces} step
            }
        """.trimIndent()
        val constrained = "N == M" to "Mode for three elements."
        assertCompoundOptionTargets(body("mo<caret>de: true"), listOf(constrained))
        val options = completions(body("<caret>"))
        assertContainsElements(options, "mode", "trace")
        assertDoesntContain(options, "report", "flag")
        assertCompoundOptionTargets(body("data: three, mo<caret>de: true"), listOf(constrained))
        assertCompoundOptionTargets(body("data: two, mo<caret>de: true"), emptyList())
        assertCompoundOptionTargets(body("N: 2, tra<caret>ce: true"), emptyList())
        assertCompoundOptionTargets(body("fl<caret>ag: true"), emptyList())

        val defaulted = "m == n + 1" to "Mode for the defaulted size."
        assertCompoundOptionTargets(body("mo<caret>de: true", "-="), listOf(defaulted))
        assertContainsElements(completions(body("<caret>", "-=")), "mode", "trace")
        assertCompoundOptionTargets(body("data: three, mo<caret>de: true", "-="), listOf(defaulted))
        assertCompoundOptionTargets(body("data: two, mo<caret>de: true", "-="), emptyList())
        assertCompoundOptionTargets(body("m: 2, mo<caret>de: true", "-="), emptyList())
        assertCompoundOptionTargets(body("n: 1, data: two, mo<caret>de: true", "-="), listOf(defaulted))
    }

    fun testCompoundAssignmentRechecksNestedListExtentsAfterBindingsResolve() =
        checkNestedListExtents("requires N == 2")

    fun testCompoundAssignmentBindsGroupedLeftOperand() =
        checkNestedListExtents("requires (N) == 2")

    private fun checkNestedListExtents(equality: String) {
        myFixture.addFileToProject("core.hgl", """
            module core
            export struct Meter { value: i64 }
            export operator iadd_<L, R>(var lhs: L, rhs: R)
            export operator isub_<L, R>(var lhs: L, rhs: R)
            export operator imul_<L, R>(var lhs: L, rhs: R)
            /** Equality-resolved nested extent.
            Args:
                equality: Mode for the equality-resolved extent.
            */
            impl const fn iadd_<const N: i64>(var lhs: Meter, rhs: Meter, data: list<list<i64, N + 1>>?, equality: bool = false)
                $equality {}
            /** Unresolved nested extent.
            Args:
                unresolved: Mode for the unresolved extent.
            */
            impl const fn iadd_<const N: i64>(var lhs: Meter, rhs: Meter, data: list<list<i64, N + 1>>?, unresolved: bool = false) {}
            /** Default-resolved nested extent.
            Args:
                defaulted: Mode for the default-resolved extent.
            */
            impl const fn isub_<const N: i64 = 2>(var lhs: Meter, rhs: Meter, data: list<list<i64, N + 1>>?, defaulted: bool = false) {}
            /** Later-bound nested extent.
            Args:
                later: Mode for the later-bound extent.
            */
            impl const fn imul_<const N: i64>(var lhs: Meter, rhs: Meter, data: list<list<i64, N + 1>>?, size: list<i64, N>?, later: bool = false) {}
        """.trimIndent())
        fun body(operator: String, braces: String) = """
            const UNKNOWN: i64 = make()
            const fn f(var total: Meter, step: Meter, three: list<list<i64, 3>>, four: list<list<i64, 4>>, opaque: list<list<i64, UNKNOWN>>, two: list<i64, 2>) {
                total $operator{$braces} step
            }
        """.trimIndent()

        for ((operator, option, header) in listOf(
            Triple("+=", "equality", equality),
            Triple("-=", "defaulted", "const N: i64 = 2"),
            Triple("*=", "later", "size: list<i64, N>?"),
        )) {
            val description = when (option) {
                "defaulted" -> "default-resolved"
                "later" -> "later-bound"
                else -> "equality-resolved"
            }
            val expected = listOf(header to "Mode for the $description extent.")
            val later = if (operator == "*=") "size: two, " else ""
            for ((argument, explicit) in listOf("three" to false, "three" to true, "four" to false, "four" to true)) {
                val prefix = "data: $argument, $later" + if (explicit) "N: 2, " else ""
                val matches = argument == "three"
                assertCompoundOptionTargets(body(operator, "$prefix<caret>$option: true"), if (matches) expected else emptyList())
                val options = completions(body(operator, "$prefix<caret>"))
                if (matches) assertContainsElements(options, option) else assertDoesntContain(options, option)
            }
        }

        val unresolved = listOf("unresolved: bool = false" to "Mode for the unresolved extent.")
        assertCompoundOptionTargets(body("+=", "data: three, N: UNKNOWN, <caret>unresolved: true"), unresolved)
        assertContainsElements(completions(body("+=", "data: three, N: UNKNOWN, <caret>")), "unresolved")

        val unknown = listOf(equality to "Mode for the equality-resolved extent.")
        assertCompoundOptionTargets(body("+=", "data: opaque, N: 2, <caret>equality: true"), unknown)
        assertContainsElements(completions(body("+=", "data: opaque, N: 2, <caret>")), "equality")
    }

    fun testCompoundConstantLookupReusesSharedDependencies() {
        myFixture.configureByText("sample.hgl", """
            module sample
            const seed: i64 = 2
            const shared: i64 = seed + 1
            const left: i64 = shared + shared
            const right: i64 = shared * 2
            const total: i64 = left + right
            const read_total: i64 = total
            const read_shared: i64 = shared
            const cycle_left: i64 = cycle_right
            const cycle_right: i64 = cycle_left + 1
            const read_cycle: i64 = cycle_left
        """.trimIndent())
        val declarations = PsiTreeUtil.getChildrenOfTypeAsList(myFixture.file, HglConstantDecl::class.java)
            .associateBy { it.name }
        val evaluations = mutableMapOf<String, Int>()
        val constants = CompoundConstants { declaration ->
            val name = checkNotNull(declaration.name)
            evaluations[name] = evaluations.getOrDefault(name, 0) + 1
            declaration.valueExpression()
        }
        fun value(reader: String) =
            constants.value((declarations.getValue(reader).valueExpression() as HglReferenceExpr).qualifiedName)

        assertEquals(12L, value("read_total")?.integer)
        assertEquals(3L, value("read_shared")?.integer)
        assertNull(value("read_cycle"))
        assertNull(value("read_cycle"))
        assertEquals(
            mapOf("seed" to 1, "shared" to 1, "left" to 1, "right" to 1, "total" to 1, "cycle_left" to 1, "cycle_right" to 1),
            evaluations,
        )
    }

    fun testCompoundAssignmentEmptyBraceCompletionUsesTheOriginalRightOperand() {
        myFixture.addFileToProject("core.hgl", """
            module core
            export struct Meter { value: i64 }
            export operator iadd_<L, R>(var lhs: L, rhs: R)
            export operator isub_<L, R>(var lhs: L, rhs: R)
            impl const fn iadd_<const N: i64>(var lhs: Meter, rhs: list<i64, N>, trace: bool = false) {}
            impl const fn iadd_(var lhs: Meter, rhs: list<i64>, wrap: bool = false) {}
            impl const fn isub_<const N: i64>(var lhs: Meter, rhs: list<i64, N>, trace: bool = false) {}
        """.trimIndent())
        fun names(rhs: String, operator: String = "+=") = completions("""
            struct Book { entries: list<i64> }
            const fn entries() -> list<i64> => [1, 2]
            const fn make() -> list<i64, 2> => [1, 2]
            const fn f(var total: Meter, book: Book, fixed: list<i64, 2>, unsized: list<i64>) {
                total $operator{<caret>} $rhs
            }
        """.trimIndent())

        val unsized = names("unsized")
        assertContainsElements(unsized, "wrap")
        assertDoesntContain(unsized, "trace", "N")
        for (rhs in listOf("unsized[:]", "book.entries[:]", "entries()[:]")) {
            assertEquals(rhs, listOf("wrap"), names(rhs))
        }
        assertContainsElements(names("fixed[:]"), "wrap", "trace")
        assertEmpty(compoundTargets("""
            const fn f(var total: Meter, unsized: list<i64>) {
                total +={tra<caret>ce: true} unsized[:]
            }
        """))
        assertContainsElements(names("fixed"), "wrap", "trace")
        assertContainsElements(names("make()"), "wrap", "trace")
        assertDoesntContain(names("unsized", "-="), "if", "const", "trace", "N")
        assertContainsElements(names("fixed", "-="), "trace")
        assertContainsElements(names("make()", "-="), "trace")
    }

    fun testCompoundAssignmentVarAndSignalInputs() {
        val meter = """
            export struct Meter { value: i64 }
            export operator iadd_<L, R>(var lhs: L, rhs: R)
            /** Takes a place.
            Args:
                target: Where the count goes.
                mode: Mode with a place.
            */
            impl const fn iadd_(var lhs: Meter, rhs: Meter, var target: i64?, mode: bool = false) {}
            /** Needs a tick.
            Args:
                mode: Mode with a tick.
            */
            impl fn iadd_(var lhs: Meter, rhs: Meter, tick: signal, mode: bool = false) {}
            /** May omit its signals.
            Args:
                mode: Mode with optional signals.
            */
            impl fn iadd_(var lhs: Meter, rhs: Meter, pulse: signal = null, beat: signal?, mode: bool = false) {}
        """.trimIndent() + "\n"
        myFixture.addFileToProject("core.hgl", "module core\n" + meter)
        val placed = "var target: i64?" to "Mode with a place."
        val ticked = "tick: signal, mode" to "Mode with a tick."
        val optional = "pulse: signal = null" to "Mode with optional signals."
        fun body(braces: String) = "fn f(var total: Meter, step: Meter) {\n    total +={$braces} step\n}"

        // FN-15: a `var` input is given even when nullable. UNIT-8: a `signal` is omitted only as `?` or `= null`.
        assertCompoundOptionTargets(body("mo<caret>de: true"), listOf(optional))
        assertCompoundOptionTargets(body("target: spare, mo<caret>de: true"), listOf(placed))
        assertCompoundOptionTargets(body("tar<caret>get: spare"),
            listOf("var target: i64?" to "Where the count goes."))
        assertCompoundOptionTargets(body("tick: step, mo<caret>de: true"), listOf(ticked))
        assertContainsElements(completions(body("mode: true, <caret>")), "target", "tick", "pulse", "beat")
    }

    fun testCompoundAssignmentOptionDefaultedByTheIdentityIsNotMandatory() {
        val ops = """
            export struct Meter { value: i64 }
            export operator iadd_<L, R>{strict: bool = true, depth: i64}(var lhs: L, rhs: R)
            /** Inherits.
            Options:
                - `fast`: Skips the check.
            */
            impl const fn iadd_{strict: bool, depth: i64 = 1}(var lhs: Meter, rhs: Meter, fast: bool = false) {}
        """.trimIndent()
        myFixture.addFileToProject("core.hgl", "module core\n" + ops)
        myFixture.configureByText("sample.hgl", """
            module sample
            fn f(var total: Meter, step: Meter) {
                total +={fa<caret>st: true} step
            }
        """.trimIndent())
        val fast = myFixture.elementAtCaret as HglParameter
        assertEquals("fast", fast.name)
        assertEquals(1, HglDocumentationTargetProvider()
            .documentationTargets(myFixture.file, myFixture.caretOffset).size)
    }

    fun testCompoundAssignmentIdentityNullDefaultReachesOnlyANullableOption() {
        // GEN-6g: `null`, grouped or not and over any line breaks (LEX-5), is no default for an `i64`.
        for (default in listOf("null", "( (null) )", "(\n    null\n)", "(  # why\n    (null)\n)", "\n    null")) {
            val meter = """
                export struct Meter { value: i64 }
                export operator iadd_<L, R>{limit: i64? = DEFAULT}(var lhs: L, rhs: R)
                /** Needs a limit.
                Args:
                    mode: Mode with a limit.
                */
                impl const fn iadd_{limit: i64}(var lhs: Meter, rhs: Meter, mode: bool = false) {}
                /** May omit the limit.
                Args:
                    mode: Mode with a nullable limit.
                */
                impl const fn iadd_{limit: i64?}(var lhs: Meter, rhs: Meter, mode: bool = false) {}
            """.trimIndent().replace("DEFAULT", default) + "\n"
            myFixture.configureByText("core.hgl", "module core\n" + meter)
            val required = "iadd_{limit: i64}" to "Mode with a limit."
            val nullable = "iadd_{limit: i64?}" to "Mode with a nullable limit."
            fun body(braces: String) = "fn f(var total: Meter, step: Meter) {\n    total +={$braces} step\n}"

            assertCompoundOptionTargets(body("mo<caret>de: true"), listOf(nullable))
            assertCompoundOptionTargets(body("limit: 1, mo<caret>de: true"), listOf(required, nullable))
        }
    }

    fun testCompoundOptionDocumentationKeepsBothPagesForIdenticalHints() {
        myFixture.addFileToProject("core.hgl", """
            module core
            export struct Meter { value: i64 }
            export operator iadd_<L, R>{limit: i64? = null}(var lhs: L, rhs: R)
            /** Needs a limit.
            Args:
                mode: Selects the rounding mode.

                    Rounds with the required limit.
            */
            impl const fn iadd_{limit: i64}(var lhs: Meter, rhs: Meter, mode: bool = false) {}
            /** May omit the limit.
            Args:
                mode: Selects the rounding mode.

                    Rounds without a limit when omitted.
            */
            impl const fn iadd_{limit: i64?}(var lhs: Meter, rhs: Meter, mode: bool = false) {}
        """.trimIndent())
        val source = """
            fn f(var total: Meter, step: Meter) {
                total +={limit: 1, mo<caret>de: true} step
            }
        """.trimIndent()
        val pages = assertCompoundOptionTargets(source, listOf(
            "iadd_{limit: i64}" to "Rounds with the required limit.",
            "iadd_{limit: i64?}" to "Rounds without a limit when omitted.",
        ))
        val (first, second) = pages
        assertEquals(first.first, second.first)
        assertTrue(first.first.orEmpty().contains("Selects the rounding mode."))
        assertTrue("The two full pages should differ", first.second != second.second)
        assertThrows(AssertionError::class.java) { assertDocumentationPages(source, pages, listOf(first)) }
        assertThrows(AssertionError::class.java) { assertDocumentationPages(source, pages, pages + first) }
    }

    fun testCompoundAssignmentUsesCoreIdentityAndNamedCallsStayLexical() {
        myFixture.addFileToProject("core.hgl", """
            module core
            export operator iadd_<L, R>{strict: bool = true}(var lhs: L, rhs: R)
        """.trimIndent())
        myFixture.addFileToProject("ops.hgl", """
            module ops
            export operator iadd_<L, R>(var lhs: L, rhs: R)
            impl const fn iadd_<L, R>(var lhs: L, rhs: R, foreign: bool = false) {}
        """.trimIndent())
        myFixture.addFileToProject("meters.hgl", """
            module meters
            use core::{iadd_}
            export struct Meter { value: i64 }
            impl const fn iadd_{strict: bool = true}(var lhs: Meter, rhs: Meter, fast: bool = false) {
                lhs.value += rhs.value
            }
        """.trimIndent())
        val consumer = """
            use ops::{iadd_}
            use meters::{Meter}
            test helper_scope {
                impl const fn iadd_(var lhs: Meter, rhs: Meter, trace: bool = false) { lhs.value += rhs.value }
            }
        """.trimIndent() + "\n"

        val inFunction = completions(consumer + "fn f(var a: Meter, b: Meter) {\n    a +={<caret>} b\n}")
        assertContainsElements(inFunction, "strict", "fast")
        assertDoesntContain(inFunction, "foreign")

        // The test helper is bound to the unrelated import, not to the Core identity.
        val inTest = completions(consumer + "test t {\n    var a = Meter(value: 1)\n    a +={<caret>} a\n}")
        assertContainsElements(inTest, "strict", "fast")
        assertDoesntContain(inTest, "foreign", "trace")

        myFixture.configureByText("sample.hgl", "module sample\n" + consumer + "fn f(var a: Meter, b: Meter) {\n    a +={str<caret>ict: true} b\n}")
        val strict = myFixture.elementAtCaret as HglConfigurationParameter
        assertEquals("strict", strict.name)
        assertEquals("core.hgl", strict.containingFile.name)

        myFixture.configureByText("sample.hgl", "module sample\n" + consumer + "fn f(var a: Meter, b: Meter) {\n    a +={fa<caret>st: true} b\n}")
        val fast = myFixture.elementAtCaret as HglParameter
        assertEquals("fast", fast.name)
        assertEquals("meters.hgl", fast.containingFile.name)

        myFixture.configureByText("sample.hgl", "module sample\n" + consumer + "fn f(var a: Meter, b: Meter) {\n    a +={for<caret>eign: true} b\n}")
        assertNull(myFixture.file.findReferenceAt(myFixture.caretOffset)?.resolve())

        // An explicitly named call still resolves through the imported operator and its candidates.
        myFixture.configureByText("sample.hgl", "module sample\n" + consumer + "fn f(var a: Meter, b: Meter) {\n    iadd_{for<caret>eign: true}(a, b)\n}")
        val foreign = myFixture.elementAtCaret as HglParameter
        assertEquals("foreign", foreign.name)
        assertEquals("ops.hgl", foreign.containingFile.name)
    }

    private fun compoundTargets(source: String): List<com.intellij.psi.PsiElement> {
        myFixture.configureByText("sample.hgl", "module sample\n" + source.trimIndent())
        val reference = myFixture.file.findReferenceAt(myFixture.caretOffset) as? PsiPolyVariantReference ?: return emptyList()
        return reference.multiResolve(false).mapNotNull { it.element }
    }

    private fun optionDocs(): String = HglDocumentationTargetProvider()
        .documentationTargets(myFixture.file, myFixture.caretOffset)
        .joinToString("\n") { it.computeDocumentationHint().orEmpty() }

    fun testConnectionRebindingTakesSymbolOptionsFromPinnedCore() {
        myFixture.addFileToProject("core.hgl", File("src/test/testData/parser/core/hgl_core_core.hgl").readText())
        val composition = """
            fn doubled(price: f64) -> f64 {
                var total = price
                SITE
                return total
            }
        """
        // EXPR-18: a connection in composition is rebound by `+`, whose Core candidates declare `invalid`.
        for (site in listOf("total +={<caret>} price", "total +={ <caret> } price")) {
            assertContainsElements(completions(composition.replace("SITE", site)), "invalid")
        }
        val targets = compoundTargets(composition.replace("SITE", "total +={inv<caret>alid: .identity} price"))
        assertEquals(listOf("invalid"), targets.map { (it as HglGenericParameter).name }.distinct())
        // Core's candidates for two connections, a literal operand and atomic operands. The editor has no types
        // to tell them apart.
        assertEquals(listOf(
            "impl fn add_<L, R, O, const invalid: InvalidInputPolicy>(lhs: L, rhs: R) -> O",
            "impl fn add_<T, const invalid: InvalidInputPolicy>(lhs: T, rhs: T) -> T",
            "impl fn add_<L, R, O, const invalid: InvalidInputPolicy>(lhs: atomic<L>, rhs: atomic<R>) -> atomic<O>",
            "impl fn add_<T, const invalid: InvalidInputPolicy>(lhs: atomic<T>, rhs: atomic<T>) -> atomic<T>",
        ), targets.map { it.parentOfType<HglFunctionDecl>()!!.text.lineSequence().first() })
        assertTrue(optionDocs().contains("invalid"))

        // An ordinary value binds `iadd_`, which this Core does not declare: no options and no target.
        for (code in listOf(
            "const fn summed(a: f64) -> f64 {\n    var total = a\n    SITE\n    return total\n}",
            "fn running(price: f64) -> f64 {\n    inject out\n    when {\n        if valid(out) { SITE }\n    }\n}",
            "fn ticks(price: f64) -> f64 {\n    var total = price\n    while {\n        SITE\n        yield clock.now: total\n    }\n}",
            "test sums {\n    var total = 1.0\n    var price = 2.0\n    SITE\n}",
        )) {
            val site = code.replace("SITE", "out +={<caret>} price").takeIf { "inject out" in code }
                ?: code.replace("SITE", "total +={<caret>} price")
            assertDoesntContain(completions(site), "invalid")
            assertEmpty(compoundTargets(site.replace("{<caret>}", "{inv<caret>alid: .identity}")))
        }
    }

    fun testCompositionRetainsCompoundAndSymbolOptionsWhenThePlaceIsUnknown() {
        val ops = """
            enum Mode { fast, exact }
            enum Policy { identity, drop }
            export struct Meter { value: i64 }
            export operator iadd_<L, R>(var lhs: L, rhs: R)
            /** Add into a meter.
            Args:
                mode: Rounding mode for the update.
            */
            impl const fn iadd_(var lhs: Meter, rhs: Meter, mode: Mode = .exact) { lhs.value += rhs.value }
            export operator add_<L, R, O>(lhs: L, rhs: R) -> O
            /** Add connections.
            Type Args:
                invalid: What an invalid input gives.
            */
            impl fn add_<T, const invalid: Policy>(lhs: T, rhs: T) -> T requires invalid == .identity => lhs
        """.trimIndent() + "\n"
        myFixture.addFileToProject("core.hgl", "module core\n" + ops)
        val graph = "fn f(a: Meter, b: Meter) -> Meter {\n    var total = a\n    SITE\n    return total\n}"
        val value = "const fn f(a: Meter, b: Meter) -> Meter {\n    var total = a\n    SITE\n    return total\n}"

        assertContainsElements(completions(graph.replace("SITE", "total +={<caret>} b")), "mode", "invalid")
        val valueNames = completions(value.replace("SITE", "total +={<caret>} b"))
        assertContainsElements(valueNames, "mode")
        assertDoesntContain(valueNames, "invalid")

        // A written option keeps only the identities that can take it.
        assertDoesntContain(completions(graph.replace("SITE", "total +={invalid: .identity, <caret>} b")), "mode")
        assertDoesntContain(completions(graph.replace("SITE", "total +={mode: .fast, <caret>} b")), "invalid")

        // Go to Declaration and Quick Documentation reach each identity's candidate.
        val mode = compoundTargets(graph.replace("SITE", "total +={mo<caret>de: .fast} b")).single() as HglParameter
        assertEquals("iadd_", mode.parentOfType<HglFunctionDecl>()!!.name)
        assertTrue(optionDocs().contains("Rounding mode for the update."))
        val invalid = compoundTargets(graph.replace("SITE", "total +={inv<caret>alid: .identity} b")).single() as HglGenericParameter
        assertEquals("add_", invalid.parentOfType<HglFunctionDecl>()!!.name)
        assertTrue(optionDocs().contains("What an invalid input gives."))
        assertEmpty(compoundTargets(value.replace("SITE", "total +={inv<caret>alid: .identity} b")))
    }

    fun testCompositionChecksMandatoryOptionsAgainstEachIdentity() {
        val ops = """
            export struct Meter { value: i64 }
            export operator iadd_<L, R>{trace: bool = false}(var lhs: L, rhs: R)
            /** Update a value.
            Args:
                mode: Mode for a value.
            */
            impl const fn iadd_(var lhs: Meter, rhs: Meter, mode: bool = false) {}
            export operator add_<L, R, O>{trace: bool = false, limit: i64? = (
                null
            )}(lhs: L, rhs: R, tick: signal = null) -> O
            /** Rebind with a limit.
            Args:
                mode: Mode with a limit.
            */
            impl fn add_{limit: i64, fast: bool = false}(lhs: Meter, rhs: Meter, tick: signal, mode: bool = false) -> Meter => lhs
            /** Rebind with an optional limit.
            Args:
                mode: Mode with an optional limit.
            */
            impl fn add_{limit: i64?}(lhs: Meter, rhs: Meter, tick: signal, mode: bool = false) -> Meter => lhs
        """.trimIndent() + "\n"
        myFixture.addFileToProject("core.hgl", "module core\n" + ops)
        val update = "impl const fn iadd_" to "Mode for a value."
        val required = "add_{limit: i64," to "Mode with a limit."
        val optional = "add_{limit: i64?}" to "Mode with an optional limit."
        fun body(braces: String) = "fn f(a: Meter, b: Meter) -> Meter {\n    var total = a\n    total +=${braces} b\n    return total\n}"

        assertCompoundOptionTargets(body("{mo<caret>de: true}"), listOf(update, optional))
        assertCompoundOptionTargets(body("{limit: 1, mo<caret>de: true}"), listOf(required, optional))
        assertContainsElements(completions(body("{mode: true, <caret>}")), "limit", "fast")

        // A written symbol option still narrows the public label even if its candidate needs another option.
        val trace = compoundTargets(body("{fast: true, tra<caret>ce: true}")).single()
        assertEquals("add_", trace.parentOfType<HglOperatorDecl>()!!.name)
    }

    fun testAnonymousFunctionTakesItsKindFromTheAcceptingFunctionType() {
        val ops = """
            enum Mode { fast, exact }
            enum Policy { identity, drop }
            export struct Meter { value: i64 }
            export operator iadd_<L, R>(var lhs: L, rhs: R)
            impl const fn iadd_(var lhs: Meter, rhs: Meter, mode: Mode = .exact) { lhs.value += rhs.value }
            export operator add_<L, R, O>(lhs: L, rhs: R) -> O
            impl fn add_<T, const invalid: Policy>(lhs: T, rhs: T) -> T requires invalid == .identity => lhs
            export const fn folded(a: Meter, step: const fn(Meter, Meter) -> Meter) -> Meter => step(a, a)
            export const fn lifted(a: Meter, step: fn(Meter, Meter) -> Meter) -> Meter => a
            export operator combine<T, F>(a: T, step: F) -> T
            impl const fn combine(a: Meter, step: const fn(Meter, Meter) -> Meter) -> Meter => step(a, a)
            impl const fn combine(a: i64, step: fn(i64, i64) -> i64) -> i64 => a
            export operator reduce<T, F>(a: T, step: F) -> T
            impl const fn reduce(a: Meter, step: const fn(Meter, Meter) -> Meter) -> Meter => step(a, a)
            impl const fn reduce<G>(a: i64, step: G) -> i64 => a
            impl const fn reduce(a: str, other: const fn(str, str) -> str) -> str => a
            export operator settle<T, F>(a: T, step: F) -> T
            impl const fn settle(a: Meter, step: const fn(Meter, Meter) -> Meter) -> Meter => step(a, a)
            impl const fn settle(a: i64, step: const fn(i64, i64) -> i64) -> i64 => step(a, a)
        """.trimIndent() + "\n"
        myFixture.addFileToProject("core.hgl", "module core\n" + ops)
        val body = "fn(x, y) {\n        var total = x\n        SITE\n        return total\n    }"
        fun source(kind: String, call: String, site: String, outer: String = "outer += b") =
            "$kind g(a: Meter, b: Meter) -> Meter {\n    var outer = a\n    $outer\n" +
                "    let r = ${call.replace("BODY", body)}\n    return outer\n}".replace("SITE", site)
        fun assertValue(kind: String, call: String) {
            val names = completions(source(kind, call, "total +={<caret>} y"))
            assertContainsElements(names, "mode")
            assertDoesntContain(names, "invalid")
            assertEmpty(compoundTargets(source(kind, call, "total +={inv<caret>alid: .identity} y")))
            assertEquals("iadd_", (compoundTargets(source(kind, call, "total +={mo<caret>de: .fast} y")).single() as HglParameter)
                .parentOfType<HglFunctionDecl>()!!.name)
        }
        fun assertBoth(kind: String, call: String) {
            assertContainsElements(completions(source(kind, call, "total +={<caret>} y")), "mode", "invalid")
            assertEquals("iadd_", (compoundTargets(source(kind, call, "total +={mo<caret>de: .fast} y")).single() as HglParameter)
                .parentOfType<HglFunctionDecl>()!!.name)
            val invalid = compoundTargets(source(kind, call, "total +={inv<caret>alid: .identity} y")).single() as HglGenericParameter
            assertEquals("add_", invalid.parentOfType<HglFunctionDecl>()!!.name)
        }

        for (kind in listOf("fn", "const fn")) {
            // FN-17: a body accepted only as `const fn(...)` is value code, positional or named.
            assertValue(kind, "folded(a, BODY)")
            assertValue(kind, "folded(a, step: BODY)")
            assertValue(kind, "settle(a, BODY)")
            assertValue(kind, "settle(a, step: BODY)")
            // Accepted as `fn(...)`, by candidates that disagree or whose type is unknown (generic or no such
            // parameter), or by nothing known, it may be composed.
            for (call in listOf(
                "lifted(a, BODY)", "lifted(a, step: BODY)", "combine(a, BODY)",
                "reduce(a, BODY)", "reduce(a, step: BODY)", "BODY", "unknown(a, BODY)",
            )) {
                assertBoth(kind, call)
            }
        }
        // The enclosing function keeps its own kind.
        assertContainsElements(completions(source("fn", "folded(a, BODY)", "total += y", "outer +={<caret>} b")), "mode", "invalid")
        assertDoesntContain(completions(source("const fn", "lifted(a, BODY)", "total += y", "outer +={<caret>} b")), "invalid")
    }

    fun testBytesAndAnyCompleteOnlyInTypeSlotsAndCarryNoCallHighlighting() {
        for (slot in listOf(
            "const fn f(x: <caret>) {}",
            "const fn f() -> <caret> {}",
            "const fn f() { let x: <caret> = 1 }",
            "struct S { x: <caret> }",
            "const fn encode(x: str) -> bytes => convert<<caret>>(x)",
        )) {
            assertContainsElements(completions(slot), "bytes", "any")
        }

        myFixture.addFileToProject("core.hgl", File("src/test/testData/parser/core/hgl_core_core.hgl").readText())
        assertContainsElements(completions("const fn encode(x: str) -> bytes => convert<<caret>>(x)"), "bytes", "any", "str")

        for (expr in listOf(
            "const fn f(x: str) -> bytes => <caret>",
            "const fn f(x: str) -> bytes { return <caret> }",
            "const fn f(x: str) { let y = <caret> }",
            "const fn f(x: str) { <caret> }",
        )) {
            assertDoesntContain(completions(expr), "bytes", "any")
        }

        val source = """
            module calls
            const fn bad_bytes(x: str) -> bytes => bytes(x)
            const fn bad_any(x: i64) -> any => any(x)
        """.trimIndent()
        myFixture.configureByText("calls.hgl", source)
        for (word in listOf("bytes", "any")) {
            val keys = highlightKeysAt(source, word, 1)
            assertFalse("$word got call highlighting: $keys", HglColors.FUNCTION_CALL in keys)
            assertFalse("$word got intrinsic highlighting: $keys", HglColors.INTRINSIC in keys)
            assertFalse("$word got contextual highlighting: $keys", HglColors.CONTEXTUAL_KEYWORD in keys)
        }
    }

    fun testRequirementKeywordsAndFieldTypesHighlightOnlyInPosition() {
        val source = """
            module highlights
            operator bump<T>(var value: T, by: T)
            operator getattr_<S, V>(value: S, const name: str) -> V
            operator leaf<T>(value: T) -> str
            struct Record {
                abstract: i64
                var: i64
            }
            const fn field_types(x: i64) -> i64 => x
            const fn cat<S>(value: S) -> bool
                requires S in abstract struct => true
            const fn mods<T>(var x: T) -> bool
                requires bump(var T, T) && bump(const T, T) && getattr_(T, const str) => true
            const fn bare_const(const: bool) -> bool
                requires bump(const) => const
            const fn fields<S>(value: S) -> bool
                requires each T in field_types(S) { leaf(T) -> str }
                      && any U in field_types(S) { leaf(U) -> str } => true
            const fn ordinary(r: Record) -> i64 {
                let field_types = r.abstract + r.var
                return field_types
            }
            const fn call_ordinary() -> i64 => field_types(1)
        """.trimIndent()
        myFixture.configureByText("highlights.hgl", source)

        // `abstract` in `S in abstract struct` uses KEYWORD (like `struct`), while `Record.abstract` uses FIELD.
        assertContainsElements(lexerKeysAt(source, "abstract", 1), HglColors.KEYWORD)
        assertContainsElements(highlightKeysAt(source, "abstract", 0), HglColors.FIELD)
        assertContainsElements(highlightKeysAt(source, "abstract", 2), HglColors.FIELD)

        // `var` in `requires bump(var T, T)` uses KEYWORD, while `Record.var` uses FIELD.
        assertContainsElements(lexerKeysAt(source, "var", 3), HglColors.KEYWORD)
        assertContainsElements(highlightKeysAt(source, "var", 1), HglColors.FIELD)
        assertContainsElements(highlightKeysAt(source, "var", 4), HglColors.FIELD)

        // `const` in `requires bump(const T, T)` and `getattr_(T, const str)` uses CONTEXTUAL_KEYWORD;
        // `const` as a bare parameter name in `requires bump(const)` stays PARAMETER.
        val constMatches = Regex("\\bconst\\b").findAll(source).toList()
        fun constKeysAtText(snippet: String): List<com.intellij.openapi.editor.colors.TextAttributesKey?> {
            val pos = source.indexOf(snippet)
            val wordPos = source.indexOf("const", pos)
            val idx = constMatches.indexOfFirst { it.range.first == wordPos }
            return highlightKeysAt(source, "const", idx)
        }
        assertContainsElements(constKeysAtText("bump(const T"), HglColors.CONTEXTUAL_KEYWORD)
        assertContainsElements(constKeysAtText("getattr_(T, const str)"), HglColors.CONTEXTUAL_KEYWORD)
        val bareKeys = constKeysAtText("bump(const)")
        assertContainsElements(bareKeys, HglColors.PARAMETER)
        assertFalse(HglColors.CONTEXTUAL_KEYWORD in bareKeys)

        // `field_types` after `in` of `each`/`any` uses CONTEXTUAL_KEYWORD (same as `each`/`in`)
        // and does not resolve to `const fn field_types`; elsewhere it stays an ordinary name.
        assertContainsElements(highlightKeysAt(source, "field_types", 0), HglColors.FUNCTION_DECLARATION)
        assertContainsElements(highlightKeysAt(source, "field_types", 1), HglColors.CONTEXTUAL_KEYWORD)
        assertContainsElements(highlightKeysAt(source, "field_types", 2), HglColors.CONTEXTUAL_KEYWORD)
        assertContainsElements(highlightKeysAt(source, "field_types", 3), HglColors.LOCAL_VARIABLE)
        assertContainsElements(highlightKeysAt(source, "field_types", 4), HglColors.LOCAL_VARIABLE)
        assertContainsElements(highlightKeysAt(source, "field_types", 5), HglColors.FUNCTION_CALL)
        for (idx in listOf(0, 3, 4, 5)) {
            assertFalse("occurrence $idx should not be contextual", HglColors.CONTEXTUAL_KEYWORD in highlightKeysAt(source, "field_types", idx))
        }
        val eachFieldTypes = Regex("\\bfield_types\\b").findAll(source).elementAt(1).range.first
        assertNull(myFixture.file.findReferenceAt(eachFieldTypes)?.resolve())

        val packs = """
            module packs
            const fn arg_keys(x: i64) -> i64 => x
            const fn ordinary() -> i64 => arg_keys(1)
            const fn whole<...Ps>(args: ...{Ps}) -> bool
                requires each key in arg_keys(Ps) { Ps[key] == i64 }
                      && any label in arg_keys(Ps) { label == "price" } => true
        """.trimIndent()
        myFixture.configureByText("packs.hgl", packs.replace("fn arg_keys", "fn arg<caret>_keys"))
        fun offsetAt(snippet: String, name: String): Int = packs.indexOf(snippet) + snippet.indexOf(name)

        val ordinaryCall = myFixture.file.findReferenceAt(offsetAt("arg_keys(1)", "arg_keys"))!!
        val function = myFixture.file.findElementAt(offsetAt("fn arg_keys", "arg_keys"))!!.parentOfType<HglFunctionDecl>()!!
        assertEquals(function, ordinaryCall.resolve())
        val pack = myFixture.file.findElementAt(offsetAt("<...Ps>", "Ps"))!!.parentOfType<HglGenericParameter>()!!
        for ((quantifier, binding) in listOf("each" to "key", "any" to "label")) {
            val domain = "$quantifier $binding in arg_keys(Ps)"
            val callee = myFixture.file.findReferenceAt(offsetAt(domain, "arg_keys"))!!
            assertNull(callee.resolve())
            assertEquals(pack, myFixture.file.findReferenceAt(offsetAt(domain, "Ps"))?.resolve())
            val declaration = myFixture.file.findElementAt(offsetAt(domain, binding))!!.parentOfType<HglForBinding>()!!
            val use = if (binding == "key") "Ps[key]" else "label =="
            assertEquals(declaration, myFixture.file.findReferenceAt(offsetAt(use, binding))?.resolve())
        }

        myFixture.renameElementAtCaret("identity")
        myFixture.checkResult(packs.replace("fn arg_keys", "fn identity").replace("arg_keys(1)", "identity(1)"))
    }
}
