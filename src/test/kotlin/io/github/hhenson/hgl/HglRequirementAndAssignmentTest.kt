package io.github.hhenson.hgl

import com.intellij.codeInsight.lookup.Lookup
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.util.parentOfType
import io.github.hhenson.hgl.documentation.HglDocumentation
import io.github.hhenson.hgl.documentation.HglDocumentationTargetProvider
import io.github.hhenson.hgl.highlighting.HglColors
import io.github.hhenson.hgl.highlighting.HglSyntaxHighlighter
import io.github.hhenson.hgl.psi.HglConfigurationParameter
import io.github.hhenson.hgl.psi.HglFunctionDecl
import io.github.hhenson.hgl.psi.HglGenericParameter
import io.github.hhenson.hgl.psi.HglNamedElement
import io.github.hhenson.hgl.psi.HglOperatorDecl
import io.github.hhenson.hgl.psi.HglParameter
import java.io.File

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
        )) {
            val names = completions(header + "const fn f<T>(var x: T) -> T requires $constraint => x")
            assertContainsElements(names, "var", "const")
        }

        for (constraint in listOf(
            "bump(var <caret>)",
            "bump(const <caret>)",
            "associative(<caret>)",
            "commutative(<caret>)",
            "has_fields(<caret>)",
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

    fun testCompoundAssignmentOptionsCompleteInsertAndNavigateForAllSixIdentities() {
        val meter = """
            enum Mode { fast, exact }
            enum ZeroPolicy { fail, skip }
            struct Meter { value: i64 }
            struct Counter { value: i64 }
            operator iadd_<L, R>(var lhs: L, rhs: R)
            operator isub_<L, R>(var lhs: L, rhs: R)
            operator imul_<L, R>(var lhs: L, rhs: R)
            operator idiv_<L, R>(var lhs: L, rhs: R)
            operator ifloordiv_<L, R>(var lhs: L, rhs: R)
            operator imod_<L, R>(var lhs: L, rhs: R)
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

        // Empty and spaced braces offer options and omit operand parameters and locals.
        for (site in listOf("total +={<caret>} step", "total +={ <caret> } step", "total +={<caret>}")) {
            val names = completions(meter + "fn f(var total: Meter, step: Meter) {\n    $site\n}")
            assertContainsElements(names, "mode", "clamp", "other")
            assertEquals(1, names.count { it == "mode" })
            assertDoesntContain(names, "lhs", "rhs", "total", "step")
        }

        // Selecting an option inserts `: ` and moves the caret to the value.
        myFixture.configureByText("sample.hgl", "module sample\n" + meter + "fn f(var total: Meter, step: Meter) {\n    total +={mo<caret>} step\n}")
        val variants = myFixture.completeBasic()
        if (variants != null) {
            val lookup = myFixture.lookup ?: error("expected compound option lookup")
            lookup.currentItem = lookup.items.single { it.lookupString == "mode" }
            myFixture.finishLookup(Lookup.NORMAL_SELECT_CHAR)
        }
        myFixture.checkResult("module sample\n" + meter + "fn f(var total: Meter, step: Meter) {\n    total +={mode: <caret>} step\n}")

        // Already-used options are omitted and filter viable candidates.
        val second = completions(meter + "fn f(var total: Meter, step: Meter) {\n    total +={clamp: true, <caret>} step\n}")
        assertContainsElements(second, "mode")
        assertDoesntContain(second, "clamp", "other")

        // Go to Declaration on a shared candidate option finds all declaring candidates; filtering narrows it.
        myFixture.configureByText("sample.hgl", "module sample\n" + meter + "fn f(var total: Meter, step: Meter) {\n    total +={mo<caret>de: .fast} step\n}")
        val sharedRef = myFixture.file.findReferenceAt(myFixture.caretOffset) as PsiPolyVariantReference
        val sharedTargets = sharedRef.multiResolve(false).mapNotNull { it.element as? HglParameter }
        assertSize(2, sharedTargets)
        assertTrue(sharedTargets.all { it.name == "mode" })

        // Quick Documentation on the option label shows the candidate's Args entry.
        val docTargets = HglDocumentationTargetProvider().documentationTargets(myFixture.file, myFixture.caretOffset)
        assertTrue(docTargets.any { it.computeDocumentationHint().orEmpty().contains("Rounding mode for the update.") })

        // Narrowed by `clamp`, `mode` resolves solely to the Meter candidate.
        myFixture.configureByText("sample.hgl", "module sample\n" + meter + "fn f(var total: Meter, step: Meter) {\n    total +={clamp: true, mo<caret>de: .fast} step\n}")
        val narrowed = myFixture.elementAtCaret as HglParameter
        assertEquals("mode", narrowed.name)
        assertTrue(narrowed.parentOfType<HglFunctionDecl>()!!.text.contains("lhs: Meter"))

        // All six compound operators complete and resolve (trailing parameter, const generic, configuration parameter).
        for ((op, option, expectedClass) in listOf(
            Triple("+=", "clamp", HglParameter::class.java),
            Triple("-=", "mode", HglParameter::class.java),
            Triple("*=", "scale", HglParameter::class.java),
            Triple("/=", "zero", HglParameter::class.java),
            Triple("//=", "zero", HglGenericParameter::class.java),
            Triple("%=", "strict", HglConfigurationParameter::class.java),
        )) {
            assertContainsElements(completions(meter + "fn f(var total: Meter, step: Meter) {\n    total $op{<caret>} step\n}"), option)
            myFixture.configureByText("sample.hgl", "module sample\n" + meter + "fn f(var total: Meter, step: Meter) {\n    total $op{<caret>$option: .fail} step\n}")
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
            val names = completions(meter + "fn f(var total: Meter, step: Meter) {\n    $line\n}")
            assertDoesntContain(names, "mode", "clamp", "other")
        }
        myFixture.configureByText("sample.hgl", "module sample\n" + meter + "fn f(var total: Meter, step: Meter) {\n    total +={lh<caret>s: step} step\n}")
        assertNull(myFixture.file.findReferenceAt(myFixture.caretOffset)?.resolve())
    }

    /**
     * Asserts exact Go to Declaration and Quick Documentation targets for the option under the caret.
     * Each expected entry is the candidate's header and the documentation only that candidate has.
     */
    private fun assertCompoundOptionTargets(source: String, expected: List<Pair<String, String>>) {
        myFixture.configureByText("sample.hgl", "module sample\n" + source)
        val reference = myFixture.file.findReferenceAt(myFixture.caretOffset) as PsiPolyVariantReference
        val targets = reference.multiResolve(false).map { it.element as HglNamedElement }
        val documentation = HglDocumentationTargetProvider().documentationTargets(myFixture.file, myFixture.caretOffset)
        assertEquals(source, expected.size, targets.size)
        assertEquals(source, expected.size, documentation.size)
        for ((header, text) in expected) {
            val target = targets.single { it.parentOfType<HglFunctionDecl>()!!.text.contains(header) }
            assertEquals(reference.canonicalText, target.name)
            val html = HglDocumentation.html(target)!!
            assertTrue(html, text in html)
            val matching = documentation.single { it.computeDocumentationHint() == HglDocumentation.html(target, brief = true) }
            assertNotNull(matching.computeDocumentation())
        }
        if (expected.size == 1) assertSame(targets.single(), myFixture.elementAtCaret)
        if (expected.isEmpty()) assertNull(reference.resolve())
    }

    fun testCompoundAssignmentOmitsCandidatesMissingAMandatoryOption() {
        val meter = """
            enum Mode { fast, exact }
            struct Meter { value: i64 }
            operator iadd_<L, R>(var lhs: L, rhs: R)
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
        val open = "impl const fn iadd_(var lhs" to "Open rounding."
        val gated = "impl const fn iadd_{gate: bool}" to "Gated rounding."
        fun body(statement: String) = "fn f(var total: Meter, step: Meter) {\n    $statement\n}"

        // GEN-6f: without `gate` only the open candidate is admitted; with it both declare `mode`, one `gate`.
        assertCompoundOptionTargets(meter + body("total +={mo<caret>de: .fast} step"), listOf(open))
        assertCompoundOptionTargets(meter + body("total +={gate: true, mo<caret>de: .fast} step"), listOf(gated))
        assertCompoundOptionTargets(meter + body("total +={ga<caret>te: true} step"),
            listOf("impl const fn iadd_{gate: bool}" to "Whether anything is added."))
        // Incomplete braces still offer the option that would admit the candidate.
        assertContainsElements(completions(meter + body("total +={mode: .fast, <caret>} step")), "gate")
        assertContainsElements(completions(meter + body("total +={<caret>} step")), "mode", "gate")
        assertContainsElements(completions(meter + body("total +={ga<caret>t: .fast} step")), "gate")
    }

    fun testCompoundAssignmentMandatoryTrailingAndGenericOptions() {
        val meter = """
            enum Mode { fast, exact }
            struct Meter { value: i64 }
            operator iadd_<L, R>(var lhs: L, rhs: R)
            /** Needs a mode.
            Args:
                clamp: Clamp with a mode.
            */
            impl const fn iadd_(var lhs: Meter, rhs: Meter, mode: Mode, clamp: bool = false) { lhs.value += rhs.value }
            /** Needs a policy.
            Args:
                clamp: Clamp with a policy.
            */
            impl const fn iadd_<const policy: Mode>(var lhs: Meter, rhs: Meter, clamp: bool = false) { lhs.value += rhs.value }
            /** Needs nothing: the operands bind N and `limit` is null when omitted.
            Args:
                clamp: Plain clamp.
            */
            impl const fn iadd_<const N: size>(var lhs: list<Meter, N>, rhs: list<Meter, N>, limit: i64?, clamp: bool = false) {}
        """.trimIndent() + "\n"
        val plain = "const N: size" to "Plain clamp."
        val moded = "mode: Mode, clamp" to "Clamp with a mode."
        val policed = "const policy: Mode" to "Clamp with a policy."
        fun body(braces: String) = "fn f(var total: Meter, step: Meter) {\n    total +={$braces} step\n}"

        assertCompoundOptionTargets(meter + body("cla<caret>mp: true"), listOf(plain))
        assertCompoundOptionTargets(meter + body("mode: .fast, cla<caret>mp: true"), listOf(moded))
        assertCompoundOptionTargets(meter + body("policy: .fast, cla<caret>mp: true"), listOf(policed))
        assertContainsElements(completions(meter + body("clamp: true, <caret>")), "mode", "policy", "limit")
    }

    fun testCompoundAssignmentVarAndSignalInputs() {
        val meter = """
            struct Meter { value: i64 }
            operator iadd_<L, R>(var lhs: L, rhs: R)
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
        val placed = "var target: i64?" to "Mode with a place."
        val ticked = "tick: signal, mode" to "Mode with a tick."
        val optional = "pulse: signal = null" to "Mode with optional signals."
        fun body(braces: String) = "fn f(var total: Meter, step: Meter) {\n    total +={$braces} step\n}"

        // FN-15: a `var` input is given even when nullable. UNIT-8: a `signal` is omitted only as `?` or `= null`.
        assertCompoundOptionTargets(meter + body("mo<caret>de: true"), listOf(optional))
        assertCompoundOptionTargets(meter + body("target: spare, mo<caret>de: true"), listOf(placed))
        assertCompoundOptionTargets(meter + body("tar<caret>get: spare"),
            listOf("var target: i64?" to "Where the count goes."))
        assertCompoundOptionTargets(meter + body("tick: step, mo<caret>de: true"), listOf(ticked))
        assertContainsElements(completions(meter + body("mode: true, <caret>")), "target", "tick", "pulse", "beat")
    }

    fun testCompoundAssignmentOptionDefaultedByTheIdentityIsNotMandatory() {
        val ops = """
            struct Meter { value: i64 }
            operator iadd_<L, R>{strict: bool = true, depth: i64}(var lhs: L, rhs: R)
            /** Inherits.
            Options:
                - `fast`: Skips the check.
            */
            impl const fn iadd_{strict: bool, depth: i64 = 1}(var lhs: Meter, rhs: Meter, fast: bool = false) {}
            fn f(var total: Meter, step: Meter) {
                total +={fa<caret>st: true} step
            }
        """.trimIndent()
        myFixture.configureByText("sample.hgl", "module sample\n" + ops)
        val fast = myFixture.elementAtCaret as HglParameter
        assertEquals("fast", fast.name)
        assertEquals(1, HglDocumentationTargetProvider()
            .documentationTargets(myFixture.file, myFixture.caretOffset).size)
    }

    fun testCompoundAssignmentIdentityNullDefaultReachesOnlyANullableOption() {
        // GEN-6g: `null`, grouped or not and over any line breaks (LEX-5), is no default for an `i64`.
        for (default in listOf("null", "( (null) )", "(\n    null\n)", "(  # why\n    (null)\n)", "\n    null")) {
            val meter = """
                struct Meter { value: i64 }
                operator iadd_<L, R>{limit: i64? = DEFAULT}(var lhs: L, rhs: R)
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
            val required = "iadd_{limit: i64}" to "Mode with a limit."
            val nullable = "iadd_{limit: i64?}" to "Mode with a nullable limit."
            fun body(braces: String) = "fn f(var total: Meter, step: Meter) {\n    total +={$braces} step\n}"

            assertCompoundOptionTargets(meter + body("mo<caret>de: true"), listOf(nullable))
            assertCompoundOptionTargets(meter + body("limit: 1, mo<caret>de: true"), listOf(required, nullable))
        }
    }

    fun testCompoundAssignmentRespectsImportsPublicOptionsAndTestScope() {
        myFixture.addFileToProject("ops.hgl", """
            module ops
            export operator iadd_<L, R>{strict: bool = true}(var lhs: L, rhs: R)
        """.trimIndent())
        myFixture.addFileToProject("meters.hgl", """
            module meters
            use ops::{iadd_}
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
        assertDoesntContain(inFunction, "trace")

        val inTest = completions(consumer + "test t {\n    var a = Meter(value: 1)\n    a +={<caret>} a\n}")
        assertContainsElements(inTest, "strict", "fast", "trace")

        // Shared public option navigates to the public operator declaration.
        myFixture.configureByText("sample.hgl", "module sample\n" + consumer + "fn f(var a: Meter, b: Meter) {\n    a +={str<caret>ict: true} b\n}")
        val target = myFixture.elementAtCaret as HglConfigurationParameter
        assertEquals("strict", target.name)
        assertInstanceOf(target.parentOfType<HglOperatorDecl>(), HglOperatorDecl::class.java)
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
    }
}
