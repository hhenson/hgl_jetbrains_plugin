package io.github.hhenson.hgl

import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.ParsingTestCase
import io.github.hhenson.hgl.parser.HglParserDefinition
import io.github.hhenson.hgl.psi.HglAppliedConstructorExpr
import io.github.hhenson.hgl.psi.HglAssertStmt
import io.github.hhenson.hgl.psi.HglBlock
import io.github.hhenson.hgl.psi.HglBraceLiteralExpr
import io.github.hhenson.hgl.psi.HglCallExpr
import io.github.hhenson.hgl.psi.HglComparisonExpr
import io.github.hhenson.hgl.psi.HglConstantDecl
import io.github.hhenson.hgl.psi.HglConstraintOption
import io.github.hhenson.hgl.psi.HglConstraintRelation
import io.github.hhenson.hgl.psi.HglDeltaExpr
import io.github.hhenson.hgl.psi.HglEnumDecl
import io.github.hhenson.hgl.psi.HglEqualityExpr
import io.github.hhenson.hgl.psi.HglExpr
import io.github.hhenson.hgl.psi.HglExpressionStmt
import io.github.hhenson.hgl.psi.HglFnExpr
import io.github.hhenson.hgl.psi.HglFunctionDecl
import io.github.hhenson.hgl.psi.HglFunctionReference
import io.github.hhenson.hgl.psi.HglIndexExpr
import io.github.hhenson.hgl.psi.HglKeyParts
import io.github.hhenson.hgl.psi.HglLocalDecl
import io.github.hhenson.hgl.psi.HglNamedType
import io.github.hhenson.hgl.psi.HglNativeProperty
import io.github.hhenson.hgl.psi.HglOperatorConfiguration
import io.github.hhenson.hgl.psi.HglOperatorDecl
import io.github.hhenson.hgl.psi.HglRaisesAssertion
import io.github.hhenson.hgl.psi.HglRequiresClause
import io.github.hhenson.hgl.psi.HglReturnStmt
import io.github.hhenson.hgl.psi.HglOrExpr
import io.github.hhenson.hgl.psi.HglStructDecl
import io.github.hhenson.hgl.psi.HglStructMember
import io.github.hhenson.hgl.psi.HglSwitchStmt
import io.github.hhenson.hgl.psi.HglTestDecl
import io.github.hhenson.hgl.psi.HglTypeExpansion
import io.github.hhenson.hgl.psi.HglTypeTestExpr
import io.github.hhenson.hgl.psi.HglTypes
import io.github.hhenson.hgl.psi.HglUnaryExpr
import io.github.hhenson.hgl.psi.HglUnclosedApplicationExpr
import io.github.hhenson.hgl.psi.HglUseAlias
import io.github.hhenson.hgl.psi.HglWarningAnnotation

/** Regressions for current HGL forms absent from the original plugin. */
class HglCurrentSyntaxTest : ParsingTestCase("parser", "hgl", HglParserDefinition()) {
    override fun getTestDataPath(): String = "src/test/testData"

    private fun accepted(text: String) = createPsiFile("current.hgl", text.trimIndent()).also {
        val errors = PsiTreeUtil.collectElementsOfType(it, PsiErrorElement::class.java)
        assertTrue(errors.joinToString { error -> error.errorDescription }, errors.isEmpty())
    }

    /** [accepted], where a documentation comment that serves as a line break documents nothing (layoutErrors). */
    private fun acceptedLayout(text: String) = createPsiFile("current.hgl", text.trimIndent()).also {
        val errors = layoutErrors(it)
        assertTrue(errors.joinToString { error -> error.errorDescription }, errors.isEmpty())
    }

    fun testCommentBreakSeparatesFileHeaderFromDeclaration() {
        for (header in listOf("module demo", "application demo")) {
            for (comment in listOf("/*", "/**")) {
                val declaration = "fn helper() {}"
                val file = accepted("$header $comment line\nbreak */ $declaration")
                assertEquals(declaration, PsiTreeUtil.getChildOfType(file, HglFunctionDecl::class.java)?.text)
                val invalid = createPsiFile("rejected.hgl", "$header $comment same line */ $declaration")
                assertNotNull(PsiTreeUtil.findChildOfType(invalid, PsiErrorElement::class.java))
            }
        }
    }

    fun testCommentBreakSeparatesTestContextMembers() {
        for (comment in listOf("/*", "/**")) {
            val file = accepted("module demo\ntest { fn first() {} $comment line\nbreak */ fn second() {} }")
            val helpers = PsiTreeUtil.findChildrenOfType(file, HglFunctionDecl::class.java)
            assertEquals(listOf("first", "second"), helpers.map { it.name })
            rejected("test { fn first() {} $comment same line */ fn second() {} }")
        }
    }

    fun testCommentBreakSeparatesNamedTestDeclarationsAndStatements() {
        for (comment in listOf("/*", "/**")) {
            val first = "fn first() {}"
            val second = "fn second() {}"
            val statement = "assert true"
            val gap = " $comment line\nbreak */ "
            val file = acceptedLayout("module demo\ntest sample { $first$gap$second$gap$statement }")
            val block = PsiTreeUtil.findChildOfType(file, HglTestDecl::class.java)?.block!!
            val members = block.children.filter { it is HglFunctionDecl || it is HglAssertStmt }
            assertEquals(listOf(first, second, statement), members.map { it.text })
            rejected("test sample { $first $comment same line */ $second\n$statement }")
            rejected("test sample { $first\n$second $comment same line */ $statement }")
        }
    }

    fun testCommentBreakSeparatesNativeProperties() {
        for (comment in listOf("/*", "/**")) {
            val file = accepted("module demo\nnative type Row { first: i64 $comment line\nbreak */ second: i64 }")
            val properties = PsiTreeUtil.findChildrenOfType(file, HglNativeProperty::class.java)
            assertEquals(listOf("first: i64", "second: i64"), properties.map { it.text })
            rejected("native type Row { first: i64 $comment same line */ second: i64 }")
        }
    }

    fun testStatementRecoveryStopsAtCommentBreak() {
        for (comment in listOf("/*", "/**")) {
            val gap = " $comment line\nbreak */ "
            val file = acceptedLayout("module demo\nfn f() { first()${gap}second() }")
            val statements = PsiTreeUtil.findChildrenOfType(file, HglExpressionStmt::class.java)
            assertEquals(listOf("first()", "second()"), statements.map { it.text })
            rejected("fn f() { first() $comment same line */ second() }")

            for ((body, diagnosticLength) in listOf("first();${gap}second()" to 0, "first()$gap;\nsecond()" to 1)) {
                val source = "module demo\nfn f() { $body }"
                val malformed = createPsiFile("malformed.hgl", source)
                val errors = layoutErrors(malformed)
                val semicolon = source.indexOf(';')
                assertEquals(source, listOf(TextRange(semicolon, semicolon + diagnosticLength)), errors.map { it.textRange })
                val function = PsiTreeUtil.findChildOfType(malformed, HglFunctionDecl::class.java)!!
                val recovered = function.block!!.children.filterIsInstance<HglExpressionStmt>()
                assertEquals(source, listOf("first()", "second()"), recovered.map { it.text })
            }
        }
    }

    fun testEnumSwitchAndNullableFields() {
        val file = accepted("""
            module current
            enum Side { buy, sell }
            struct Quote { side: Side? }
            const fn price(side: Side) -> i64 {
                switch side {
                    case .buy: return 1
                    case .sell: return 2
                }
            }
        """)
        assertEquals("Side", PsiTreeUtil.findChildOfType(file, HglEnumDecl::class.java)?.name)
    }

    fun testStrIsATypeAndMemberNameAndConvertIsTheTextConversion() {
        accepted("""
            module text
            struct Row { str: str }
            const fn render(x: i64) -> str => convert<str>(x)
            const fn field(row: Row) -> str => row.str
            const fn make(x: str) -> Row => Row(str: x)
            const fn wrap(x: any) -> any => x
            const fn encode(x: bytes) -> bytes => x
            const fn fail(x: str) -> error => error(message: x)
        """)
        rejected("const fn render(x: i64) -> str => str(x)")
        rejected("const fn render(x: i64) -> str { return str(x) }")
        rejected("const fn wrap(x: i64) -> any => any(x)")
        rejected("const fn encode(x: str) -> bytes => bytes(x)")
    }

    fun testConstIsAnOrdinaryCallableName() {
        val file = accepted("""
            module current
            const fn const(value: i64) -> i64 => value
            fn copy(value: i64) -> i64 => const(value)
        """)
        assertEquals("const", PsiTreeUtil.findChildOfType(file, HglFunctionDecl::class.java)?.name)
    }

    fun testTypeOfAcceptsOneExpressionAndPreservesOrdinaryNames() {
        val file = accepted("""
            module current
            const fn reflected(values: list<i64, 2>) -> Type => type(values[0] + 1)
            const fn ordinary(type: i64) -> i64 => type
        """)
        val node = PsiTreeUtil.findChildOfType(file, io.github.hhenson.hgl.psi.HglTypeOfExpr::class.java)
        assertEquals("type(values[0] + 1)", node?.text)
        rejected("const fn empty() -> Type => type()")
        rejected("const fn two(x: i64) -> Type => type(x, x)")
    }

    fun testOptionsInEval() {
        accepted("""
            module current
            fn ratio(value: f64) -> f64 {
                when { return 6.0 /{zero: .error} value }
            }
            test failure {
                assert raises("numeric.division_by_zero") { eval ratio(value: [0.0]) }
            }
        """)
    }

    fun testInequalityIsAConstraintRelation() {
        val file = accepted("""
            module demo.constraints
            const fn distinct<T, U>(a: T, b: U) -> bool requires T != U => true
            const fn nonzero<const n: i64>(x: i64) -> i64 requires n != 0 && n != 1 => x
        """)
        val relations = PsiTreeUtil.findChildrenOfType(file, HglConstraintRelation::class.java)
        assertEquals(listOf("!= U", "!= 0", "!= 1"), relations.map { it.text })
    }

    fun testCategoryKeywordsOnlyFollowMembership() {
        for (category in listOf("struct", "enum")) {
            accepted("""
                module demo.categories
                const fn one<T>(value: T) -> T requires T in $category => value
                const fn all<...Ts>(values: tuple<Ts>) -> bool
                    requires each T in types(Ts) { T in $category } => true
            """)
            for (constraint in listOf("T is $category", "T == $category", "T != $category",
                "T in {$category}", "$category in {T}")) {
                rejected("const fn f<T>(value: T) -> T requires $constraint => value")
            }
        }
        accepted("module demo\nconst fn f<T>(value: T) -> T requires T is i64 => value")
    }

    fun testCategoryBeforeExpectAndDeclarationRecovery() {
        for (category in listOf("struct", "abstract struct", "enum")) {
            for (gap in listOf(" ", "\n    ", " /* break\n */ ")) {
                val source = "module demo.categories\n" +
                    "const fn f<T>(value: T) -> bool requires T in$gap$category expect true raises \"bad\" => true"
                val file = accepted(source)
                val function = PsiTreeUtil.findChildOfType(file, HglFunctionDecl::class.java)!!
                assertEquals("T in$gap$category", function.requiresClause?.constraint?.text)
                assertEquals("true", function.expectClauseList.single().expr?.text)
            }
        }
        for (condition in listOf("{ true }", "value is Shape", "check(value)")) {
            val file = accepted("""
                module demo.categories
                const fn f<T>(value: T) -> bool requires T in
                    struct expect $condition raises "bad" => true
            """)
            val function = PsiTreeUtil.findChildOfType(file, HglFunctionDecl::class.java)!!
            assertEquals(condition, function.expectClauseList.single().expr?.text)
        }
        val broken = createPsiFile("recovery.hgl", """
            module demo.categories
            const fn f<T>(value: T) -> bool requires T in
            struct expect { value: i64 }
        """.trimIndent())
        assertNotNull(PsiTreeUtil.findChildOfType(broken, PsiErrorElement::class.java))
        assertEquals("expect", PsiTreeUtil.findChildOfType(broken, HglStructDecl::class.java)?.name)
    }

    fun testLoopMadeListInAConstantArgument() {
        accepted("""
            module demo.offsets
            fn first(const values: list<i64>) -> i64 { yield 0s: values[0] }
            fn wired() -> i64 => first([for i in 2..<4: i])
        """)
    }

    fun testToleranceConfigurationInBothOperatorSpellings() {
        val file = accepted("""
            module demo.tolerance
            const fn symbol(lhs: f64, rhs: f64) -> bool => lhs =={abs: 0.01} rhs
            const fn named(lhs: f64, rhs: f64) -> bool => eq_{abs: 0.01}(lhs, rhs)
        """)
        val options = PsiTreeUtil.findChildrenOfType(file, HglOperatorConfiguration::class.java)
        assertEquals(listOf("{abs: 0.01}", "{abs: 0.01}"), options.map { it.text })
    }

    fun testForwardedLawAndCapabilityMembership() {
        accepted("""
            module demo.laws
            operator schedule<C, W>(capability: C, at: W) requires C in {Scheduler, Alarm}
            const fn reduce<T, const associative: bool = associative(f)>(f: const fn(T, T) -> T, a: T, b: T) -> T
                requires associative in {true, false} => fold{associative: associative}(f, a, b)
        """)
    }

    fun testNativeTypesAndGenericDefaults() {
        accepted("""
            module current
            export native type Handle
            native impl const fn divide<const zero: Policy = .ieee>(a: f64, b: f64) -> f64
            requires zero in {.ieee, .nan}
        """)
    }

    fun testConstAsParameterAndTypeParameterNames() {
        accepted("""
            module current
            const fn identity<const>(value: const) -> const => value
            const fn named(const: i64) -> i64 => const
            const fn modified(const const: i64) -> i64 => const
            fn configured(value: f64) -> f64 => divide<.ieee>(value, 2.0)
        """)
    }

    fun testUnaryPrecedenceAndOptions() {
        val file = accepted("""
            module current
            const fn compute(a: i64, b: i64) -> i64 => -a + b
            const fn configured(a: i64) -> i64 => -{overflow: .error} a
        """)
        val unary = PsiTreeUtil.findChildOfType(file, io.github.hhenson.hgl.psi.HglUnaryExpr::class.java)
        assertEquals("-a", unary?.text)
    }

    fun testRunUsesItsTestMeaningOnlyInsideTestBodies() {
        val file = accepted("""
            module demo
            fn step(value: i64) -> i64 => value
            fn ordinary() -> i64 => step(1)
            @timeout(5s)
            integration_test live { let observation = run{length: 1s} ordinary() }
            fn also_ordinary() -> i64 => step(2)
        """)
        val runs = PsiTreeUtil.findChildrenOfType(file, io.github.hhenson.hgl.psi.HglRunExpr::class.java)
        assertEquals(listOf("run{length: 1s} ordinary()"), runs.map { it.text })
    }

    fun testApplicationStoreAndRunHaveDistinctNodes() {
        val file = accepted("""
            application demo.live
            inject global_state
            put(global_state, "limit", 2)
            run heartbeat()
        """)
        assertNotNull(PsiTreeUtil.findChildOfType(file, io.github.hhenson.hgl.psi.HglApplicationDecl::class.java))
        assertEquals("put(global_state, \"limit\", 2)", PsiTreeUtil.findChildOfType(file, io.github.hhenson.hgl.psi.HglStoreCall::class.java)?.text)
        assertEquals("run heartbeat()", PsiTreeUtil.findChildOfType(file, io.github.hhenson.hgl.psi.HglRunStatement::class.java)?.text)
    }

    fun testEvalRejectsReplayArgumentsOutsideTheTargetCall() {
        val file = createPsiFile("old.hgl", "module demo\ntest old { assert eval(target, value: [1]) == [1] }\n")
        assertFalse(PsiTreeUtil.findChildrenOfType(file, PsiErrorElement::class.java).isEmpty())
        accepted("module demo\ntest updated { assert eval target(value: [1]) == [1] }")
    }

    fun testConfiguredCallsReferencesAndRanges() {
        val file = accepted("""
            module demo
            fn adapt(f: fn(key: str) -> ref i64, ref price: i64) -> ref i64 => price
            fn ranges(n: i64) -> list<i64> => [for i in 0..<n: i + 1]
            fn choose(a: i64, b: i64, c: i64) -> bool => a < b > (c)
            fn probe(x: i64) => apply(op::scale<i64>, op::scale<i64>{places: 2}(x))
            integration_test live {
                inject run_config{length: 2s}
                let result_ = run{length: 1s} op::sample<i64>{places: 2}(x: 1)
            }
        """)
        assertEquals("op::scale<i64>", PsiTreeUtil.findChildOfType(file, io.github.hhenson.hgl.psi.HglFunctionReference::class.java)?.text)
        assertEquals("0..<n", PsiTreeUtil.findChildOfType(file, io.github.hhenson.hgl.psi.HglIterable::class.java)?.text)
    }

    fun testHeaderBracesAndParenthesizedConfiguredCalls() {
        accepted("""
            module demo
            fn pick(x: i64) -> bool {
                if (pred{limit: 2}(x)) { return true }
                if x >{limit: 2} 0 { return true }
                return false
            }
        """)
        rejected("fn pick(x: i64) { if pred{limit: 2}(x) { return x } }")
    }

    fun testConfiguredCallsInEachControlHeader() {
        val call = "scaled{by: 1}(1)"
        for (header in listOf("if %s == 1", "while %s == 1", "when %s == 1", "for item in %s", "switch %s")) {
            fun statement(expr: String) = "fn pick() { " + header.format(expr) + " {} }"
            accepted("module demo\n" + statement("($call)"))
            rejected(statement(call))
        }
        accepted("module demo\nfn pick(x: i64) { if x /{zero: .ieee} 2 == 1 {} }")
    }

    fun testHarnessOptionsInControlHeadersRequireGrouping() {
        val eval = "eval{length: 1us} ticks()"
        accepted("module demo\ntest observed { if ($eval) == [1] {} }")
        rejected("test observed { if $eval == [1] {} }")
        val run = "run{length: 1s} ticks()"
        accepted("module demo\nintegration_test observed { if ($run) == [1] {} }")
        rejected("integration_test observed { if $run == [1] {} }")
    }

    fun testNullableTypesInConstraintSets() {
        accepted("""
            module bounds
            struct Price { amount: i64 }
            const fn guarded<T>(value: T) -> T
                requires T in {i64?, Price?, list<Price>?, tuple<>?, dict<str, Price?>} => value
        """)
        rejected("const fn invalid<T>(x: T) -> T requires T in {3?} => x")
    }

    fun testCollectionBracesAndEmptyTuple() {
        val file = accepted("""
            module literals
            struct Point { x: i64 }
            struct Token { if: i64 }
            const fn take(p: Point) -> i64 => p.x
            const fn f(xs: tuple<> = ()) -> tuple<> => xs
            const fn examples(x: i64) {
                let empty: set<i64> = {,}
                let prices: dict<str, i64> = {:}
                let one = {x,}
                let many = {x, x + 1,}
                let keyed = {x + 1: ({x,}), x: {,},}
                let point: Point = {x: 3}
                let keyword_field: Token = {if: 1}
                let entries = ["bid": 4, "ask": 7, "bid": 9]
                let nested: list<dict<str, Point>> = [{:}, {"a": {x: 1}}]
                let grouped = {x}
                let block = {}
                let unit: tuple<> = ()
                f(())
                f()
                return take({x: 3})
            }
        """)
        val literals = PsiTreeUtil.findChildrenOfType(file, HglBraceLiteralExpr::class.java)
        assertSize(13, literals)
        assertFalse(literals.any { it.text in listOf("{x}", "{}") })
        for (invalid in listOf("{a, b: 2}", "{a: 1, b}", "{:,}", "{,a}", "{a:}")) {
            rejected("const fn wrong() => $invalid")
        }
    }

    fun testBraceOperandsPreserveOperatorOptionsAndControlHeaders() {
        val file = accepted("""
            module literals
            struct Point { x: i64 }
            const fn demo(p: Point, items: set<i64>, x: i64, price: f64) {
                let s = items == {x,}
                let same = p == ({x: 3})
                let configured = price =={abs: 0.01} price
                if ({x,} == {x,}) {}
            }
        """)
        assertSize(4, PsiTreeUtil.findChildrenOfType(file, HglBraceLiteralExpr::class.java))
        assertSize(1, PsiTreeUtil.findChildrenOfType(file, HglOperatorConfiguration::class.java))
        accepted("module literals\nconst fn blocks() => { let x: i64 = 1\n f<A, B>(x) }")
        accepted("module literals\nconst fn keys() => { f<A, B>(1): 2 }")
        rejected("const fn cases() { if {1,} {} }")
    }

    fun testIfTakesNoOptions() {
        accepted("module m\nfn f(tick_on_change: bool) => if tick_on_change { 1 } else { 2 }")
        fun firstError(body: String): PsiErrorElement {
            val file = createPsiFile("missing.hgl", "module m\nfn f(side: bool, a: i64) { $body }")
            return PsiTreeUtil.collectElementsOfType(file, PsiErrorElement::class.java).minBy { it.textOffset }
        }
        val missing = firstError("if{}")
        val retired = firstError("if{tick_on_change: false} side { a }")
        assertEquals(missing.textRange, retired.textRange)
        assertEquals(missing.errorDescription, retired.errorDescription)

        for (invalid in listOf(
            "if {tick_on_change: false,} side { a }",
            "if side { a } else if{tick_on_change: false} side { a }",
            "if{} side { a }", "if{sample: false} side { a }", "if { side } { a }",
        )) {
            rejected("fn f(side: bool, a: i64) { $invalid }")
        }
    }

    fun testOneLineBreakBeforeBodies() {
        for (source in listOf(
            "struct S|{ value: i64 }", "enum E|{ a, b }",
            "fn f<T>(x: T) -> T requires T in {i64, f64}|{ return x }",
            "native fn f()|{ when; }", "native type S|{ value: i64 }",
            "test t|{ assert true }", "integration_test t|{ assert true }",
            "test|{ test nested|{ assert true } }",
            "fn f() { start|{}\nwhen|{}\nwhen ready|{}\nstop|{} }",
            "fn f() { for item in items|{}\nwhile ready|{}\nwhile|{} }",
            "fn f() { if ready|{} else if again|{} else|{} }",
            "fn f() { let g = fn(a: i64) -> i64|{ return a } }",
        )) {
            accepted("module demo\n" + source.replace("|", "\n"))
            rejected(source.replace("|", "\n\n"))
        }
        accepted("module demo\nfn f() /* one\nlogical\nbreak */ {}")
        accepted("module demo\nfn f() => apply(fn(x: i64)\n\n{ return x })")
        rejected("fn f() => apply(fn() { if ready\n\n{ step() } })")
        rejected("fn f() /* one\nbreak */\n{}")
        rejected("test sample\n# blank line\n{}")
    }

    fun testCommentBreakSeparatesTopLevelDeclarations() {
        val first = "const first: i64 = 1"
        val second = "const second: i64 = 2"
        for (gap in listOf(" /* line\nbreak */ ", " /** line\nbreak */ ")) {
            val file = accepted("module demo\n$first$gap$second")
            val declarations = PsiTreeUtil.getChildrenOfTypeAsList(file, HglConstantDecl::class.java)
            assertEquals(listOf("first", "second"), declarations.map { it.name })
        }
        rejected("$first /* same line */ $second")
    }

    fun testCommentBreakSeparatesStructFields() {
        for (gap in listOf(" /* line\nbreak */ ", " /** line\nbreak */ ")) {
            val file = accepted("module demo\nstruct Row { first: i64${gap}second: i64 }")
            val fields = PsiTreeUtil.findChildrenOfType(file, HglStructMember::class.java)
            assertEquals(listOf("first", "second"), fields.map { it.name })
        }
        rejected("struct Row { first: i64 /* same line */ second: i64 }")
    }

    fun testMalformedDeclarationAfterCommentBreakKeepsNextSibling() {
        val first = "const first: i64 = 1"
        val third = "const third: i64 = 3"
        for (gap in listOf(" /* line\nbreak */ ", " /** line\nbreak */ ")) {
            for ((malformed, unexpected) in listOf("const second: i64 = ?" to "?", "const second i64 = 2" to "i64")) {
                val prefix = "module demo\n$first$gap"
                val text = "$prefix$malformed\n$third"
                val file = createPsiFile("malformed.hgl", text)
                assertMalformedItemError(file, unexpected, prefix.length + malformed.indexOf(unexpected))
                val declarations = PsiTreeUtil.getChildrenOfTypeAsList(file, HglConstantDecl::class.java)
                assertEquals(text, listOf(first, third), listOf(declarations.first(), declarations.last()).map { it.text })
                assertEquals(text, "third", declarations.last().name)
            }
        }
    }

    fun testMalformedFieldAfterCommentBreakKeepsNextSibling() {
        for (gap in listOf(" /* line\nbreak */ ", " /** line\nbreak */ ")) {
            // The typed-field branch rolls back to the colon when the type is invalid.
            for ((malformed, unexpected) in listOf("second: ?" to ":", "second i64" to "i64")) {
                val prefix = "module demo\nstruct Row {\n    first: i64$gap"
                val text = "$prefix$malformed\n    third: i64\n}"
                val file = createPsiFile("malformed.hgl", text)
                assertMalformedItemError(file, unexpected, prefix.length + malformed.indexOf(unexpected))
                val fields = PsiTreeUtil.findChildrenOfType(file, HglStructMember::class.java).toList()
                assertEquals(text, listOf("first: i64", "third: i64"), listOf(fields.first(), fields.last()).map { it.text })
                assertEquals(text, "third", fields.last().name)
            }
        }
    }

    private fun assertMalformedItemError(file: PsiElement, unexpected: String, offset: Int) {
        val errors = PsiTreeUtil.collectElementsOfType(file, PsiErrorElement::class.java)
        val diagnostics = errors.joinToString("\n") { "${it.textRange} ${it.errorDescription}" }
        val source = file.text
        val message = "$source\n$diagnostics"
        assertEquals(message, 1, errors.size)
        val error = errors.single()
        // A zero-width PSI diagnostic can start before the whitespace leading to the token.
        val previousTokenEnd = source.take(offset).trimEnd().length
        assertTrue(message, error.textRange.startOffset in previousTokenEnd..offset)
        assertTrue(message, error.errorDescription.endsWith("got '$unexpected'"))
    }

    fun testSwitchAndRaisesOwnTheirBodiesAcrossOneLineBreak() {
        for (selector in listOf("(x)", " -x", " .buy", "(x).field", "(x, y)")) {
            for (gap in listOf(" ", "\n", " /* one\nbreak */ ")) {
                val body = "{ default: step() }"
                val file = accepted("module demo\nfn f() { switch$selector$gap$body }")
                val statement = PsiTreeUtil.findChildOfType(file, HglSwitchStmt::class.java)
                assertEquals("switch$selector$gap$body", statement?.text)
            }
        }
        for (gap in listOf(" ", "\n", " /* one\nbreak */ ")) {
            val text = """raises("value.missing_key")""" + gap + "{ work() }"
            val file = accepted("module demo\ntest t { assert $text }")
            val assertion = PsiTreeUtil.findChildOfType(file, HglRaisesAssertion::class.java)
            assertEquals(text, assertion?.text)
        }
        accepted("module demo\nfn f() { switch\n(x) { default: step() } }")
        accepted("module demo\ntest t { assert\nraises(\"error\") { work() } }")
        rejected("fn f() { switch\n\n(x) { default: step() } }")
        rejected("test t { assert\n\nraises(\"error\") { work() } }")
        rejected("fn f() { switch(x)\n\n{ default: step() } }")
        rejected("test t { assert raises(\"error\")\n\n{ work() } }")
        rejected("fn f() { switch(x) }")
        rejected("test t { assert raises(x) == 1 }")
        for (call in listOf("raises (x)", "raises()", "raises(x, y)", "raises(code: x)")) {
            rejected("test t { assert $call { work() } }")
        }
    }

    fun testSwitchLabelsAfterSameLineReturns() {
        val file = accepted("""
            module demo
            fn f(x: i64) { switch x { case 1: return case 2: return default: return x } }
        """.trimIndent())
        val switch = PsiTreeUtil.findChildOfType(file, HglSwitchStmt::class.java)!!
        assertEquals(listOf("case 1: return", "case 2: return"), switch.switchCaseList.map { it.text })
        assertEquals("default: return x", switch.switchDefault?.text)
    }

    fun testSwitchLabelBoundaryPreservesContextualNamesAndStatementSeparators() {
        val file = accepted("""
            module demo
            fn f(x: i64, case: i64, default: i64) {
                switch x {
                    case 1: return case
                    default: return default
                }
            }
            fn g(case: i64) { return case }
        """.trimIndent())
        val returns = PsiTreeUtil.findChildrenOfType(file, HglReturnStmt::class.java)
        assertEquals(listOf("return case", "return default", "return case"), returns.map { it.text })

        rejected("fn f() { switch x { case 1: return step() other() default: return } }")
        rejected("fn f() { switch x { case 1: when x { return default: return } } }")
        rejected("fn f() { return case 1: return }")
    }

    fun testReservedSwitchAndRaisesAsMemberNamesAndLabels() {
        for (word in listOf("switch", "raises")) {
            accepted("""
                module demo
                struct Packet { $word: i64 }
                enum Mode { $word }
                fn f(p: Packet) => Packet($word: p.$word)
                fn selected() => choose<.$word>()
            """)
            for (declaration in listOf(
                "fn $word() {}", "struct $word {}", "fn f($word: i64) {}",
                "fn f() { let $word = 1 }", "fn f() => $word()",
            )) rejected(declaration)
        }
    }

    fun testStripNullTypesInRequirements() {
        val file = accepted("""
            module demo.strip_null
            const fn stripped<T>(value: T) -> bool requires strip_null(T) == i64 => true
            operator keyed<K, ...Ps, ...As>(
                f: fn(...{Ps}) -> i64,
                args: ...{As for f},
            ) -> dict<K, i64>
                requires any arg in arg_keys(As) {
                    As[arg] in {dict<K, Ps[arg]>, dict<K, strip_null(Ps[arg])>}
                }
            const fn nested<T>(value: T) -> bool requires strip_null(list<T?>) == list<i64?> => true
            const fn strip_null(value: i64) -> i64 => value
            const fn ordinary() -> i64 => strip_null(1)
        """)
        val types = PsiTreeUtil.findChildrenOfType(file, io.github.hhenson.hgl.psi.HglStripNullType::class.java)
        assertEquals(listOf("strip_null(T)", "strip_null(Ps[arg])", "strip_null(list<T?>)"), types.map { it.text })
    }

    fun testStripNullRollbackPreservesConstraintCallsAndNamedTypes() {
        val file = accepted("""
            module demo.strip_null_rollback
            const fn called() -> bool requires strip_null(1) == 1 => true
            const fn bare(value: strip_null) -> i64 => 1
            const fn generic(value: strip_null<i64>) -> i64 => 1
        """)
        val call = PsiTreeUtil.findChildOfType(file, io.github.hhenson.hgl.psi.HglConstraintCall::class.java)
        assertEquals("strip_null(1)", call?.text)
        val named = PsiTreeUtil.findChildrenOfType(file, io.github.hhenson.hgl.psi.HglNamedType::class.java).map { it.text }
        assertTrue(named.toString(), named.containsAll(listOf("strip_null", "strip_null<i64>")))
        assertEmpty(PsiTreeUtil.findChildrenOfType(file, io.github.hhenson.hgl.psi.HglStripNullType::class.java))
    }

    fun testAbstractStructAndFieldTypeConstraints() {
        accepted("""
            module demo.constraints
            abstract struct Base {}
            struct Row { value: i64 }
            operator leaf<T>(value: T) -> str
            const fn abstract_only<S>(value: S) -> bool requires S in abstract struct => true
            const fn fields<S>(value: S) -> bool
                requires each T in field_types(S) { leaf(T) -> str } => true
            const fn concrete_fields<S>(value: S) -> bool
                requires S in struct && each T in field_types(S) { leaf(T) -> str } => true
        """)
    }

    fun testConstraintCallParameterModifiersAndVarDeclarations() {
        accepted("""
            module demo.requirements
            operator bump<T>(var value: T, by: T)
            fn write<T>(var target: endpoint<T>, value: T) {}
            const fn twice<T>(var total: T, by: T)
                requires bump(var T, T) {
                bump(total, by)
                bump(total, by)
            }
            const fn no_place<T>(value: T) -> bool requires !bump(var T) => true
            const fn constant<T>(value: T) -> bool requires bump(const T, T) => true
            const fn numeric_constant() -> bool requires bump(const i64, i64) => true
            operator getattr_<S, V>(value: S, const name: str) -> V
            const fn named_constant<T>(value: T) -> bool requires getattr_(T, const str) => true
            const fn bare_const(const: bool) -> bool requires bump(const) => true
        """)
    }

    fun testConfiguredCompoundAssignmentsAndPlaceWrites() {
        val file = accepted("""
            module demo.assignments
            struct Point { x: f64 }
            struct Level { qty: f64 }
            struct Book { rows: list<Level> }
            struct FlagBox { flag: bool }
            impl const fn getattr_(value: FlagBox, const name: str) -> bool => value.flag
            fn update(var count: i64, step: i64, var total: i64, b: i64,
                var point: Point, var row: list<i64>, var next: Book, by: f64, at: i64, price: f64) {
                count //={zero: .fail} step
                total +={mode: .fast} b
                point += ({x: 1.0})
                row[-1] = 0
                next.rows[1].qty += by
                setitem_{outside: .skip}(next, at, price)
            }
        """)
        val options = PsiTreeUtil.findChildrenOfType(file, HglOperatorConfiguration::class.java)
        assertEquals(listOf("{zero: .fail}", "{mode: .fast}", "{outside: .skip}"), options.map { it.text })
        assertSize(1, PsiTreeUtil.findChildrenOfType(file, HglBraceLiteralExpr::class.java))
    }

    fun testIncompleteAuditedFormsRecoverAtFollowingItems() {
        val file = createPsiFile("recovery.hgl", """
            module demo.recovery
            const fn broken<T>(value: T) -> T
                requires bump(var
            fn after_constraint() => 1
            fn broken_assignment() {
                count +={
                let after_assignment = 1
            }
        """.trimIndent())
        assertFalse(PsiTreeUtil.collectElementsOfType(file, PsiErrorElement::class.java).isEmpty())
        val functions = PsiTreeUtil.findChildrenOfType(file, HglFunctionDecl::class.java).map { it.name }
        assertTrue(functions.toString(), functions.containsAll(listOf("after_constraint", "broken_assignment")))
        val locals = PsiTreeUtil.findChildrenOfType(file, HglLocalDecl::class.java).map { it.name }
        assertTrue(locals.toString(), locals.contains("after_assignment"))
    }

    fun testAtomicNullableDeltaConstructors() {
        val file = accepted("""
            module examples.deltas
            struct Page {
                lines: atomic<list<i64>?>
                title: str
            }
            const fn none() -> delta<Page> => delta<Page>()
            const fn nulled() -> delta<Page> => delta<Page>(lines: delta<atomic<list<i64>?>>())
            const fn filled() -> delta<Page> => delta<Page>(lines: delta<atomic<list<i64>?>>(value: [1, 2]))
            const fn bare() -> delta<Page> => delta<Page>(lines: [1, 2])
            const fn at() -> delta<list<atomic<list<i64>?>>> =>
                delta<list<atomic<list<i64>?>>>(updated: [0: delta<atomic<list<i64>?>>()])
            const fn pair() -> delta<atomic<tuple<i64, str>?>> =>
                delta<atomic<tuple<i64, str>?>>(value: (1, "a"))
            const fn nested_struct() -> delta<dict<str, atomic<Page?>>> =>
                delta<dict<str, atomic<Page?>>>(updated: ["front": delta<atomic<Page?>>()])
            const fn scalar() -> delta<atomic<i64?>> => delta<atomic<i64?>>(value: 7)
        """)
        val deltas = PsiTreeUtil.findChildrenOfType(file, HglDeltaExpr::class.java).map { it.text }
        assertTrue(
            deltas.toString(),
            deltas.containsAll(listOf(
                "delta<Page>()",
                "delta<atomic<list<i64>?>>()",
                "delta<atomic<list<i64>?>>(value: [1, 2])",
                "delta<Page>(lines: [1, 2])",
                "delta<atomic<tuple<i64, str>?>>(value: (1, \"a\"))",
                "delta<atomic<Page?>>()",
                "delta<atomic<i64?>>(value: 7)",
            )),
        )
    }

    /** GEN-10 (#71, hgl_spec#352): a type pack among type arguments is written as an expansion. */
    fun testTypePackExpansionAmongTypeArguments() {
        val file = accepted("""
            module examples.pack_expansion
            struct Pair<A, B> { first: A }
            struct Row<...Ts> { cells: tuple<...Ts> }
            struct Tagged<...Ts> { cells: tuple<str, ...Ts> }
            const fn row<...Ts>(value: tuple<...Ts>) -> Row<...Ts> => Row<...Ts>(cells: value)
            const fn columns<...Ts>(value: tuple<...list<Ts>>) -> tuple<...list<Ts>> => value
            const fn relay<...Us>(xs: tuple<...Us>) -> tuple<...Us> => echo<...Us>(xs)
            const fn split<...As, ...Bs>(value: tuple<...As, ...Bs>) -> bool => true
            const fn flagged<...Ts>(xs: tuple<...Ts>) -> bool {
                let p: Pair<bool, ...Ts>? = null
                return true
            }
            const fn same<...Ks>(value: tuple<...Ks>) -> bool requires tuple<...Ks> == tuple<i64, str> => true
        """)
        val expansions = PsiTreeUtil.findChildrenOfType(file, HglTypeExpansion::class.java).map { it.text }
        assertEquals(listOf("...Ts", "...Ts", "...Ts", "...Ts", "...Ts", "...list<Ts>", "...list<Ts>",
            "...Us", "...Us", "...Us", "...As", "...Bs", "...Ts", "...Ts", "...Ks", "...Ks"), expansions)
        val applications = PsiTreeUtil.findChildrenOfType(file, HglAppliedConstructorExpr::class.java).map { it.text }
        assertEquals(listOf("Row<...Ts>(cells: value)", "echo<...Us>(xs)"), applications)
        rejected("const fn keys<...Ks>(value: tuple<...{Ks}>) -> bool => true")
        rejected("const fn none<...Ts>(value: tuple<...>) -> bool => true")
        rejected("const fn spread<...Ts>(value: list<...Ts>) -> bool => true")
    }

    /** EXPR-21: `x in c` is a comparison; LEX-5: it continues onto a new line only inside a group. */
    fun testMembershipIsAComparison() {
        val file = accepted("""
            module examples.membership
            const fn closed_on(closed: set<date>, day: date) -> bool => day in closed
            const fn has_limit(limits: dict<str, i64>, name: str, n: i64) -> bool => (name, n) in limits
            const fn small(n: i64) -> bool => n in {1, 2, 3}
            const fn open_today(day: date, closed: set<date>) -> bool => !(day in closed)
            const fn either(a: i64, xs: list<i64>, ys: list<i64>) -> bool => a + 1 in xs || a in ys
            fn bucket(n: i64) -> str {
                if n in ({1, 2, 3}) { return "small" }
                let near = (n
                    in {4, 5})
                return "large"
            }
            test entries {
                assert ("a", 1) in {"a": 1}
                for k in [1, 2] { assert k in [1, 2] }
            }
        """)
        val memberships = PsiTreeUtil.findChildrenOfType(file, HglComparisonExpr::class.java)
            .filter { it.node.findChildByType(HglTypes.IN_KW) != null }
        assertEquals(listOf("day in closed", "(name, n) in limits", "n in {1, 2, 3}", "day in closed",
            "a + 1 in xs", "a in ys", "n in ({1, 2, 3})", "n\n        in {4, 5}", "(\"a\", 1) in {\"a\": 1}", "k in [1, 2]"),
            memberships.map { it.text })
        val either = PsiTreeUtil.findChildrenOfType(file, HglOrExpr::class.java).single()
        assertEquals(2, either.children.count { it is HglComparisonExpr })
        // EXPR-21 reads any collection expression; `arg_keys`'s arity is the compiler's (was a parse rejection).
        val keys = accepted("module demo\nfn wrong() => combine(a in arg_keys(a, b))")
        assertEquals("a in arg_keys(a, b)", PsiTreeUtil.findChildOfType(keys, HglComparisonExpr::class.java)?.text)
        // Outside a group `in` first on its line continues nothing.
        rejected("const fn found(x: i64, xs: list<i64>) -> bool {\n    let found = x\n        in xs\n    return found\n}")
        rejected("const fn found(x: i64, xs: list<i64>) -> bool => x\n    in xs")
        rejected("const fn found(x: i64, xs: list<i64>) -> bool => x in")
    }

    fun testContextualMembershipRespectsLogicalBreaks() {
        for (gap in listOf("\n", " /* line\nbreak */ ", " /** line\nbreak */ ")) {
            val file = acceptedLayout("module demo\nfn f() { let a = x${gap}in(xs) }")
            val local = PsiTreeUtil.findChildrenOfType(file, HglLocalDecl::class.java).single()
            val statement = PsiTreeUtil.findChildrenOfType(file, HglExpressionStmt::class.java).single()
            assertEquals("x", PsiTreeUtil.getChildOfType(local, HglExpr::class.java)?.text)
            assertEquals("in(xs)", PsiTreeUtil.getChildOfType(statement, HglCallExpr::class.java)?.text)
        }

        val file = acceptedLayout("""
            module demo
            fn f() {
                let inline = x /* same line */ in xs
                let grouped = (x /* line
                break */ in xs)
            }
        """)
        val memberships = PsiTreeUtil.findChildrenOfType(file, HglComparisonExpr::class.java)
        assertEquals(listOf("x /* same line */ in xs", "x /* line\n    break */ in xs"), memberships.map { it.text })
    }

    /** GEN-14a/c: a value argument is a constant expression and a `>` at its own level closes the list. */
    fun testConstantExpressionGenericArguments() {
        val file = accepted("""
            module examples.generic_argument_closers
            struct Box<T> { value: T }
            const limit: i64 = 2
            const fn flagged<const on: bool>() -> bool => on
            const fn both<const a: bool, const b: bool>() -> bool => a && b
            test generic_argument_closers {
                assert flagged<(limit > 1)>()
                assert flagged<limit >= 1>()
                assert flagged<limit == 2 && !(limit != 3)>()
                assert both<(limit > 1), limit <= 3>() || limit < 3
                let nested: Box<Box<i64>> = Box(value: Box(value: 1))
                let deep: list<list<i64>> = [[1]]
            }
        """)
        val applications = PsiTreeUtil.findChildrenOfType(file, HglAppliedConstructorExpr::class.java).map { it.text }
        assertEquals(listOf("flagged<(limit > 1)>()", "flagged<limit >= 1>()", "flagged<limit == 2 && !(limit != 3)>()",
            "both<(limit > 1), limit <= 3>()"), applications)
        val comparisons = PsiTreeUtil.findChildrenOfType(file, HglComparisonExpr::class.java).map { it.text }
        assertEquals(listOf("limit > 1", "limit >= 1", "limit > 1", "limit <= 3", "limit < 3"), comparisons)
        // LEX-27, asked twice of a constructor: no gap before `<` or before `(`.
        rejected("const fn gap() -> i64 => Box <i64>(value: 1).value")
        rejected("const fn gap() -> i64 => Box<i64> (value: 1).value")
    }

    fun testBracedGenericArgumentsInCallsAndReferences() {
        val argument = "if true { 1 } else { 2 }"
        val file = accepted("""
            module examples.braced_arguments
            struct Grid<const K: i64> { cell: i64 }
            const fn make() -> Grid<1> => Grid<$argument>(cell: 3)
            fn pass() {
                use_it(lib::choose<$argument>, recent<$argument>{path: "venue.b"})
                use_it(recent<$argument>{path: "venue.b"}("ABC"))
                use_it(Grid<{ 1 }>(cell: 3))
            }
        """)
        assertEquals(listOf("Grid<$argument>(cell: 3)", """recent<$argument>{path: "venue.b"}("ABC")""",
            "Grid<{ 1 }>(cell: 3)"), PsiTreeUtil.findChildrenOfType(file, HglAppliedConstructorExpr::class.java).map { it.text })
        assertEquals("lib::choose<$argument>", PsiTreeUtil.findChildrenOfType(file, HglFunctionReference::class.java).single().text)
        assertEquals("""recent<$argument>{path: "venue.b"}""",
            PsiTreeUtil.findChildrenOfType(file, io.github.hhenson.hgl.psi.HglInterfaceReference::class.java).single().text)
        rejected("const fn gap() => Grid<$argument> (cell: 3)")
    }

    fun testBracedArgumentWithGapBeforeParenthesisIsAComparison() {
        for (gap in listOf(" ", "/* comment */")) {
            val expression = "x<{ 1 }>${gap}(y)"
            val file = accepted("module demo\nconst fn compare(x: i64, y: i64) -> bool => $expression")
            assertNull(PsiTreeUtil.findChildOfType(file, HglAppliedConstructorExpr::class.java))
            val function = PsiTreeUtil.findChildOfType(file, HglFunctionDecl::class.java)!!
            assertTrue(function.expr is HglComparisonExpr)
            assertEquals(expression, function.expr?.text)
        }
    }

    fun testBlockAfterBracedArgumentIsAComparisonOperand() {
        for (expression in listOf("x<{ 1 }> { 2 }", "x<{ 1 }>{ 2 }", "x<{ 1 }> { y }", "x<{ 1 }> { f(y) }", "x<y> { 2 }")) {
            for (source in listOf("fn compare(x: i64, y: i64) -> bool => $expression",
                "fn compare(x: i64, y: i64) -> bool { return $expression }",
                "fn compare(x: i64, y: i64) => use_it($expression, $expression)")) {
                val file = accepted("module demo\n$source")
                assertNull(source, PsiTreeUtil.findChildOfType(file, HglAppliedConstructorExpr::class.java))
                assertNull(source, PsiTreeUtil.findChildOfType(file, io.github.hhenson.hgl.psi.HglInterfaceReference::class.java))
                val comparisons = PsiTreeUtil.findChildrenOfType(file, HglComparisonExpr::class.java).map { it.text }
                assertTrue("$source: $comparisons", expression in comparisons)
            }
        }
    }

    fun testConfigurationAfterBracedArgument() {
        val file = accepted("""
            module examples.braced_configuration
            fn pass() {
                use_it(Grid<{ 1 }>{mode: true}(cell: 3))
                use_it(Grid<{ 1 }> {mode: if true { 1 } else { 2 }}(cell: 4))
                use_it(recent<{ 1 }>{path: "a"}, 1)
                use_it(source: recent<{ 1 }> {path: "b"})
            }
        """)
        assertEquals(listOf("Grid<{ 1 }>{mode: true}(cell: 3)", "Grid<{ 1 }> {mode: if true { 1 } else { 2 }}(cell: 4)"),
            PsiTreeUtil.findChildrenOfType(file, HglAppliedConstructorExpr::class.java).map { it.text })
        assertEquals(listOf("""recent<{ 1 }>{path: "a"}""", """recent<{ 1 }> {path: "b"}"""),
            PsiTreeUtil.findChildrenOfType(file, io.github.hhenson.hgl.psi.HglInterfaceReference::class.java).map { it.text })
        rejected("const fn gap() => Grid<{ 1 }>{mode: true} (cell: 3)")
    }

    /** LEX-5/21: a break inside a comment is ignored within a configuration. */
    fun testCommentBreakInConfigurationAfterGenericArguments() {
        val note = "/* note\n */"
        for (arguments in listOf("{ 1 }", "1")) {
            for (options in listOf("{mode $note: true}", "{$note mode: true}", "{mode: true $note}")) {
                val call = "Grid<$arguments>$options(cell: 3)"
                assertEquals(call, PsiTreeUtil.findChildOfType(accepted("module demo\nfn pass() => $call"),
                    HglAppliedConstructorExpr::class.java)?.text)
                val reference = "recent<$arguments>$options"
                assertEquals(reference, PsiTreeUtil.findChildOfType(accepted("module demo\nfn pass() => use_it($reference)"),
                    io.github.hhenson.hgl.psi.HglInterfaceReference::class.java)?.text)
            }
        }
    }

    fun testGenericArgumentComparisonAndNestedTypePsi() {
        val file = accepted("""
            module examples.generic_argument_comparisons
            struct Box<T> { value: T }
            const limit: i64 = 2
            const fn flagged<const on: bool>() -> bool => on
            test generic_arguments {
                assert flagged<limit < 3>()
                assert flagged<cfg::limit == 2>()
                assert flagged<0<limit>()
                let nested = Box<Box<i64>>(value: Box(value: 1))
            }
        """)
        val applications = PsiTreeUtil.findChildrenOfType(file, HglAppliedConstructorExpr::class.java).toList()
        assertEquals(listOf("flagged<limit < 3>()", "flagged<cfg::limit == 2>()", "flagged<0<limit>()",
            "Box<Box<i64>>(value: Box(value: 1))"), applications.map { it.text })
        val (lessThan, equality, adjacentLessThan, nested) = applications.map {
            requireNotNull(it.genericArguments).genericArgumentList.single()
        }
        assertEquals("limit < 3", PsiTreeUtil.getChildOfType(lessThan, HglComparisonExpr::class.java)?.text)
        assertEquals("cfg::limit == 2", PsiTreeUtil.getChildOfType(equality, HglEqualityExpr::class.java)?.text)
        assertEquals("0<limit", PsiTreeUtil.getChildOfType(adjacentLessThan, HglComparisonExpr::class.java)?.text)
        val inner = PsiTreeUtil.findChildOfType(nested, HglNamedType::class.java)!!
        assertEquals("Box<i64>", inner.text)
        assertEquals("i64", inner.genericArguments?.genericArgumentList?.single()?.text)
    }

    /** GEN-14: a `<` after a dot-selected field compares; only a bare or `::`-qualified name takes arguments. */
    fun testDotSelectedComparisonInGenericArguments() {
        fun program(comparison: String) = accepted("""
            module examples.generic_argument_fields
            struct Box<T> { value: T }
            struct Row { value: i64 }
            const row: Row = Row(value: 2)
            const fn flagged<const on: bool>() -> bool => on
            test generic_argument_fields {
                assert flagged<$comparison>()
                let nested = Box<Box<i64>>(value: Box(value: 1))
            }
        """)
        val shapes = listOf("row.value<3", "row.value < 3").map { comparison ->
            val file = program(comparison)
            val applications = PsiTreeUtil.findChildrenOfType(file, HglAppliedConstructorExpr::class.java).toList()
            assertEquals(listOf("flagged<$comparison>()", "Box<Box<i64>>(value: Box(value: 1))"),
                applications.map { it.text })
            val (flagged, nested) = applications
            val argument = requireNotNull(flagged.genericArguments).genericArgumentList.single()
            assertEquals(comparison, PsiTreeUtil.getChildOfType(argument, HglComparisonExpr::class.java)?.text)
            val inner = PsiTreeUtil.findChildOfType(nested, HglNamedType::class.java)!!
            assertEquals("Box<i64>", inner.text)
            assertEquals("i64", inner.genericArguments?.genericArgumentList?.single()?.text)
            layoutFree(flagged)
        }
        assertEquals(shapes[0], shapes[1])
    }

    /** #125: a dot-selected comparison inside a nested application closes neither list early. */
    fun testDotSelectedComparisonInNestedGenericArguments() {
        val file = accepted("""
            |module examples.nested_generic_argument_fields
            |struct Row { value: i64 }
            |const row: Row = Row(value: 2)
            |const fn inner<const on: bool>() -> bool => on
            |const fn outer<const on: bool>() -> bool => on
            |test nested_generic_argument_fields {
            |    assert outer<inner<row.value<3>()>()
            |}
        """.trimMargin())
        val applications = PsiTreeUtil.findChildrenOfType(file, HglAppliedConstructorExpr::class.java).toList()
        assertEquals(listOf("outer<inner<row.value<3>()>()", "inner<row.value<3>()"), applications.map { it.text })
        val (outer, inner) = applications
        val outerArgument = requireNotNull(outer.genericArguments).genericArgumentList.single()
        assertSame(inner, PsiTreeUtil.getChildOfType(outerArgument, HglAppliedConstructorExpr::class.java))
        val innerArgument = requireNotNull(inner.genericArguments).genericArgumentList.single()
        assertEquals("row.value<3", PsiTreeUtil.getChildOfType(innerArgument, HglComparisonExpr::class.java)?.text)
        assertEquals(listOf("row.value<3"), PsiTreeUtil.findChildrenOfType(file, HglComparisonExpr::class.java).map { it.text })
        for (application in applications) {
            // Each list closes at its own `>` and the application ends with its own call.
            assertEquals(">", application.genericArguments!!.lastChild.text)
            assertEquals("()", application.lastChild.text)
        }
        assertTrue(PsiTreeUtil.findChildrenOfType(file, HglUnclosedApplicationExpr::class.java).isEmpty())
    }

    /** LEX-5: a line break inside an angle list continues it, so application look-ahead keeps the call. */
    fun testGroupedLineBreaksInGenericApplication() {
        // Names this file declares generic: GEN-14 opens the list at `<`, so every break continues it.
        val known = listOf(
            "sized<f64, limit +\n1>(1.0)",
            "sized<f64, limit\n+ 1>(1.0)",
            "sized<f64, limit *\n2 -\n1>(1.0)",
            "flagged<limit <\n3>()",
            "flagged<cfg::limit\n== 2>()",
            "flagged<0<limit &&\nlimit < 3>()",
            "Box<Box<\ni64\n>>(value: Box(value: 1))",
            "flagged<!\ntrue>()",
            "flagged<1\nin [1, 2]>()",
            "flagged<1 in\n[1, 2]>()",
            "flagged<limits.error\nin [1, 2]>()",
            "flagged<1\nin[1, 2]>()",
            "flagged<1\nin[2,]>()",
            "flagged<1\nin[limit<2, 3>limit]>()",
            "flagged<true\nin[(limit<2), false]>()",
            "flagged<true\nin[1 in [1], false]>()",
            "flagged<1\nin[2]>()",
            "flagged2<0, 1\nin[2]>()",
            "apply(flagged<1\nin[2]>(), 1.0)",
        )
        // A qualified name is not resolved, so the grouped layout's token rules decide: a comma
        // before the break, an enclosing group, or an `in[...]` no single index fills makes the list
        // certain. `lib::flagged<1` + `in[2]>()` at statement level stays a tie (checked below).
        val unknown = known.filter { it != "flagged<1\nin[2]>()" && !it.startsWith("apply(") }.map { "lib::$it" } +
            "apply(lib::flagged<1\nin[2]>(), 1.0)"
        val references = listOf("apply(sized<f64, limit +\n1>, 1.0)")
        fun program(calls: List<String>) = """
            |module examples.grouped_generic_arguments
            |struct Box<T> { value: T }
            |struct Limits { error: i64 }
            |const limit: i64 = 2
            |const limits: Limits = Limits(error: 1)
            |const fn flagged<const on: bool>() -> bool => on
            |const fn flagged2<const n: i64, const on: bool>() -> bool => on
            |const fn sized<T, const n: i64>(value: T) -> T => value
            |test grouped {
            |${(calls + references).withIndex().joinToString("\n") { (i, call) -> "    let v$i = $call" }}
            |}
        """.trimMargin()
        fun applications(file: PsiElement) =
            PsiTreeUtil.findChildrenOfType(file, HglAppliedConstructorExpr::class.java).map(::layoutFree)
        for (split in listOf(unknown, known)) {
            val expected = applications(accepted(program(split.map { it.replace("\n", " ") })))
            assertEquals(split.size, expected.size)
            assertEquals(expected, applications(accepted(program(split))))
        }
        val splitFile = accepted(program(known))
        val singleFile = accepted(program(known.map { it.replace("\n", " ") }))
        fun functionReferences(file: PsiElement) =
            PsiTreeUtil.findChildrenOfType(file, HglFunctionReference::class.java).map(::layoutFree)
        assertEquals(1, functionReferences(splitFile).size)
        assertEquals(functionReferences(singleFile), functionReferences(splitFile))

        // Editor fallback for an unresolved tie: the statement boundary stands.
        val tie = accepted(program(listOf("lib::flagged<1\nin[2]>()")))
        assertTrue(PsiTreeUtil.findChildrenOfType(tie, HglAppliedConstructorExpr::class.java).none {
            it.text.startsWith("lib::flagged") })
        assertEquals(listOf("lib::flagged<1", "in[2]>()"),
            PsiTreeUtil.findChildrenOfType(tie, HglComparisonExpr::class.java).map { it.text })

        // A break between two operands ends the line: no application forms across statements.
        // An ordinary name `in` on either side of the break is an operand, not membership (EXPR-21).
        val statements = accepted("""
            module examples.grouped_generic_statements
            const fn idx<const a: i64, const b: i64>() -> i64 => a - 1
            fn compare(x: i64, y: i64, z: i64, in: i64) -> bool {
                let a = x<y
                z > (y)
                let b = x<in
                z > (y)
                let c = x<y
                in > (y)
                let d = x<ns::in
                z > (y)
            }
            fn touching(x: i64, y: i64, z: i64, in: fn(value: i64) -> i64) -> bool {
                let e = x<y
                in(z) >(y)
                let f = x<y
                in(value: z) >(y)
                let g = x<y
                in(z)>(y)
            }
            fn indexed(x: i64, y: i64, z: i64, in: list<i64>) -> bool {
                let h = x<y
                in[z] >(y)
                let i = x<y
                in[z]>(y)
                let j = x<y
                in[idx<1, 2>()]>(y)
                let k = x<y
                in[idx<1, 2>()] > (y)
                let l = x<y
                in[idx<(3 > 2), 2>()]>(y)
                let m = x<idx<1, 2>()
                in[z]>(y)
            }
        """)
        // Only the inner `idx<...>()` calls are applications: a comma belongs to the list that owns it.
        assertEquals(listOf("idx<1, 2>()", "idx<1, 2>()", "idx<(3 > 2), 2>()", "idx<1, 2>()"),
            PsiTreeUtil.findChildrenOfType(statements, HglAppliedConstructorExpr::class.java).map { it.text })
        assertEquals(listOf("x<y", "z > (y)", "x<in", "z > (y)", "x<y", "in > (y)", "x<ns::in", "z > (y)",
            "x<y", "in(z) >(y)", "x<y", "in(value: z) >(y)", "x<y", "in(z)>(y)",
            "x<y", "in[z] >(y)", "x<y", "in[z]>(y)",
            "x<y", "in[idx<1, 2>()]>(y)", "x<y", "in[idx<1, 2>()] > (y)",
            "x<y", "in[idx<(3 > 2), 2>()]>(y)", "3 > 2", "x<idx<1, 2>()", "in[z]>(y)"),
            PsiTreeUtil.findChildrenOfType(statements, HglComparisonExpr::class.java).map { it.text })
        // An index's `idx<...>()` stays inside it, in a statement that follows `let … = x<y`; the
        // initializer's stays in its declaration, and `in[z]>(y)` is the next statement.
        val (first, second, third, initializer) =
            PsiTreeUtil.findChildrenOfType(statements, HglAppliedConstructorExpr::class.java).toList()
        for (application in listOf(first, second, third)) {
            assertNotNull(PsiTreeUtil.getParentOfType(application, HglIndexExpr::class.java))
            val statement = PsiTreeUtil.getParentOfType(application, HglExpressionStmt::class.java)!!
            assertTrue(previousStatement(statement).let { it is HglLocalDecl && it.text.endsWith("= x<y") })
        }
        val declaration = PsiTreeUtil.getParentOfType(initializer, HglLocalDecl::class.java)!!
        assertEquals("let m = x<idx<1, 2>()", declaration.text)
        assertTrue(PsiTreeUtil.getParentOfType(initializer, HglIndexExpr::class.java) == null)
    }

    private fun previousStatement(element: PsiElement): PsiElement =
        generateSequence(element.prevSibling) { it.prevSibling }
            .first { it !is PsiWhiteSpace && it.node.elementType != HglTypes.NEWLINE }

    /** GEN-14 decides at `<` by the binding in scope; an unknown binding keeps the statement boundary. */
    fun testGroupedMembershipBreakFollowsVisibleBinding() {
        val text = "let a = f<1\nin[2]>(y)"
        val known = accepted("""
            |module examples.visible_generic
            |const fn f<const on: bool>(value: i64) -> bool => on
            |fn use_generic(y: i64) -> bool {
            |    ${text.replace("\n", "\n    ")}
            |    return a
            |}
        """.trimMargin())
        val single = accepted("""
            |module examples.visible_generic
            |const fn f<const on: bool>(value: i64) -> bool => on
            |fn use_generic(y: i64) -> bool {
            |    ${text.replace("\n", " ")}
            |    return a
            |}
        """.trimMargin())
        fun applications(file: PsiElement) =
            PsiTreeUtil.findChildrenOfType(file, HglAppliedConstructorExpr::class.java).map(::layoutFree)
        assertEquals(1, applications(known).size)
        assertEquals(applications(single), applications(known))

        // The same text where a numeric parameter `f` shadows the generic: two statements. The
        // generic is visible again in the next function.
        val shadowed = accepted("""
            |module examples.shadowed_generic
            |const fn f<const on: bool>(value: i64) -> bool => on
            |fn shadowed(f: i64, in: list<i64>, y: i64) -> bool {
            |    ${text.replace("\n", "\n    ")}
            |    return a
            |}
            |fn visible(y: i64) -> bool {
            |    ${text.replace("\n", "\n    ")}
            |    return a
            |}
            |fn configured{places: i64 = 2}(f: i64, in: list<i64>, y: i64) -> bool {
            |    ${text.replace("\n", "\n    ")}
            |    return a
            |}
            |const fn amount(f: i64) -> i64 => f
            |fn defaulted{low: bool = cutoff<3, high: bool = 3 > (2)}(f: i64, in: list<i64>, y: i64) -> bool {
            |    ${text.replace("\n", "\n    ")}
            |    return a
            |}
            |fn parenthesised{places: i64 = (2)}(f: i64, in: list<i64>, y: i64) -> bool {
            |    ${text.replace("\n", "\n    ")}
            |    return a
            |}
            |fn labelled_default{places: i64 = amount{f: 2}()}(y: i64) -> bool {
            |    ${text.replace("\n", "\n    ")}
            |    return a
            |}
            |fn configured_name{f: i64 = 2}(in: list<i64>, y: i64) -> bool {
            |    ${text.replace("\n", "\n    ")}
            |    return a
            |}
            |fn configured_lines{
            |    f: i64 = 2
            |}(in: list<i64>, y: i64) -> bool {
            |    ${text.replace("\n", "\n    ")}
            |    return a
            |}
            |const cutoff: i64 = 2
            |fn cutoff_default{places: bool = cutoff<3}(f: i64, in: list<i64>, y: i64) -> bool {
            |    ${text.replace("\n", "\n    ")}
            |    return a
            |}
            |fn compared_default{places: bool = 3 > (2)}(f: i64, in: list<i64>, y: i64) -> bool {
            |    ${text.replace("\n", "\n    ")}
            |    return a
            |}
            |fn call_label_default{places: i64 = amount(f: 2)}(y: i64) -> bool {
            |    ${text.replace("\n", "\n    ")}
            |    return a
            |}
        """.trimMargin())
        val shadowedFn = PsiTreeUtil.findChildrenOfType(shadowed, HglFunctionDecl::class.java).first { it.name == "shadowed" }
        val visibleFn = PsiTreeUtil.findChildrenOfType(shadowed, HglFunctionDecl::class.java).first { it.name == "visible" }
        assertTrue(PsiTreeUtil.findChildrenOfType(shadowedFn, HglAppliedConstructorExpr::class.java).isEmpty())
        assertEquals(listOf("f<1", "in[2]>(y)"),
            PsiTreeUtil.findChildrenOfType(shadowedFn, HglComparisonExpr::class.java).map { it.text })
        assertEquals(applications(single), applications(visibleFn))
        // FN-18: a configuration clause before the parameters keeps them in the signature. A
        // parenthesised default does not take the parameter list's place, a call label in a default
        // binds nothing, and a configuration name binds across the clause's lines.
        fun declared(name: String) =
            PsiTreeUtil.findChildrenOfType(shadowed, HglFunctionDecl::class.java).first { it.name == name }
        for (name in listOf("configured", "defaulted", "parenthesised", "configured_name", "configured_lines",
                "cutoff_default", "compared_default")) {
            // The body only: a default such as `cutoff<3` is a comparison of its own.
            val function = PsiTreeUtil.getChildOfType(declared(name), HglBlock::class.java)!!
            assertTrue(name, PsiTreeUtil.findChildrenOfType(function, HglAppliedConstructorExpr::class.java).isEmpty())
            val comparisons = PsiTreeUtil.findChildrenOfType(function, HglComparisonExpr::class.java).toList()
            assertEquals(name, listOf("f<1", "in[2]>(y)"), comparisons.map { it.text })
            // Two sibling statements: the declaration, then the expression statement.
            val second = PsiTreeUtil.getParentOfType(comparisons[1], HglExpressionStmt::class.java)!!
            assertTrue(name, previousStatement(second).let { it is HglLocalDecl && it.text == "let a = f<1" })
        }
        // A configured call's label (`amount{f: 2}()`) or named argument (`amount(f: 2)`) in a default
        // binds nothing; only the declaration's own entries do. The body's single application matches
        // the one-line control.
        fun body(name: String) = PsiTreeUtil.getChildOfType(declared(name), HglBlock::class.java)!!
        assertEquals(applications(single), applications(body("labelled_default")))
        assertEquals(applications(single), applications(body("call_label_default")))
        // The same FN-18 cases each alone in a file, so no earlier declaration can mask them.
        fun alone(signature: String) = accepted("""
            |module examples.alone
            |const fn f<const on: bool>(value: i64) -> bool => on
            |const cutoff: i64 = 2
            |const fn amount{f: i64 = 0}() -> i64 => f
            |fn $signature -> bool {
            |    ${text.replace("\n", "\n    ")}
            |    return a
            |}
        """.trimMargin())
        for (signature in listOf("cutoff_default{places: bool = cutoff<3}(f: i64, in: list<i64>, y: i64)",
                "compared_default{places: bool = 3 > (2)}(f: i64, in: list<i64>, y: i64)")) {
            val body = PsiTreeUtil.findChildrenOfType(alone(signature), HglFunctionDecl::class.java).last()
                .let { PsiTreeUtil.getChildOfType(it, HglBlock::class.java)!! }
            assertTrue(signature, PsiTreeUtil.findChildrenOfType(body, HglAppliedConstructorExpr::class.java).isEmpty())
            assertEquals(signature, listOf("f<1", "in[2]>(y)"),
                PsiTreeUtil.findChildrenOfType(body, HglComparisonExpr::class.java).map { it.text })
        }
        assertEquals(applications(single),
            applications(alone("configured_call{places: i64 = amount{f: 2}()}(y: i64)")).takeLast(1))

        // A parameter of an expression-bodied function ends with its declaration. Whether a line
        // break or a LEX-21 multiline block or doc comment is the sole separator before the next
        // declaration, `f` is the generic again there: `f<1` is one unclosed GEN-14 application with
        // the argument `1` and no parse error, and `return true` is the next statement.
        for (separator in listOf("\n", "/* one\nline */", "/** one\nline */")) {
            val file = accepted("""
                |module examples.separated_generic
                |const fn f<const on: bool>() -> bool => on
                |fn prior(f: i64) -> i64 => f${separator}fn probe() -> bool {
                |    let v = f<1
                |    return true
                |}
            """.trimMargin())
            val declarations = PsiTreeUtil.findChildrenOfType(file, HglFunctionDecl::class.java).toList()
            assertEquals(separator, listOf("f", "prior", "probe"), declarations.map { it.name })
            val open = PsiTreeUtil.findChildrenOfType(declarations[2], HglUnclosedApplicationExpr::class.java).single()
            assertEquals(separator, "f<1", open.text)
            assertEquals(separator, "1", open.genericArguments!!.genericArgumentList.single().text)
            val returned = PsiTreeUtil.findChildOfType(declarations[2], HglReturnStmt::class.java)!!
            assertEquals(separator, "return true", returned.text)
            assertEquals(separator, "let v = f<1", previousStatement(returned).text)
        }

        // FN-14: an anonymous function's parameter binds only within it, and each helper of an
        // unnamed test context is its own scope. After either, `f` is the generic again: `f<1` is one
        // unclosed GEN-14 application with the argument `1`, and the return is the next statement.
        fun assertOpen(file: PsiElement, function: String, returned: String) {
            val probe = PsiTreeUtil.findChildrenOfType(file, HglFunctionDecl::class.java).single { it.name == function }
            val open = PsiTreeUtil.findChildrenOfType(probe, HglUnclosedApplicationExpr::class.java).single()
            assertEquals("f<1", open.text)
            assertEquals("1", open.genericArguments!!.genericArgumentList.single().text)
            // The probe's own return, after any anonymous function's.
            val statement = PsiTreeUtil.findChildrenOfType(probe, HglReturnStmt::class.java).last()
            assertEquals(returned, statement.text)
            assertEquals("let a = f<1", previousStatement(statement).text)
        }
        assertOpen(accepted("""
            |module examples.anonymous_scope
            |const fn f<const on: bool>() -> bool => on
            |const fn apply_one(callback: const fn(i64) -> i64) -> i64 => callback(2)
            |const fn probe() -> bool {
            |    let n = apply_one(fn(f) { return f })
            |    # expect-error(type, "generic.invalid_application")
            |    let a = f<1
            |    return n == 2
            |}
        """.trimMargin()), "probe", "return n == 2")
        assertOpen(accepted("""
            |module examples.context_scope
            |const fn f<const on: bool>() -> bool => on
            |test {
            |    const fn identity(f: i64) -> i64 { return f }
            |    const fn probe() -> bool {
            |        # expect-error(type, "generic.invalid_application")
            |        let a = f<1
            |        return true
            |    }
            |}
        """.trimMargin()), "probe", "return true")

        // Recovery past rejected context members into sibling helpers: each member's frame closed
        // whether or not a declaration matched, so `identity`'s `f` does not reach `probe`.
        val recovered = createPsiFile("recovered.hgl", """
            |module examples.context_recovery
            |const fn f<const on: bool>() -> bool => on
            |test {
            |    ?
            |    const fn identity(f: i64) -> i64 { return f }
            |    ?
            |    const fn probe() -> bool {
            |        let a = f<1
            |        return true
            |    }
            |}
        """.trimMargin())
        val errorLines = PsiTreeUtil.collectElementsOfType(recovered, PsiErrorElement::class.java)
            .map { StringUtil.offsetToLineNumber(recovered.text, it.textOffset) }.toSet()
        assertEquals(setOf(3, 5), errorLines)
        assertOpen(recovered, "probe", "return true")

        // A named argument's label binds nothing; a local of the same name shadows the generic.
        val labels = accepted("""
            |module examples.labelled_generic
            |const fn f<const on: bool>(value: i64) -> bool => on
            |fn labelled(y: i64) -> bool {
            |    let r = lib::record(f: 0)
            |    ${text.replace("\n", "\n    ")}
            |    return a
            |}
            |fn local(y: i64, in: list<i64>) -> bool {
            |    let f = 0
            |    ${text.replace("\n", "\n    ")}
            |    return a
            |}
        """.trimMargin())
        val labelledFn = PsiTreeUtil.findChildrenOfType(labels, HglFunctionDecl::class.java).first { it.name == "labelled" }
        val localFn = PsiTreeUtil.findChildrenOfType(labels, HglFunctionDecl::class.java).first { it.name == "local" }
        assertEquals(applications(single), applications(labelledFn))
        assertTrue(PsiTreeUtil.findChildrenOfType(localFn, HglAppliedConstructorExpr::class.java).isEmpty())
        assertEquals(listOf("f<1", "in[2]>(y)"),
            PsiTreeUtil.findChildrenOfType(localFn, HglComparisonExpr::class.java).map { it.text })

        // GEN-14: after a known generic `<` opens its arguments even when the list never closes.
        // The tree records the open list; generic.invalid_application is a type-phase rejection
        // (corpus expect-error(type, ...)) the compiler reports, so there is no parse error, and
        // the next statement still parses.
        val incomplete = accepted("""
            |module examples.incomplete_generic
            |const fn f<const on: bool>() -> bool => on
            |fn incomplete() -> bool {
            |    let v = f<1
            |    return true
            |}
        """.trimMargin())
        val open = PsiTreeUtil.findChildrenOfType(incomplete, HglUnclosedApplicationExpr::class.java).single()
        assertEquals("f<1", open.text)
        assertEquals("1", open.genericArguments!!.genericArgumentList.single().text)
        assertTrue(PsiTreeUtil.findChildrenOfType(incomplete, HglComparisonExpr::class.java).isEmpty())
        assertEquals("return true", PsiTreeUtil.findChildOfType(incomplete, HglReturnStmt::class.java)?.text)
        // An unknown name keeps the comparison reading.
        val unknownOpen = accepted("""
            |module examples.incomplete_unknown
            |fn incomplete(g: i64) -> bool {
            |    let v = g<1
            |    return true
            |}
        """.trimMargin())
        assertTrue(PsiTreeUtil.findChildrenOfType(unknownOpen, HglUnclosedApplicationExpr::class.java).isEmpty())
        assertEquals(listOf("g<1"), PsiTreeUtil.findChildrenOfType(unknownOpen, HglComparisonExpr::class.java).map { it.text })
    }

    /**
     * #125 (TST-1): a named test's constant binds only within that test. A complete or incomplete
     * `const f` in an earlier test leaves `f` the generic in a later test's helper, so `f<1` is one
     * unclosed GEN-14 application and `return true` the next statement. A complete file constant
     * still shadows the generic everywhere after it.
     */
    fun testNamedTestConstantsEndWithTheirTest() {
        fun program(earlier: String) = """
            |module examples.test_constants
            |test earlier {
            |    $earlier
            |    assert true
            |}
            |test later {
            |    const fn f<const on: bool>() -> bool => on
            |    const fn probe() -> bool {
            |        # expect-error(type, "generic.invalid_application")
            |        let a = f<1
            |        return true
            |    }
            |}
        """.trimMargin()
        fun assertOpen(file: PsiElement) {
            val probe = PsiTreeUtil.findChildrenOfType(file, HglFunctionDecl::class.java).single { it.name == "probe" }
            val open = PsiTreeUtil.findChildrenOfType(probe, HglUnclosedApplicationExpr::class.java).single()
            assertEquals("f<1", open.text)
            assertEquals("1", open.genericArguments!!.genericArgumentList.single().text)
            assertTrue(PsiTreeUtil.findChildrenOfType(probe, HglComparisonExpr::class.java).isEmpty())
            val returned = PsiTreeUtil.findChildOfType(probe, HglReturnStmt::class.java)!!
            assertEquals("return true", returned.text)
            assertEquals("let a = f<1", previousStatement(returned).text)
        }
        val complete = accepted(program("const f: i64 = 1"))
        assertEquals("f", PsiTreeUtil.findChildOfType(complete, HglConstantDecl::class.java)?.name)
        assertOpen(complete)

        // An incomplete constant reports its own error and still binds nothing past its test.
        val incomplete = createPsiFile("incomplete.hgl", program("const f"))
        val errorLines = PsiTreeUtil.collectElementsOfType(incomplete, PsiErrorElement::class.java)
            .map { StringUtil.offsetToLineNumber(incomplete.text, it.textOffset) }.toSet()
        assertEquals(setOf(2), errorLines)
        assertOpen(incomplete)

        // Review 7799: a constant binds only when it is complete and its declaration is kept. Trailing
        // junk makes the named test's declaration loop roll the constant back, and a top-level
        // `const f` lacks its type and initializer; neither leaves `f` bound, so the later `f<1` is
        // the unclosed application and the following statement is intact.
        fun errorLines(file: PsiElement) = PsiTreeUtil.collectElementsOfType(file, PsiErrorElement::class.java)
            .map { StringUtil.offsetToLineNumber(file.text, it.textOffset) }.toSet()
        fun assertOpenBefore(scope: PsiElement, next: PsiElement) {
            val open = PsiTreeUtil.findChildrenOfType(scope, HglUnclosedApplicationExpr::class.java).single()
            assertEquals("f<1", open.text)
            assertEquals("1", open.genericArguments!!.genericArgumentList.single().text)
            assertTrue(PsiTreeUtil.findChildrenOfType(scope, HglComparisonExpr::class.java).isEmpty())
            assertEquals("let a = f<1", previousStatement(next).text)
        }
        val rolledBack = createPsiFile("rollback.hgl", """
            |module examples.rollback
            |const fn f<const on: bool>() -> bool => on
            |test recovery {
            |    const f: i64 = 1 junk
            |    let a = f<1
            |    assert true
            |}
        """.trimMargin())
        assertEquals(setOf(3), errorLines(rolledBack))
        assertTrue(PsiTreeUtil.findChildrenOfType(rolledBack, HglConstantDecl::class.java).isEmpty())
        val asserted = PsiTreeUtil.findChildrenOfType(rolledBack, HglAssertStmt::class.java).single()
        assertEquals("assert true", asserted.text)
        assertOpenBefore(rolledBack, asserted)

        val topLevel = createPsiFile("incomplete_top.hgl", """
            |module examples.incomplete_top_constant
            |const fn f<const on: bool>() -> bool => on
            |const f
            |fn probe() -> bool {
            |    let a = f<1
            |    return true
            |}
        """.trimMargin())
        // The missing `:` and the missing type (reported at `fn`, as on main); `probe` still parses.
        assertEquals(setOf(2, 3), errorLines(topLevel))
        val declared = PsiTreeUtil.findChildOfType(topLevel, HglConstantDecl::class.java)!!
        assertEquals("f", declared.name)
        assertNull(declared.type)
        val probe = PsiTreeUtil.findChildrenOfType(topLevel, HglFunctionDecl::class.java).single { it.name == "probe" }
        val returned = PsiTreeUtil.findChildOfType(probe, HglReturnStmt::class.java)!!
        assertEquals("return true", returned.text)
        assertOpenBefore(probe, returned)

        // Review 7827: a constant whose pinned type recovers from a syntax error (the missing `>`
        // of `list<i64`) binds nothing, at top level or at the start of a named test.
        fun malformedType(file: PsiElement, scope: PsiElement, next: PsiElement) {
            val declared = PsiTreeUtil.findChildOfType(file, HglConstantDecl::class.java)!!
            assertEquals("f", declared.name)
            assertEquals("list<i64", declared.type?.text)
            val errors = PsiTreeUtil.collectElementsOfType(file, PsiErrorElement::class.java)
            assertTrue(errors.isNotEmpty())
            assertTrue(errors.all { PsiTreeUtil.isAncestor(declared, it, false) })
            assertOpenBefore(scope, next)
        }
        val typeTop = createPsiFile("incomplete_type.hgl", """
            |module examples.incomplete_type
            |const fn f<const on: bool>() -> bool => on
            |const f: list<i64 = [1]
            |fn probe() -> bool {
            |    let a = f<1
            |    return true
            |}
        """.trimMargin())
        val typeProbe = PsiTreeUtil.findChildrenOfType(typeTop, HglFunctionDecl::class.java).single { it.name == "probe" }
        malformedType(typeTop, typeProbe, PsiTreeUtil.findChildOfType(typeProbe, HglReturnStmt::class.java)!!)
        val typeTest = createPsiFile("incomplete_type_test.hgl", """
            |module examples.incomplete_type_test
            |const fn f<const on: bool>() -> bool => on
            |test recovery {
            |    const f: list<i64 = [1]
            |    let a = f<1
            |    assert true
            |}
        """.trimMargin())
        malformedType(typeTest, typeTest, PsiTreeUtil.findChildrenOfType(typeTest, HglAssertStmt::class.java).single())

        // Review 7832: the same for an initializer the parser reports itself (`!` without its
        // operand, a direct builder error); `[true]` is the valid control and binds.
        fun operandProgram(scope: String, value: String) = createPsiFile("operand_$scope.hgl", if (scope == "file") """
            |module examples.operand_error
            |const fn f<const on: bool>() -> bool => on
            |const f: list<bool> = $value
            |fn probe() -> bool {
            |    let a = f<1
            |    return true
            |}
        """.trimMargin() else """
            |module examples.operand_error_test
            |const fn f<const on: bool>() -> bool => on
            |test recovery {
            |    const f: list<bool> = $value
            |    let a = f<1
            |    assert true
            |}
        """.trimMargin())
        for (scope in listOf("file", "test")) {
            val broken = operandProgram(scope, "[!]")
            val declared = PsiTreeUtil.findChildOfType(broken, HglConstantDecl::class.java)!!
            assertEquals(scope, "f", declared.name)
            val errors = PsiTreeUtil.collectElementsOfType(broken, PsiErrorElement::class.java)
            assertEquals(scope, listOf("operand expected"), errors.map { it.errorDescription })
            assertTrue(scope, PsiTreeUtil.isAncestor(declared, errors.single(), false))
            val next = if (scope == "file") PsiTreeUtil.findChildOfType(broken, HglReturnStmt::class.java)!!
                else PsiTreeUtil.findChildrenOfType(broken, HglAssertStmt::class.java).single()
            assertOpenBefore(broken, next)

            val valid = operandProgram(scope, "[true]")
            assertTrue(scope, PsiTreeUtil.collectElementsOfType(valid, PsiErrorElement::class.java).isEmpty())
            assertTrue(scope, PsiTreeUtil.findChildrenOfType(valid, HglUnclosedApplicationExpr::class.java).isEmpty())
            assertEquals(scope, listOf("f<1"), PsiTreeUtil.findChildrenOfType(valid, HglComparisonExpr::class.java).map { it.text })
        }

        // Within its own test the constant shadows the generic: `f<1` there is a comparison.
        val within = accepted("""
            |module examples.test_constant_within
            |const fn f<const on: bool>() -> bool => on
            |test within {
            |    const f: i64 = 1
            |    let a = f<1
            |    assert a
            |}
        """.trimMargin())
        assertTrue(PsiTreeUtil.findChildrenOfType(within, HglUnclosedApplicationExpr::class.java).isEmpty())
        assertEquals(listOf("f<1"), PsiTreeUtil.findChildrenOfType(within, HglComparisonExpr::class.java).map { it.text })

        // A file constant shadows the generic in later declarations and named tests alike.
        val fileLevel = accepted("""
            |module examples.file_constant
            |const f: i64 = 1
            |fn compare() -> bool {
            |    let a = f<1
            |    return true
            |}
            |test helper {
            |    const fn f<const on: bool>() -> bool => on
            |}
            |test after {
            |    let b = f<1
            |    assert b
            |}
        """.trimMargin())
        assertTrue(PsiTreeUtil.findChildrenOfType(fileLevel, HglUnclosedApplicationExpr::class.java).isEmpty())
        assertEquals(listOf("f<1", "f<1"),
            PsiTreeUtil.findChildrenOfType(fileLevel, HglComparisonExpr::class.java).map { it.text })
    }

    /** The PSI shape of [element] without whitespace or line-break tokens. */
    private fun layoutFree(element: PsiElement): String {
        val children = generateSequence(element.firstChild) { it.nextSibling }
            .filter { it !is PsiWhiteSpace && it.node.elementType != HglTypes.NEWLINE }
            .map(::layoutFree).toList()
        return if (children.isEmpty()) element.text else "${element.node.elementType}(${children.joinToString(" ")})"
    }

    /** GEN-2: an operand of a `requires` relation may be an additive expression of constants. */
    fun testArithmeticInRequires() {
        val file = accepted("""
            module examples.generic_defaults
            const fn linked<const n: i64 = 3, const m: i64>(value: i64) -> i64 requires m == n + 1 => m
            const fn doubled<const n: i64, const m: i64>() -> i64 requires n * 2 == m && m - n != 0 => m
            const fn kept<T, const n: i64>(value: T) -> T requires T == i64 && n == 1 => value
        """)
        val relations = PsiTreeUtil.findChildrenOfType(file, HglConstraintRelation::class.java).map { it.text }
        assertEquals(listOf("== n + 1", "== m", "!= 0", "== i64", "== 1"), relations)
        rejected("const fn broken<const n: i64>() -> i64 requires n == n + => n")
    }

    /** GEN-10, GEN-17: parentheses group an operand, a pack is read by position, and a break may stand before the `{`. */
    fun testGroupedAndIndexedOperandsInRequires() {
        val constraints = listOf(
            "any T in (types(Ts)) { T == i64 }",
            "any T in ((types((Ts)))) { T == i64 }",
            "each T in types(Ts)\n    { T == i64 }",
            "any T in types(Ts)\n    { T == i64 }",
            "any T in (types(Ts))\n    { T == i64 }",
            "Ts[0] == i64",
            "i64 == Ts[0]",
            "(Ts[0]) == i64",
            "Ts[0] in {i64, f64}",
            "T in\n    struct",
            "Ts[0] in\n    abstract struct",
            "Ts[0] in /* break\n */ enum",
            "each T in types(Ts) { T\n in {i64, f64} }",
            "each T in types(Ts) { T\n\n in\n\n struct }",
            "(Ts[0] /* break\n */ in {i64, f64})",
            "Ts[n] == i64",
            "Ts[0 + 1] == i64 && n == 1",
            "(n + 1) * 2 == 4",
            "4 == (n + 1) * 2",
            "(n == 1 || n == 2) && Ts[0] == i64",
            "!(n == 1)",
            "n ==\n    1",
            "n\n    == 1",
            "(n == 1 || n == 2) == true",
            "n == 1 && f(Ts[0])",
            "Ts[0] in {Ts[n]}",
            // LEX-5: breaks do not count inside a constraint's delimiters.
            "each T in types(Ts) { T == /*a\n*/ /*b\n*/ i64 }",
            "each T in types(Ts) { T ==\n\n i64 }",
            "(n == /*a\n*/ /*b\n*/ 1)",
            "n in {/*a\n*/ /*b\n*/ 1}",
            "f(/*a\n*/ /*b\n*/ T)",
            "f{limit: /*a\n*/ /*b\n*/ n}(T)",
        )
        for (constraint in constraints) {
            val text = "module demo\nconst fn f<...Ts, const n: i64>(args: ...{Ts}) -> bool requires $constraint => true\n" +
                "const fn after() -> i64 => 1\n"
            val file = createPsiFile("operands.hgl", text)
            val errors = PsiTreeUtil.collectElementsOfType(file, PsiErrorElement::class.java)
            assertTrue("$constraint: ${errors.joinToString { it.errorDescription }}", errors.isEmpty())
            assertEquals(constraint, listOf("f", "after"),
                PsiTreeUtil.getChildrenOfTypeAsList(file, HglFunctionDecl::class.java).map { it.name })
        }
        for (constraint in listOf(
            "Ts[0]\n in {i64, f64}",
            "Ts[0] in\n\n struct",
            "any T in types(Ts)\n\n    { T == i64 }",
            "any T in (types(Ts) { T == i64 }",
            "Ts [0] == i64",
            "Ts[] == i64",
            "n ==",
            "n == /*a\n*/ /*b\n*/ 1",
            // GEN-2: only a name, a call and a parenthesized constraint stand without a relation.
            "Ts[0]",
            "(Ts[0])",
            "Ts[n]",
            "n == 1 && Ts[0]",
            "n + 1",
            "(n + 1) * 2",
            "i64",
        )) rejected("const fn f<...Ts, const n: i64>(args: ...{Ts}) -> bool requires $constraint => true")
    }

    /** GEN-16h: options stand in braces that a `(` directly follows; any other brace is the body's. */
    fun testOptionsOfANamedOperatorRequirement() {
        val file = accepted("""
            module demo.requirement_options
            const fn near<T>(a: T, b: T) -> bool requires eq_{abs: f64}(T, T) -> bool => a =={abs: 0.1} b
            const fn paced_by<T, const M: i64>(a: T) -> T requires paced{mode: M, limit: M + 1,}(T) -> T => a
            fn summed<T>(a: T, b: T) -> T requires add_{invalid: .identity}(T, T) -> T && !api::less{
                strict: true
            }(T, T) => a
            const fn negated<const B: bool>() -> str requires sorted{stable: !B}(list<i64>) -> str => ""
            const fn chosen<const B: bool>() -> str requires sorted{size: if B { 1 } else { 2 }, of: {1, 2}}(list<i64>) => ""
            const fn stable() -> bool => true
            const fn body() -> i64 requires stable { return 1 }
            const fn next() -> i64 requires stable
            { return 1 }
        """)
        val options = PsiTreeUtil.findChildrenOfType(file, HglConstraintOption::class.java)
        assertEquals(listOf("abs", "mode", "limit", "invalid", "strict", "stable", "size", "of"), options.map { it.memberName.text })
        assertEquals(listOf("near", "paced_by", "summed", "negated", "chosen", "stable", "body", "next"),
            PsiTreeUtil.getChildrenOfTypeAsList(file, HglFunctionDecl::class.java).map { it.name })
        for (constraint in listOf("eq_{abs}(T, T)", "eq_{abs: }(T, T)", "eq_{}(T, T)", "eq_{abs: f64} (T, T)", "eq_{abs: {i64, f64}}(T, T)")) {
            rejected("const fn f<T>(x: T) -> bool requires $constraint => true")
        }
    }

    fun testDispatchAndMeshDefaultsAndCandidates() {
        val file = accepted("""
            module examples.choice
            export dispatch worth(what: atomic<Instrument>, spot: f64) -> f64
            impl fn worth(what: atomic<Share>, spot: f64) -> f64 => spot
            export mesh price<T>{scale: i64}(id: str) -> result<T, error> requires T in {f64, i64}
            impl fn price{scale: i64}(id: str) -> result<f64, error> { return ok(1.0) }
            test local {
                dispatch label<T>{fallback: T}(what: atomic<Instrument>) -> T requires T in {str, i64} { return fallback }
                mesh echo(id: str) -> result<str, error>
                { return ok(id) }
                assert true
            }
        """)
        val choices = PsiTreeUtil.findChildrenOfType(file, HglOperatorDecl::class.java)
        assertEquals(listOf("worth", "price", "label", "echo"), choices.map { it.name })
        assertEquals(listOf(false, false, true, true), choices.map { it.node.findChildByType(HglTypes.BLOCK) != null })
        val implementations = PsiTreeUtil.findChildrenOfType(file, HglFunctionDecl::class.java)
        assertEquals(listOf("worth", "price"), implementations.filter { it.implKw != null }.map { it.name })
        rejected("mesh missing() -> result<i64, error>")
        rejected("mesh many(a: str, b: str) -> result<i64, error>")
        rejected("mesh missing(id: str)")
    }

    fun testOptionalDefaultsStopAtTwoLogicalBreaks() {
        for (header in listOf("dispatch worth(x: atomic<Instrument>) -> f64", "mesh echo(id: str) -> result<str, error>")) {
            for (gap in listOf("\n", " /* one\nbreak */ ")) {
                for (body in listOf("{ return value }", "=> value")) {
                    val file = accepted("module demo\n$header$gap$body")
                    assertEquals(header + gap + body, PsiTreeUtil.findChildrenOfType(file, HglOperatorDecl::class.java).single().text)
                }
            }
            for (gap in listOf("\n\n", " /* one\nbreak */\n")) {
                val file = accepted("module demo\ntest t {\n$header$gap{ assert true }\n}")
                val block = PsiTreeUtil.findChildrenOfType(file, HglTestDecl::class.java).single().block!!
                assertEquals(header, PsiTreeUtil.getChildOfType(block, HglOperatorDecl::class.java)?.text)
                assertEquals("{ assert true }", PsiTreeUtil.getChildOfType(block, HglExpressionStmt::class.java)?.text)
                rejected("$header$gap=> value")
            }
        }
    }

    fun testContextualDeclarationWordsBeforeLogicalBreakRemainStatements() {
        for (name in listOf("dispatch", "mesh", "feed", "subscribe", "channel", "publish")) {
            for (gap in listOf("\n", " /* line\nbreak */ ")) {
                val file = accepted("module demo\nfn f($name: i64) {\n$name${gap}next()\n}")
                val block = PsiTreeUtil.findChildrenOfType(file, HglFunctionDecl::class.java).single().block!!
                assertEquals(listOf(name, "next()"),
                    PsiTreeUtil.getChildrenOfTypeAsList(block, HglExpressionStmt::class.java).map { it.text })
            }
        }
    }

    fun testChoiceAndKeyWordsRemainNames() {
        val file = accepted("""
            module names
            use choices::{dispatch, mesh}
            fn with(key: i64) -> i64 {
                let dispatch = mesh(key)
                return dispatch + key
            }
            test ordinary {
                dispatch(1)
                mesh{scale: 1}("a")
                assert with(2) == 3
            }
        """)
        assertEmpty(PsiTreeUtil.findChildrenOfType(file, HglOperatorDecl::class.java))
        assertEmpty(PsiTreeUtil.findChildrenOfType(file, HglKeyParts::class.java))
    }

    fun testKeyPartsInKeysAndGenericArguments() {
        val file = accepted("""
            module examples.keys
            subscribe marks(key: atomic<Option> with key {.id}) -> f64
            mesh price(k: atomic<tuple<str, Leg with key {.what.id}>>) -> result<f64, error>
            fn seen(s: set<Instrument with key {type, .type, .if,}>) {}
            fn book(d: dict<tuple<str, Option? with key {.id}>, f64>) {}
            fn copy(s: set<Leg>) => members<Leg with key {type, .what.id}>(s)
            fn nested(s: set<result<Leg with key {.id}, dict<str, Leg with key {.what.id}>>>) {}
            instantiate members<list<Leg with key {.what.id}>>
        """)
        assertEquals(8, PsiTreeUtil.findChildrenOfType(file, HglKeyParts::class.java).size)
        assertEquals("members<Leg with key {type, .what.id}>(s)",
            PsiTreeUtil.findChildrenOfType(file, HglAppliedConstructorExpr::class.java).single().text)
        for (type in listOf("Leg with key {.id}", "list<tuple<str, Leg with key {.id}>>",
            "dict<str, Leg with key {.id}>", "set<Leg with key {}>", "set<Leg with key {id}>",
            "set<Leg with key {.what.}>", "set<Leg with other {.id}>")) {
            rejected("fn bad(s: $type) {}")
        }
        rejected("impl fn price(k: atomic<Leg> with key {.id}) -> result<str, error> => ok(k.id)")
        rejected("mesh price(k: atomic<Leg with key {.id}>) -> result<str, error>")
    }

    fun testKeyBracesInControlHeadersRequireGrouping() {
        val call = "accepts<Leg with key {.id}>(s)"
        for (header in listOf("if", "when", "while", "for item in", "switch")) {
            accepted("module demo\nfn f() { $header ($call) {} }")
            rejected("fn f() { $header $call {} }")
        }
        accepted("module demo\nfn f() { if flags[$call] {} }")
    }

    fun testGenericLookaheadDistinguishesMembersFromTypeOperators() {
        for (word in listOf("as", "is")) {
            for (gap in listOf("\n", " /* line\nbreak */ ")) {
                val file = accepted("module demo\nfn compare(x: i64, y: i64, z: i64, row: Row) {\n" +
                    "let a = x<row.$word${gap}z>(y)\nlet b = check<row $word${gap}Share>(y)\n}")
                val comparisons = PsiTreeUtil.findChildrenOfType(file, HglComparisonExpr::class.java)
                assertEquals(listOf("x<row.$word", "z>(y)"), comparisons.map { it.text })
                val call = PsiTreeUtil.findChildrenOfType(file, HglAppliedConstructorExpr::class.java).single()
                assertEquals("row $word${gap}Share",
                    PsiTreeUtil.findChildrenOfType(call, HglTypeTestExpr::class.java).single().text)
            }
        }
    }

    fun testFunctionArrowBodyHonorsLogicalBreaks() {
        val header = "fn f() -> i64"
        for (gap in listOf(" ", "\n", " /* line\nbreak */ ")) {
            val declaration = "$header$gap=> 1"
            val file = accepted("module demo\n$declaration")
            assertEquals(declaration, PsiTreeUtil.getChildOfType(file, HglFunctionDecl::class.java)?.text)
        }
        for (gap in listOf("\n\n", " /* line\nbreak */\n", " /* one\nbreak */ /* another\nbreak */ ")) {
            val file = createPsiFile("detached_arrow.hgl", "module demo\n$header$gap=> 1\nfn next() {}")
            val functions = PsiTreeUtil.getChildrenOfTypeAsList(file, HglFunctionDecl::class.java)
            assertEquals(listOf(header, "fn next() {}"), functions.map { it.text.trimEnd() })
            assertTrue(layoutErrors(file).isNotEmpty())
        }
    }

    fun testCastUsesATypeAtComparisonPrecedenceAndKeepsUseAliases() {
        val file = accepted("""
            module examples.casts
            use instruments as lib
            fn cast(x: Instrument) -> Share? => x as Share
            fn check(x: Instrument) -> bool => x is Share && x as lib::Share != null
            fn split(x: Instrument) => x
                as
                lib::Box<i64>
            fn fields(x: Item) => x.as
        """)
        assertEquals("lib", PsiTreeUtil.findChildrenOfType(file, HglUseAlias::class.java).single().name)
        val tests = PsiTreeUtil.findChildrenOfType(file, HglTypeTestExpr::class.java)
        assertEquals(listOf("Share", "Share", "lib::Share", "lib::Box<i64>"), tests.map { it.type?.text })
        assertTrue(tests.elementAt(2).parent is HglEqualityExpr)
        for (cast in listOf("x as", "x as 1", "x as Share.id", "x as Share()", "x as Share + 1")) {
            rejected("fn bad(x: Instrument) => $cast")
        }
    }

    /** EXPR-34: `x is S` stands at the tier of a comparison, and its right side is a type. */
    fun testTypeTestIsAComparison() {
        val file = accepted("""
            module demo.type_tests
            const fn both(x: Shape?, n: i64) -> bool => x is Round && n + 1 > 2
            const fn negated(x: Shape) -> bool => !(x is Base<i64>)
            const fn compared(x: Shape) -> bool => x is Round == true
            const fn broken(x: Shape) -> bool => x
                is
                Round
            const fn branch<T>(x: T, y: Shape) -> f64 {
                if T is Round { return 1.0 }
                if y is lib::Round { return 2.0 }
                assert y.is is Round
                return 0.0
            }
            const fn packed<...Ps>(args: ...{Ps}) -> bool => Ps[0] is Round
            const fn listed(x: Shape) -> list<bool> => [x is Round, x is Square]
            const fn same() -> bool => Box<i64> is Box<i64>
            const fn same_of<T>() -> bool {
                if lib::Box<list<T>> is Round { return true }
                return n < 1 && Box<T>
                    is Round
            }
            struct Grid<const K: i64> { cell: i64 }
            const fn chosen() -> bool => Grid<if true { 1 } else { 2 }> is Grid<1>
            const fn chosen_in_header(n: i64) -> i64 {
                if n<3 && lib::Grid<if n<2 { [1, 2][0] } else { 2 }> is Grid<if true { 1 } else { 2 }> { return 1 }
                return 2
            }
            const fn after_comparisons(n: i64) -> bool => ${(1..24).joinToString(" && ") { "n<$it" }} && Box<n> is Square
        """)
        val tests = PsiTreeUtil.findChildrenOfType(file, HglTypeTestExpr::class.java)
        assertEquals(listOf("Round", "Base<i64>", "Round", "Round", "Round", "lib::Round", "Round", "Round", "Round", "Square",
            "Box<i64>", "Round", "Round", "Grid<1>", "Grid<if true { 1 } else { 2 }>", "Square"),
            tests.map { it.type?.text })
        assertEquals(listOf("x", "x", "x", "x", "T", "y", "y.is", "Ps[0]", "x", "x", "Box<i64>", "lib::Box<list<T>>", "Box<T>",
            "Grid<if true { 1 } else { 2 }>", "lib::Grid<if n<2 { [1, 2][0] } else { 2 }>", "Box<n>"), tests.map { it.expr.text })
        for (expression in listOf("x is", "x is 1", "x is Round + 1", "x is Round.radius", "x is Round(1)", "x is Round{mode: 1}()",
            "is Round", "Box<i64>", "Box<i64> == Round", "Grid<if true { 1 } else { 2 }>", "Grid<if true { 1 } else { }> is")) {
            rejected("const fn f(x: Shape) -> bool => $expression")
        }
    }

    /** ERR-16: the codes of GEN-16i are warnings, which `@suppress_warning` names like any other. */
    fun testRequirementWarningsCanBeSuppressed() {
        val file = accepted("""
            module demo.suppressed
            @suppress_warning("requires.incomplete")
            @suppress_warning("requires.unused")
            @suppress_warning("requires.excluded")
            const fn f<T>(x: T) -> T requires T in {i64, str} => x
        """)
        assertEquals(3, PsiTreeUtil.findChildrenOfType(file, HglWarningAnnotation::class.java).size)
    }

    fun testRequiresClauseHonorsLogicalBreaks() {
        // LEX-21: a multiline comment contributes one logical break however many physical lines it spans.
        val oneBreak = listOf(" ", "\n    ", " /* one\nline */ ", " /** one\nline */ ",
            " /* one\ntwo\nthree */ ", " /** one\ntwo\nthree */ ")
        // Two logical breaks, including a two-newline comment combined with an external newline or a second comment.
        val twoBreaks = listOf("\n\n", "\n    /* one\nline */ ", " /* one\nline */\n    ", " /* one\nline */ /* two\nlines */ ",
            "\n    /* one\ntwo\nthree */ ", " /* one\ntwo\nthree */\n    ",
            " /* one\ntwo\nthree */ /* four\nfive\nsix */ ",
            "\n    /** one\ntwo\nthree */ ", " /** one\ntwo\nthree */\n    ",
            " /** one\ntwo\nthree */ /** four\nfive\nsix */ ")
        fun constrained(beforeRequires: String, afterRequires: String) =
            "module demo\nconst fn constrained<T>(value: T) -> T${beforeRequires}requires${afterRequires}T == i64\n{\n    return value\n}\n"
        val following = "fn following() -> i64 => 1"
        fun assertFollowing(text: String, file: PsiElement) {
            val functions = PsiTreeUtil.getChildrenOfTypeAsList(file, HglFunctionDecl::class.java)
            assertEquals(text, listOf("constrained", "following"), functions.map { it.name })
            assertEquals(text, following, functions[1].text)
            assertSame(file, functions[1].parent)
        }

        for (gap in oneBreak) {
            for (text in listOf(constrained(gap, " "), constrained("\n    ", gap))) {
                val file = createPsiFile("constrained.hgl", text)
                val errors = layoutErrors(file)
                assertTrue(text + errors.joinToString { it.errorDescription }, errors.isEmpty())
                val function = PsiTreeUtil.findChildOfType(file, HglFunctionDecl::class.java)!!
                assertNotNull(text, function.requiresClause)
                assertEquals(text, "T == i64", function.requiresClause?.constraint?.text)
            }
        }
        for (gap in twoBreaks) {
            val twoComments = gap.indexOf("/*") != gap.lastIndexOf("/*")
            val detached = constrained(gap, " ") + if (twoComments) "$following\n" else ""
            val detachedFile = createPsiFile("detached_requires.hgl", detached)
            val detachedErrors = layoutErrors(detachedFile).sortedBy { it.textOffset }
            val detachedFunction = PsiTreeUtil.findChildOfType(detachedFile, HglFunctionDecl::class.java)!!
            assertNull(detached, detachedFunction.requiresClause)
            assertTrue(detached, PsiTreeUtil.findChildrenOfType(detachedFile, HglRequiresClause::class.java).isEmpty())
            val detachedBreak = detached.indexOf(gap)
            val detachedRequires = detached.indexOf("requires")
            val detachedBody = detached.indexOf("\n{") + 1
            val detachedReturn = detached.indexOf("return")
            val detachedEnd = detached.indexOf("\n}\n") + 1
            val detachedExpected = buildList {
                add(TextRange(detachedBreak, detachedBreak))
                if (gap.indexOf("/*") == gap.lastIndexOf("/*")) {
                    add(TextRange(detachedRequires, detachedRequires + "requires".length))
                }
                add(TextRange(detachedBody, detachedBody + 1))
                add(TextRange(detachedReturn, detachedReturn + "return".length))
                add(TextRange(detachedEnd, detachedEnd + 1))
            }
            assertEquals(detached, detachedExpected, detachedErrors.map { it.textRange })
            if (twoComments) assertFollowing(detached, detachedFile)

            val missing = constrained("\n    ", gap) + if (twoComments) "$following\n" else ""
            val missingFile = createPsiFile("missing_constraint.hgl", missing)
            val missingErrors = layoutErrors(missingFile).sortedBy { it.textOffset }
            val missingFunction = PsiTreeUtil.findChildOfType(missingFile, HglFunctionDecl::class.java)!!
            val missingClause = missingFunction.requiresClause
            assertNotNull(missing, missingClause)
            assertEquals(missing, "requires", missingClause?.text)
            assertNull(missing, missingClause?.constraint)
            val requiresEnd = missing.indexOf("requires") + "requires".length
            val relation = missing.indexOf("==")
            val missingBody = missing.indexOf("\n{") + 1
            val missingReturn = missing.indexOf("return")
            val missingEnd = missing.indexOf("\n}\n") + 1
            val missingExpected = buildList {
                add(TextRange(requiresEnd, requiresEnd))
                if (gap.indexOf("/*") == gap.lastIndexOf("/*")) {
                    add(TextRange(relation, relation + 2))
                }
                add(TextRange(missingBody, missingBody + 1))
                add(TextRange(missingReturn, missingReturn + "return".length))
                add(TextRange(missingEnd, missingEnd + 1))
            }
            assertEquals(missing, missingExpected, missingErrors.map { it.textRange })
            if (twoComments) assertFollowing(missing, missingFile)
        }

        // A malformed boundary keeps the declaration that follows: both directions leave it
        // whole, owned directly by the file and in source order.
        fun brokenBoundary(beforeRequires: String, afterRequires: String) =
            "module demo\nconst fn constrained<T>(value: T) -> T${beforeRequires}requires${afterRequires}T == i64\n$following\n"

        val detached = brokenBoundary("\n\n", " ")
        val detachedFile = createPsiFile("detached_recovery.hgl", detached)
        val detachedErrors = layoutErrors(detachedFile).sortedBy { it.textOffset }
        assertEquals(detached, 2, detachedErrors.size)
        val detachedBreak = detached.indexOf("\n\n")
        assertEquals(detached, TextRange(detachedBreak, detachedBreak), detachedErrors[0].textRange)
        val detachedRequires = detached.indexOf("requires")
        assertEquals(detached, TextRange(detachedRequires, detachedRequires + "requires".length), detachedErrors[1].textRange)
        val detachedFunctions = PsiTreeUtil.getChildrenOfTypeAsList(detachedFile, HglFunctionDecl::class.java)
        assertEquals(detached, listOf("constrained", "following"), detachedFunctions.map { it.name })
        assertNull(detached, detachedFunctions[0].requiresClause)
        assertTrue(detached, PsiTreeUtil.findChildrenOfType(detachedFile, HglRequiresClause::class.java).isEmpty())
        assertEquals(detached, following, detachedFunctions[1].text)
        assertSame(detachedFile, detachedFunctions[1].parent)

        val pinned = brokenBoundary("\n    ", "\n\n")
        val pinnedFile = createPsiFile("pinned_recovery.hgl", pinned)
        val pinnedErrors = layoutErrors(pinnedFile).sortedBy { it.textOffset }
        assertEquals(pinned, 2, pinnedErrors.size)
        val pinnedRequiresEnd = pinned.indexOf("requires") + "requires".length
        assertEquals(pinned, TextRange(pinnedRequiresEnd, pinnedRequiresEnd), pinnedErrors[0].textRange)
        val pinnedRelation = pinned.indexOf("==")
        assertEquals(pinned, TextRange(pinnedRelation, pinnedRelation + 2), pinnedErrors[1].textRange)
        val pinnedFunctions = PsiTreeUtil.getChildrenOfTypeAsList(pinnedFile, HglFunctionDecl::class.java)
        assertEquals(pinned, listOf("constrained", "following"), pinnedFunctions.map { it.name })
        val pinnedClause = pinnedFunctions[0].requiresClause
        assertNotNull(pinned, pinnedClause)
        assertEquals(pinned, "requires", pinnedClause?.text)
        assertNull(pinned, pinnedClause?.constraint)
        assertEquals(pinned, following, pinnedFunctions[1].text)
        assertSame(pinnedFile, pinnedFunctions[1].parent)
    }

    /** An `if` with no condition yet is typed code: its body stays in the tree. */
    fun testIfWithoutConditionKeepsItsBody() {
        val file = createPsiFile("incomplete.hgl",
            "module m\nconst fn f(x: i64) -> i64 {\n    if {\n        let y = x + 1\n        return y\n    }\n    return 0\n}\n")
        assertEquals(listOf("y"), PsiTreeUtil.findChildrenOfType(file, HglLocalDecl::class.java).map { it.name })
        val lines = PsiTreeUtil.collectElementsOfType(file, PsiErrorElement::class.java)
            .map { StringUtil.offsetToLineNumber(file.text, it.textOffset) + 1 }.toSet()
        assertTrue(lines.toString(), lines.isNotEmpty() && lines.all { it <= 3 })
    }

    /** LEX-27: the `<` of the `delta` type touches it, as the `<` of a container type does. */
    fun testDeltaTypeArgumentsTouchTheName() {
        rejected("const fn f(d: delta <i64>) -> i64 => 0")
    }

    /** FN-10: a bare function under a prefix operator is one error at the `fn`; the function is still read whole. */
    fun testFunctionUnderPrefixOperatorIsOneError() {
        for (source in listOf(
            "module m\nconst fn f() -> i64 {\n    let g = !fn(x: i64) -> bool {\n        x > 1\n    }\n    return 1\n}\nconst fn h() -> i64 => 2\n",
            "module m\nconst fn f() -> i64 => (-fn(x) => x)\nconst fn h() -> i64 => 2\n",
        )) {
            val file = createPsiFile("operand.hgl", source)
            val errors = PsiTreeUtil.collectElementsOfType(file, PsiErrorElement::class.java)
            assertEquals(source, 1, errors.size)
            assertTrue(source, errors.single().text.isEmpty())
            assertEquals(source, listOf("f", "h"), PsiTreeUtil.findChildrenOfType(file, HglFunctionDecl::class.java).map { it.name })
            assertEquals(source, 1, PsiTreeUtil.findChildrenOfType(file, HglFnExpr::class.java).size)
        }
    }

    /** LEX-27: a pack's cardinality touches its name; a spaced group is one error and the signature stays whole. */
    fun testSpacedGenericPackCardinalityIsOneError() {
        val file = createPsiFile("pack.hgl", "module m\nconst fn f<...Ts {2}>(x: i64) -> i64 => x\nconst fn h() -> i64 => 2\n")
        val errors = PsiTreeUtil.collectElementsOfType(file, PsiErrorElement::class.java)
        assertEquals(1, errors.size)
        assertEquals(listOf("f", "h"), PsiTreeUtil.findChildrenOfType(file, HglFunctionDecl::class.java).map { it.name })
        assertTrue(PsiTreeUtil.collectElementsOfType(createPsiFile("ok.hgl", "module m\nconst fn f<...Ts{2}>(x: i64) -> i64 => x\n"),
            PsiErrorElement::class.java).isEmpty())
    }

    private fun rejected(declaration: String) {
        val file = createPsiFile("rejected.hgl", "module demo\n$declaration\n")
        assertFalse(declaration, PsiTreeUtil.collectElementsOfType(file, PsiErrorElement::class.java).isEmpty())
    }

    fun testRejectsRetiredAndMisplacedForms() {
        for (declaration in listOf(
            "fn run() {}",
            "operator part<T>(x: T) -> T",
            "test old { assert eval(target(x: [1])) == [1] }",
            "integration_test old { run(target()) }",
            "test ordinary { run target() }",
            "fn old(x: ref<i64>) => x",
            "fn old(x: i64?) => x?",
            "fn range(n: i64) => 0..<n",
            "fn mixed() => [1, 2: 3]",
            "fn mixed() => [1: 2, 3]",
            "operator identity(x: i64) -> i64 => x",
        )) rejected(declaration)
    }

    fun testSeparatedCallDelimiterRejects() {
        val file = createPsiFile("gap.hgl", "module gap\nfn copy(value: i64) => copy (value)\n")
        assertFalse(PsiTreeUtil.collectElementsOfType(file, PsiErrorElement::class.java).isEmpty())
    }

    fun testErrorsBlockInModulesApplicationsAndOrdinaryNames() {
        val singleLine = accepted("""
            module examples.results
            errors { "price.negative" }
        """)
        val singleDecl = PsiTreeUtil.findChildOfType(singleLine, io.github.hhenson.hgl.psi.HglErrorCodesDecl::class.java)!!
        assertEquals(listOf("\"price.negative\""), singleDecl.errorCodeList.map { it.text })

        val documented = accepted("""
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

            const fn take(errors: i64) -> i64 => errors
            const fn errors(value: i64) -> i64 => value
            const fn call_it() -> i64 => errors(1)
        """)
        val decl = PsiTreeUtil.findChildOfType(documented, io.github.hhenson.hgl.psi.HglErrorCodesDecl::class.java)!!
        assertEquals(listOf("\"order.lot\"", "\"order.refused\""), decl.errorCodeList.map { it.text })
        assertEquals(io.github.hhenson.hgl.psi.HglTypes.ERRORS_KW, decl.firstChild.node.elementType)
        val local = PsiTreeUtil.findChildOfType(documented, HglLocalDecl::class.java)!!
        assertEquals("errors", local.name)
        assertEquals(io.github.hhenson.hgl.psi.HglTypes.IDENTIFIER, local.ident?.firstChild?.node?.elementType)

        val app = accepted("""
            application examples.live
            errors { "live.stopped" }
            errors(1)
            run work()
        """)
        assertNotNull(PsiTreeUtil.findChildOfType(app, io.github.hhenson.hgl.psi.HglErrorCodesDecl::class.java))
        assertEquals("errors(1)", PsiTreeUtil.findChildOfType(app, io.github.hhenson.hgl.psi.HglStoreCall::class.java)?.text)

        rejected("errors { }")
        rejected("test { errors { \"test.code\" } }")
        rejected("test t { errors { \"test.code\" } }")
    }

    fun testBareExpectRecoversFollowingUnaryMinusGuard() {
        fun function(signature: String, gap: String, completeBody: Boolean = true, bodyBreak: String = "\n") =
            "const fn editing$signature -> i64\n" +
                "    expect${gap}expect -x > 0 raises \"numeric.out_of_range\"\n" +
                "{\n    return x" + bodyBreak + if (completeBody) "}\n" else ""

        fun assertRecovered(text: String, errorCount: Int? = 1): PsiElement {
            val file = createPsiFile("unary_minus_guard.hgl", text)
            val function = PsiTreeUtil.findChildOfType(file, HglFunctionDecl::class.java)!!
            val clauses = function.expectClauseList
            assertEquals(text, listOf(null, "-x > 0"), clauses.map { it.expr?.text })
            assertEquals("-x", PsiTreeUtil.findChildOfType(clauses.last(), HglUnaryExpr::class.java)?.text)
            assertEquals("expect -x > 0 raises \"numeric.out_of_range\"", clauses.last().text)
            assertEquals("return x", PsiTreeUtil.findChildOfType(function.block, HglReturnStmt::class.java)?.text)

            val errors = PsiTreeUtil.collectElementsOfType(file, PsiErrorElement::class.java)
            if (errorCount != null) assertSize(errorCount, errors)
            val bare = text.indexOf("    expect")
            val bareLine = StringUtil.offsetToLineNumber(text, bare)
            assertNotNull(text, errors.singleOrNull {
                StringUtil.offsetToLineNumber(text, it.textOffset) == bareLine
            })
            return file
        }

        fun assertContinued(text: String) {
            val file = accepted(text)
            val function = PsiTreeUtil.findChildOfType(file, HglFunctionDecl::class.java)!!
            assertEquals(text, "expect -x > 0", function.expectClauseList.single().expr?.text)
            assertEquals("return x", PsiTreeUtil.findChildOfType(function.block, HglReturnStmt::class.java)?.text)
        }

        val module = "module demo\n"
        val constant = "const expect: i64 = 10\n"
        for (gap in listOf("\n    ", " /* one\nline */ ")) {
            val ordinary = function("(x: i64)", gap)
            assertRecovered(module + ordinary)
            val constantFile = assertRecovered(module + function("<expect>(x: i64, y: expect)", gap) + constant)
            val followingConstant = PsiTreeUtil.findChildOfType(constantFile, HglConstantDecl::class.java)!!
            assertEquals("expect", followingConstant.name)
            assertEquals(constant.trimEnd(), followingConstant.text)
            assertSame(constantFile, followingConstant.parent)
            assertRecovered(module + function("<...expect>(x: i64)", gap))
            assertRecovered(module + "use limits as expect\n" + ordinary)

            val other = "const fn other<\n    const expect: i64 = 10\n>() -> i64 => expect"
            for ((completeBody, bodyBreak) in listOf(
                true to "\n", false to "\n", false to " /* one\nline */ "
            )) {
                val source = module + function("(x: i64)", gap, completeBody, bodyBreak) + other + "\n"
                val otherFile = assertRecovered(source, if (completeBody) 1 else null)
                val followingFunction = PsiTreeUtil.findChildrenOfType(otherFile, HglFunctionDecl::class.java)
                    .single { it.name == "other" }
                assertEquals(other, followingFunction.text)
                assertSame(otherFile, followingFunction.parent)
            }

            val annotation = "@suppress_warning(\"name.hides_declaration\")"
            val localFunctions = listOf(
                "$annotation\n    const fn local() -> i64 => 1" to "$annotation\n",
                "fn /* one\n    line */ local() -> i64 => 1" to null,
            )
            val localConstant = "const local: i64 = 1"
            val annotatedConstant = "$annotation\n    $localConstant"
            val after = "const after: i64 = 2"
            for (bodyBreak in listOf("\n", " /* one\nline */ ")) {
                val prefix = module + "test sample {\n" +
                    function("(x: i64)", gap, completeBody = false, bodyBreak = bodyBreak).prependIndent("    ")
                for ((local, expectedAnnotation) in localFunctions) {
                    val namedTest = "$prefix    $local\n}\n$after\n"
                    val testFile = assertRecovered(namedTest, errorCount = null)
                    val test = PsiTreeUtil.findChildOfType(testFile, HglTestDecl::class.java)!!
                    val testBlock = test.block!!
                    val testFunctions = testBlock.children.filterIsInstance<HglFunctionDecl>()
                    assertEquals(namedTest, listOf("editing", "local"), testFunctions.map { it.name })
                    val localFunction = testFunctions[1]
                    assertEquals(expectedAnnotation,
                        PsiTreeUtil.findChildOfType(localFunction, HglWarningAnnotation::class.java)?.text)
                    assertEquals(local, localFunction.text)
                    assertSame(testBlock, localFunction.parent)
                    val fileConstants = testFile.children.filterIsInstance<HglConstantDecl>()
                    assertEquals(namedTest, listOf("after"), fileConstants.map { it.name })
                    val afterConstant = fileConstants.single()
                    assertEquals(after, afterConstant.text)
                    assertSame(testFile, afterConstant.parent)
                }

                val control = "$prefix    $annotatedConstant\n}\n$after\n"
                val controlFile = assertRecovered(control, errorCount = null)
                val controlBlock = PsiTreeUtil.findChildOfType(controlFile, HglTestDecl::class.java)?.block!!
                val controlConstants = controlBlock.children.filterIsInstance<HglConstantDecl>()
                assertEquals(control, listOf("local"), controlConstants.map { it.name })
                val recoveredConstant = controlConstants.single()
                assertEquals(localConstant, recoveredConstant.text)
                assertNull(PsiTreeUtil.findChildOfType(recoveredConstant, HglWarningAnnotation::class.java))
                assertSame(controlBlock, recoveredConstant.parent)
            }

            assertContinued(module + function("(x: i64, expect: i64)", gap))
            assertContinued(module + function("<const expect: i64>(x: i64)", gap))
            assertContinued(module + constant + ordinary)
            assertContinued(module + ordinary + constant)
            assertContinued(module + "use limits::{unused,\n    expect}\n" + ordinary)
        }
    }

    fun testExpectClausesOnFunctionsAndImplCandidates() {
        val file = acceptedLayout("""
            module examples.expect_clauses

            const fn rounded{places: i64 = 2}(value: f64) -> f64
                expect places >= 0 raises "numeric.out_of_range"
                expect places <= 15 raises "numeric.out_of_range"
            {
                return value
            }

            fn clipped(price: f64, floor: f64, const scale: f64 = 1.0) -> f64
                expect scale > 0.0 raises "numeric.out_of_range"
                expect floor >= 0.0 raises "order.floor"
                expect price >= 0.0 raises "order.price"
            {
                when modified(price) {
                    if price < floor { return floor * scale }
                    return price * scale
                }
            }

            fn floored(price: f64, floor: f64?) -> f64
                expect floor != null raises "order.floor"
            {
                when modified(price) && valid(price) { return price }
            }

            const fn stepped(step: i64) -> result<i64, error>
                expect step > 0 raises "numeric.out_of_range"
            {
                return ok(step)
            }

            native const fn allowed(lot: i64) -> bool

            const fn sized(lot: i64) -> i64
                expect lot > 0 raises "numeric.out_of_range"
                expect allowed(lot) raises "order.lot"
            {
                return lot
            }

            operator clamp<T>(value: T) -> T

            impl const fn clamp<T>(value: T) -> T
                requires T == i64
                expect value >= 0 raises "numeric.out_of_range"
            {
                return value
            }

            const fn spare(quantity: i64) -> i64 {
                let expect = quantity % 100
                return expect
            }

            const fn expect(expect: i64) -> i64
                expect expect > 0 raises "numeric.out_of_range"
                => expect
        """)
        val clauses = PsiTreeUtil.findChildrenOfType(file, io.github.hhenson.hgl.psi.HglExpectClause::class.java)
        assertSize(11, clauses)
        assertEquals(io.github.hhenson.hgl.psi.HglTypes.EXPECT_KW, clauses.first().firstChild.node.elementType)
        val local = PsiTreeUtil.findChildOfType(file, HglLocalDecl::class.java)!!
        assertEquals("expect", local.name)
        assertEquals(io.github.hhenson.hgl.psi.HglTypes.IDENTIFIER, local.ident?.firstChild?.node?.elementType)

        val missingRaisesText = """
            module demo
            const fn broken(x: i64) -> i64
                expect x > 0
                expect x < 10 raises "numeric.out_of_range"
            {
                return x
            }
        """.trimIndent()
        val missingRaises = createPsiFile("missing_raises.hgl", missingRaisesText)
        val errors = layoutErrors(missingRaises)
        assertSize(1, errors)
        val errorOffset = errors.single().textOffset
        val expectLine = missingRaisesText.lines().indexOfFirst { it.trim() == "expect x > 0" }
        val errorLine = com.intellij.openapi.util.text.StringUtil.offsetToLineNumber(missingRaisesText, errorOffset)
        assertEquals("error should stay on the expect line without raises", expectLine, errorLine)
        assertSize(2, PsiTreeUtil.findChildrenOfType(missingRaises, io.github.hhenson.hgl.psi.HglExpectClause::class.java))

        // LEX-5: an incomplete header continues across one logical break, so a guard attaches to
        // its signature, and the condition follows `expect`, across zero or one break. A LEX-21
        // multiline comment supplies a break. Two breaks, as around a blank line, separate.
        val oneBreak = listOf(" ", "\n", " /* one\nline */ ", " /** one\nline */ ")
        val twoBreaks = listOf("\n\n", "\n/* one\nline */ ", " /* one\nline */\n", " /* one\nline */ /* two\nlines */ ")
        fun guarded(beforeExpect: String, afterExpect: String) =
            "module demo\nconst fn guarded(x: i64) -> i64${beforeExpect}expect${afterExpect}x > 0 raises \"numeric.out_of_range\"\n{\n    return x\n}\n"
        for (gap in oneBreak) {
            for (text in listOf(guarded(gap, " "), guarded("\n    ", gap))) {
                val file = createPsiFile("guarded.hgl", text)
                val errors = layoutErrors(file)
                assertTrue(text + errors.joinToString { it.errorDescription }, errors.isEmpty())
                val function = PsiTreeUtil.findChildOfType(file, io.github.hhenson.hgl.psi.HglFunctionDecl::class.java)!!
                val clause = function.expectClauseList.single()
                assertEquals(text, "x > 0", clause.expr?.text)
                assertNotNull(text, clause.raisesKw)
            }
        }
        for (gap in twoBreaks) {
            // A separated guard is no clause of the signature before it, whose body is missing.
            val detached = guarded(gap, " ")
            val detachedFile = createPsiFile("detached.hgl", detached)
            val detachedErrors = layoutErrors(detachedFile)
            assertFalse(detached, detachedErrors.isEmpty())
            assertTrue(detached, PsiTreeUtil.findChildrenOfType(detachedFile, io.github.hhenson.hgl.psi.HglExpectClause::class.java).isEmpty())
            assertTrue(detached, detachedErrors.first().textOffset <= detached.indexOf("expect"))

            // A separated condition leaves the clause without one, reported on the `expect` line.
            val missing = guarded("\n    ", gap)
            val missingFile = createPsiFile("missing_condition.hgl", missing)
            val missingErrors = layoutErrors(missingFile)
            assertFalse(missing, missingErrors.isEmpty())
            assertNotNull(missing, PsiTreeUtil.findChildOfType(missingFile, io.github.hhenson.hgl.psi.HglExpectClause::class.java))
            val expectLine = missing.lines().indexOfFirst { it.trimStart().startsWith("expect") }
            assertEquals(missing, expectLine,
                com.intellij.openapi.util.text.StringUtil.offsetToLineNumber(missing, missingErrors.first().textOffset))
        }

        // A condition after the break may begin with a parameter named `expect`, or with a module
        // alias `expect` that qualifies a call (`use limits as expect`). A call's or an index's
        // delimiter continues the name only directly after it (LEX-27).
        for (condition in listOf("expect > 0", "expect - 1 >= 0", "expect in limits", "expect(limits)",
                "expect[0] > 0", "expect::allowed(limits)", "expect::allowed(limits) && expect > 0")) {
            for (gap in listOf("\n    ", " /* one\nline */ ")) {
                val text = "module demo\nuse limits as expect\nconst fn named(expect: i64, limits: set<i64>) -> bool\n    expect${gap}$condition raises \"numeric.out_of_range\"\n{\n    return true\n}\n"
                val file = createPsiFile("named.hgl", text)
                val errors = layoutErrors(file)
                assertTrue(text + errors.joinToString { it.errorDescription }, errors.isEmpty())
                val clause = PsiTreeUtil.findChildOfType(file, io.github.hhenson.hgl.psi.HglExpectClause::class.java)!!
                assertEquals(text, condition, clause.expr?.text)
                if ("::" in condition) {
                    assertEquals(text, "expect::allowed(limits)",
                        PsiTreeUtil.findChildOfType(clause, io.github.hhenson.hgl.psi.HglCallExpr::class.java)?.text)
                }
            }
        }

        // A bare `expect` reports its missing condition on its own line and leaves the next guard,
        // or the next declaration, whole rather than taking its first token as the condition.
        for ((gap, condition) in listOf("\n    ", " /* one\nline */ ").flatMap { gap -> listOf("x > 0", "(x > 0)", "[x] == [0]").map { gap to it } }) {
            val guardText = "module demo\nconst fn editing(x: i64) -> i64\n    expect${gap}expect $condition raises \"numeric.out_of_range\"\n{\n    return x\n}\n"
            val guardFile = createPsiFile("bare_guard.hgl", guardText)
            val guardErrors = layoutErrors(guardFile)
            assertSize(1, guardErrors)
            assertEquals(guardText, 2, com.intellij.openapi.util.text.StringUtil.offsetToLineNumber(guardText, guardErrors.single().textOffset))
            val editing = PsiTreeUtil.findChildOfType(guardFile, io.github.hhenson.hgl.psi.HglFunctionDecl::class.java)!!
            assertEquals(guardText, listOf(null, condition), editing.expectClauseList.map { it.expr?.text })
            assertNotNull(guardText, editing.expectClauseList.last().raisesKw)
            assertEquals(guardText, "return x", editing.block?.let { PsiTreeUtil.findChildOfType(it, HglReturnStmt::class.java) }?.text)

            for (sibling in listOf("fn next() -> i64 { return 1 }", "const fn next() -> i64 { return 1 }")) {
                val siblingText = "module demo\nconst fn editing(x: i64) -> i64\n    expect${gap}$sibling\n"
                val siblingFile = createPsiFile("bare_sibling.hgl", siblingText)
                assertFalse(siblingText, layoutErrors(siblingFile).isEmpty())
                val declarations = PsiTreeUtil.findChildrenOfType(siblingFile, io.github.hhenson.hgl.psi.HglFunctionDecl::class.java)
                assertEquals(siblingText, listOf("editing", "next"), declarations.map { it.name })
                assertEquals(siblingText, sibling, declarations.last().text)
                assertEquals(siblingText, "return 1", declarations.last().block?.let { PsiTreeUtil.findChildOfType(it, HglReturnStmt::class.java) }?.text)
            }
        }

        rejected("operator clamp<T>(x: T) -> T\n    expect x > 0 raises \"numeric.out_of_range\"")
        rejected("native const fn allowed(lot: i64) -> bool\n    expect lot > 0 raises \"numeric.out_of_range\"")
        rejected("const fn wrong<T>(x: T) -> T\n    expect x > 0 raises \"numeric.out_of_range\"\n    requires T == i64\n{ return x }")
    }

    fun testListLoopAcceptsTwoNamesWhilePackLoopKeepsOne() {
        val file = accepted("""
            module demo.loops
            const fn doubled_dict(prices: dict<str, f64>) -> list<f64> =>
                [for key, price in prices: price * 2.0]
            const fn multiline(prices: dict<str, f64>) -> list<f64> =>
                [for key,
                    price in prices: price * 2.0]
            fn packed<R, ...Ps>(f: fn(...{Ps}) -> R, args: ...{Ps}) -> R {
                let given = {for arg in arg_keys(Ps): args[arg]}
                return f(...given)
            }
            const fn block_with_for(entries: dict<str, i64>) -> i64 {
                return { for key, value in entries { value } }
            }
        """)
        val loops = PsiTreeUtil.findChildrenOfType(file, io.github.hhenson.hgl.psi.HglLoopEntries::class.java)
        assertEquals(listOf(2, 2, 1), loops.map { it.forBindingList.size })
        rejected("const fn bad(entries: dict<str, i64>) => {for key, value in entries: value}")
        rejected("const fn three(entries: dict<str, i64>) => [for a, b, c in entries: c]")
    }

    /** SVC-2, SVC-3a/b, SVC-10, SVC-11, SVC-30: interfaces, adaptors, bind, interface_reference. */
    fun testServicesAdaptorsBindAndInterfaceReferences() {
        val file = accepted("""
            module demo.services

            export feed ticks() -> Tick
            export subscribe quotes(symbol: str) -> f64
            export subscribe recent<T, const n: i64>(symbol: str) -> list<T, n> requires n != 0
            export request place{timeout: duration = 5s}(order: atomic<Order>) -> response<atomic<Order>, Ack>
            channel fix_channel(send: Msg) -> Msg
            channel inbound() -> Msg
            channel outbound(send: Msg)
            channel ping()

            export adaptor fix serves ticks, quotes, place {
                let msgs = burst(fix_channel(outbound_msg(place.requests, quotes.keys)))
                let capped = burst{max_burst: 500}(fix_channel(outbound_msg(place.requests, quotes.keys)))
                let merged = conflate(fix_channel(outbound_msg(place.requests, quotes.keys)))
                ticks = ticks_of(msgs)
                quotes = quotes_of(msgs, quotes.keys)
                place = acks_of(msgs)
            }

            export adaptor store<T>{scale: i64 = 1}
                serves recent<T, 5>
                requires T in {i64, f64}
            {
                recent = empty()
            }

            export native adaptor fix_socket{host: str, port: i64 = 9876} serves fix_channel

            fn client(symbols: list<str>, order: atomic<Order>) {
                let last = ticks()
                let px = quotes("ABC")
                let px_b = quotes{path: "venue.b"}("ABC")
                let ack = place{timeout: 1s}(order)
                let latest_val = recent<f64, 5>{path: "b"}("ABC")
                let mapped = map(quotes{path: "venue.b"}, symbols)
                let mapped_named = map(f: quotes{path: "venue.b"}, items: symbols)
                let mapped_qualified = map(market::quotes{path: "venue.b"}, symbols)
                let mapped_generic = map(recent<f64, 5>{path: "venue.b"}, symbols)
                let mapped_spaced = map(recent<f64, 5> {path: "venue.b"}, symbols)
                let mapped_comment = map(recent<f64, 5> /* opt */ {path: "venue.b"}, symbols)
            }

            test stubbed {
                adaptor stub serves fix_channel {
                    fix_channel = fix_channel.send
                }
                bind fix
                bind stub
                bind store<f64>{scale: 2} at "venue.b"
                assert eval client(symbols: [], order: ord) == 0
            }

            integration_test live {
                bind{max_pending: 10_000, max_status_pending: 50} fix_socket{host: "fix.example"} at "venue.b"
                inject run_config{length: 1s}
                let out = run client(symbols: [], order: ord)
            }
        """)
        val interfaces = PsiTreeUtil.findChildrenOfType(file, io.github.hhenson.hgl.psi.HglInterfaceDecl::class.java)
        assertEquals(listOf("ticks", "quotes", "recent", "place", "fix_channel", "inbound", "outbound", "ping"),
            interfaces.map { it.name })
        val adaptors = PsiTreeUtil.findChildrenOfType(file, io.github.hhenson.hgl.psi.HglAdaptorDecl::class.java)
        assertEquals(listOf("fix", "store", "stub"), adaptors.map { it.name })
        val nativeAdaptors = PsiTreeUtil.findChildrenOfType(file, io.github.hhenson.hgl.psi.HglNativeAdaptorDecl::class.java)
        assertEquals(listOf("fix_socket"), nativeAdaptors.map { it.name })
        val binds = PsiTreeUtil.findChildrenOfType(file, io.github.hhenson.hgl.psi.HglBindStatement::class.java)
        assertSize(4, binds)
        val interfaceRefs = PsiTreeUtil.findChildrenOfType(file, io.github.hhenson.hgl.psi.HglInterfaceReference::class.java)
        assertEquals(
            listOf(
                """quotes{path: "venue.b"}""",
                """quotes{path: "venue.b"}""",
                """market::quotes{path: "venue.b"}""",
                """recent<f64, 5>{path: "venue.b"}""",
                """recent<f64, 5> {path: "venue.b"}""",
                """recent<f64, 5> /* opt */ {path: "venue.b"}""",
            ),
            interfaceRefs.map { it.text },
        )
        val applications = PsiTreeUtil.findChildrenOfType(file, HglAppliedConstructorExpr::class.java)
        assertEquals(listOf("""recent<f64, 5>{path: "b"}("ABC")"""), applications.map { it.text })

        accepted("""
            module demo.services part provider

            native adaptor fix_socket{host: str, port: i64 = 9876} serves fix_channel {
                start;
                when;
                stop;
            }
        """)

        // Malformed interface signatures, gap before `<`, and newline before `{` on generic interface_reference.
        rejected("feed bad(x: i64) -> i64")
        rejected("feed bad()")
        rejected("subscribe bad() -> i64")
        rejected("subscribe bad(a: str, b: str) -> i64")
        rejected("request bad(x: i64) -> response<i64, i64>")
        rejected("channel wide(a: i64, b: i64) -> i64")
        rejected("""fn f() => map(recent <f64, 5>{path: "b"}, symbols)""")
        rejected("fn f() => map(recent<f64, 5>\n{path: \"b\"}, symbols)")
    }

    /** SVC-50, SVC-51: `publish` is the fifth interface kind, with one parameter, no result and no options. */
    fun testPublishDeclarationsParseAndMalformedOnesAreRejected() {
        val file = accepted("""
            module demo.publish

            struct Event {
                who: str
            }

            export publish audit(event: Event)
            publish marks<T>(by_symbol: dict<str, T>) requires T in {i64, f64}
            export publish recent(prices: rolling_window<f64, 3>)

            export feed seen() -> i64
            export adaptor journal serves audit, seen {
                seen = count_of(audit.event)
            }

            fn client(event: Event) {
                audit(event)
                audit{path: "b"}(event)
                market::audit{path: "b"}(event)
            }
        """)
        val interfaces = PsiTreeUtil.findChildrenOfType(file, io.github.hhenson.hgl.psi.HglInterfaceDecl::class.java)
        assertEquals(listOf("audit", "marks", "recent", "seen"), interfaces.map { it.name })
        val parameters = interfaces.take(3).map { it.functionSignature!!.parameterList.single().name }
        assertEquals(listOf("event", "by_symbol", "prices"), parameters)
        assertEmpty(interfaces.take(3).mapNotNull { it.functionSignature!!.node.findChildByType(io.github.hhenson.hgl.psi.HglTypes.ARROW) })

        rejected("publish bad(x: i64) -> i64")
        rejected("publish bad()")
        rejected("publish bad(a: i64, b: i64)")
        rejected("publish bad{path: str}(x: i64)")
        rejected("publish bad(x)")
    }

    /** LEX-10: `publish` is a keyword only where an interface begins; elsewhere an ordinary name. */
    fun testPublishParsesAsAnOrdinaryNameOutsideItsPlace() {
        val file = accepted("""
            module demo.ordinary_publish

            fn publish(value: i64) -> i64 => value

            fn uses() -> i64 {
                let publish = 1
                let called = publish + 2
                return called
            }

            test ordinary_in_test {
                publish(4)
            }
        """)
        assertEmpty(PsiTreeUtil.findChildrenOfType(file, io.github.hhenson.hgl.psi.HglInterfaceDecl::class.java))
        val app = accepted("""
            application demo.ordinary_publish.live
            publish(1)
            run publish(2)
        """)
        assertEmpty(PsiTreeUtil.findChildrenOfType(app, io.github.hhenson.hgl.psi.HglInterfaceDecl::class.java))
        assertEquals(listOf("publish(1)"), PsiTreeUtil.findChildrenOfType(app, io.github.hhenson.hgl.psi.HglStoreCall::class.java).map { it.text })
    }

    /** LEX-10, SVC-2, SVC-11, SVC-16: contextual service/adaptor words remain ordinary names outside their places. */
    fun testServiceAndAdaptorWordsParseAsOrdinaryNamesOutsideTheirPlaces() {
        val moduleFile = accepted("""
            module demo.ordinary

            fn feed(at: i64) -> i64 => at
            fn subscribe(value: i64) -> i64 => value
            fn request(value: i64) -> i64 => value
            fn channel(value: i64) -> i64 => value
            fn adaptor(value: i64) -> i64 => value
            fn serves(value: i64) -> i64 => value
            fn bind{limit: i64 = 1}(x: i64) -> i64 => x + limit
            fn at(x: i64) -> i64 => x
            fn burst(x: i64) -> i64 => x
            fn conflate(x: i64) -> i64 => x

            fn uses(items: list<i64>) -> i64 {
                let feed = 1
                let subscribe = 2
                let request = 3
                let channel = 4
                let adaptor = 5
                let serves = 6
                let bind = 7
                let at = 8
                let burst = 9
                let conflate = 10
                let member = feed in items
                let called = feed(1) + bind{limit: 2}(3) + burst(4) + conflate(5) + at(6)
                return feed + subscribe + request + channel + adaptor + serves + bind + at + burst + conflate + called
            }

            test ordinary_in_test {
                adaptor(1)
                bind{limit: 2}(3)
                feed(4)
                burst(5)
                conflate(6)
                at(7)
            }

            test bind_followed_by_at_call {
                bind desk
                at(1)
            }
        """)
        assertEmpty(PsiTreeUtil.findChildrenOfType(moduleFile, io.github.hhenson.hgl.psi.HglInterfaceDecl::class.java))
        assertEmpty(PsiTreeUtil.findChildrenOfType(moduleFile, io.github.hhenson.hgl.psi.HglAdaptorDecl::class.java))
        val binds = PsiTreeUtil.findChildrenOfType(moduleFile, io.github.hhenson.hgl.psi.HglBindStatement::class.java)
        assertEquals(listOf("bind desk"), binds.map { it.text })
        val calls = PsiTreeUtil.findChildrenOfType(moduleFile, HglCallExpr::class.java).map { it.text }
        assertTrue(calls.toString(), calls.containsAll(listOf("bind{limit: 2}(3)", "adaptor(1)", "feed(4)", "burst(5)", "at(1)")))

        // Top-level calls in an application: `feed(1)` and `bind{limit: 1}(x)` are store calls, not declarations or binds.
        val appFile = accepted("""
            application demo.ordinary.live
            feed(1)
            bind{limit: 1}(x)
            adaptor(2)
            run burst(at(3))
        """)
        assertEmpty(PsiTreeUtil.findChildrenOfType(appFile, io.github.hhenson.hgl.psi.HglInterfaceDecl::class.java))
        assertEmpty(PsiTreeUtil.findChildrenOfType(appFile, io.github.hhenson.hgl.psi.HglAdaptorDecl::class.java))
        assertEmpty(PsiTreeUtil.findChildrenOfType(appFile, io.github.hhenson.hgl.psi.HglBindStatement::class.java))
        val storeCalls = PsiTreeUtil.findChildrenOfType(appFile, io.github.hhenson.hgl.psi.HglStoreCall::class.java)
        assertEquals(listOf("feed(1)", "bind{limit: 1}(x)", "adaptor(2)"), storeCalls.map { it.text })
    }

}
