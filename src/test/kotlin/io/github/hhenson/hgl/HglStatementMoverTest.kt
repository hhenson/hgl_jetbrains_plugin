package io.github.hhenson.hgl

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.util.PsiTreeUtil

/** Move Statement Up/Down over whole HGL constructs. */
class HglStatementMoverTest : HglEditorFixture() {

    fun testStatementDown() = move(
        "module m\n\nfn f() -> i64 {\n    let <caret>a = 1\n    let b = 2\n    return a + b\n}\n",
        "module m\n\nfn f() -> i64 {\n    let b = 2\n    let a = 1\n    return a + b\n}\n",
        down = true,
    )

    fun testStatementUp() = move(
        "module m\n\nfn f() -> i64 {\n    let a = 1\n    let <caret>b = 2\n    return a + b\n}\n",
        "module m\n\nfn f() -> i64 {\n    let b = 2\n    let a = 1\n    return a + b\n}\n",
        down = false,
    )

    private val multiLine = "    let a = g(\n        1,\n    )\n"

    fun testMultiLineStatementMovesWholeFromAnyLine() = move(
        "module m\n\nfn f() -> i64 {\n    let a = g(\n        <caret>1,\n    )\n    let b = 2\n    return a + b\n}\n" +
            "fn g(x: i64) -> i64 => x\n",
        "module m\n\nfn f() -> i64 {\n    let b = 2\n$multiLine    return a + b\n}\nfn g(x: i64) -> i64 => x\n",
        down = true,
    )

    fun testStatementMovesPastMultiLineStatement() = move(
        "module m\n\nfn f() -> i64 {\n$multiLine    let <caret>b = 2\n    return a + b\n}\nfn g(x: i64) -> i64 => x\n",
        "module m\n\nfn f() -> i64 {\n    let b = 2\n$multiLine    return a + b\n}\nfn g(x: i64) -> i64 => x\n",
        down = false,
    )

    private val fields = "module m\n\nstruct S {\n    a: i64\n    b: str\n    c: bool\n}\n"

    fun testStructFieldDown() = move(
        fields.replace("    a:", "    <caret>a:"),
        fields.replace("    a: i64\n    b: str\n", "    b: str\n    a: i64\n"),
        down = true,
    )

    fun testStructFieldUp() = move(
        fields.replace("    c:", "    <caret>c:"),
        fields.replace("    b: str\n    c: bool\n", "    c: bool\n    b: str\n"),
        down = false,
    )

    fun testFirstAndLastStructFieldStay() {
        unchanged(fields.replace("    a:", "    <caret>a:"), down = false)
        unchanged(fields.replace("    c:", "    <caret>c:"), down = true)
    }

    private val first = "/** First.\n    Spans lines. */\n@suppress_warning(\"name.hides_declaration\")\nfn first() -> i64 => 1\n"
    private val second = "/** Second. */\nfn second() -> i64 => 2\n"

    fun testDeclarationMovesWithDocumentationAndAnnotationDown() = move(
        "module m\n" + first.replace("First.", "<caret>First.") + second,
        "module m\n$second$first",
        down = true,
    )

    fun testDeclarationMovesWithDocumentationUp() = move(
        "module m\n$first" + second.replace("fn second", "fn <caret>second"),
        "module m\n$second$first",
        down = false,
    )

    fun testFirstAndLastDeclarationStay() {
        unchanged("module m\n" + first.replace("fn first", "fn <caret>first") + second, down = false)
        unchanged("module m\n$first" + second.replace("fn second", "fn <caret>second"), down = true)
    }

    fun testModuleHeaderStays() {
        unchanged("module <caret>m\nfn f() -> i64 => 1\n", down = true)
    }

    private val block = "module m\n\nfn f() -> i64 {\n    let a = 1\n    let b = 2\n}\n"

    fun testFirstAndLastStatementOfABlockStay() {
        unchanged(block.replace("let a", "let <caret>a"), down = false)
        unchanged(block.replace("let b", "let <caret>b"), down = true)
    }

    fun testStatementStaysOutOfANestedBlock() {
        val source = "module m\n\nfn f(x: i64) -> i64 {\n    let a = 1\n    if x > 0 {\n        return a\n    }\n    return 0\n}\n"
        move(
            source.replace("let a", "let <caret>a"),
            "module m\n\nfn f(x: i64) -> i64 {\n    if x > 0 {\n        return a\n    }\n    let a = 1\n    return 0\n}\n",
            down = true,
        )
        unchanged(source.replace("return a", "return <caret>a"), down = true)
        unchanged(source.replace("return a", "return <caret>a"), down = false)
    }

    fun testBlankLineIsOneStep() = move(
        "module m\n\nfn f() -> i64 {\n    let <caret>a = 1\n\n    let b = 2\n}\n",
        "module m\n\nfn f() -> i64 {\n\n    let a = 1\n    let b = 2\n}\n",
        down = true,
    )

    fun testBlankLineBetweenStatementsStepsOverOneNeighbour() {
        move(
            "module m\n\nfn f() -> i64 {\n    let a = 1\n<caret>\n    let b = 2\n    return a + b\n}\n",
            "module m\n\nfn f() -> i64 {\n    let a = 1\n    let b = 2\n\n    return a + b\n}\n",
            down = true,
        )
        unchanged("module m\n\nfn f() -> i64 {\n<caret>\n    let a = 1\n}\n", down = false)
    }

    private val quotes = "\"\"\""
    private val textBlock = "module m\n\nfn f() -> str {\n    let t = $quotes\n        Usage\n\n        $quotes\n" +
        "    let u = t\n    return u\n}\n"

    fun testBlankLineInATextBlockMovesItsStatement() {
        val inside = textBlock.replace("Usage\n\n", "Usage\n<caret>\n")
        move(
            inside,
            "module m\n\nfn f() -> str {\n    let u = t\n    let t = $quotes\n        Usage\n\n        $quotes\n    return u\n}\n",
            down = true,
        )
        unchanged(inside, down = false)
    }

    fun testBlankLineStepsOverATextBlockWhole() = move(
        textBlock.replace("{\n    let t", "{\n<caret>\n    let t"),
        textBlock.replace("$quotes\n    let u", "$quotes\n\n    let u"),
        down = true,
    )

    private val documented = "module m\n/** First.\n\n    More. */\nfn first() -> i64 => 1\nfn second() -> i64 => 2\n"

    fun testBlankLineInADocumentationCommentMovesItsDeclaration() {
        val inside = documented.replace("First.\n\n", "First.\n<caret>\n")
        move(inside, "module m\nfn second() -> i64 => 2\n/** First.\n\n    More. */\nfn first() -> i64 => 1\n", down = true)
        unchanged(inside, down = false)
    }

    fun testBlankLineAfterADocumentationCommentMovesItsDeclaration() = move(
        "module m\n/** First. */\n<caret>\nfn first() -> i64 => 1\nfn second() -> i64 => 2\n",
        "module m\nfn second() -> i64 => 2\n/** First. */\n\nfn first() -> i64 => 1\n",
        down = true,
    )

    fun testBlankLineInAContinuedExpressionMovesItsStatement() {
        val inside = "module m\n\nfn f() -> i64 {\n    let a = g(\n<caret>\n        1,\n    )\n    let b = 2\n    return a + b\n}\n" +
            "fn g(x: i64) -> i64 => x\n"
        move(
            inside,
            "module m\n\nfn f() -> i64 {\n    let b = 2\n    let a = g(\n\n        1,\n    )\n    return a + b\n}\n" +
                "fn g(x: i64) -> i64 => x\n",
            down = true,
        )
        unchanged(inside, down = false)
    }

    fun testTrailingCommentMovesWithItsLine() = move(
        "module m\n\nfn f() -> i64 {\n    let <caret>a = 1 # one\n    let b = 2\n    return a\n}\n",
        "module m\n\nfn f() -> i64 {\n    let b = 2\n    let a = 1 # one\n    return a\n}\n",
        down = true,
    )

    fun testSwitchArmStatementsStayInTheirArm() {
        val source = "module m\n\nfn f(x: i64) -> i64 {\n    switch x {\n        case 1:\n            let a = 1\n" +
            "            return a\n        default:\n            return 0\n    }\n}\n"
        move(
            source.replace("let a", "let <caret>a"),
            source.replace("            let a = 1\n            return a\n", "            return a\n            let a = 1\n"),
            down = true,
        )
        unchanged(source.replace("return a", "return <caret>a"), down = true)
        unchanged(source.replace("return 0", "return <caret>0"), down = false)
    }

    fun testSelectionMovesItsStatementsTogether() = move(
        "module m\n\nfn f() -> i64 {\n    <selection>let a = 1\n    let b = 2\n</selection>    let c = 3\n    return c\n}\n",
        "module m\n\nfn f() -> i64 {\n    let c = 3\n    let a = 1\n    let b = 2\n    return c\n}\n",
        down = true,
    )

    private fun move(before: String, after: String, down: Boolean) {
        myFixture.configureByText("m.hgl", before)
        assertParses()
        myFixture.performEditorAction(action(down))
        myFixture.checkResult(after)
        assertParses()
    }

    private fun unchanged(source: String, down: Boolean) {
        myFixture.configureByText("m.hgl", source)
        assertParses()
        val text = myFixture.editor.document.text
        myFixture.performEditorAction(action(down))
        assertEquals(text, myFixture.editor.document.text)
    }

    private fun action(down: Boolean) =
        if (down) IdeActions.ACTION_MOVE_STATEMENT_DOWN_ACTION else IdeActions.ACTION_MOVE_STATEMENT_UP_ACTION

    private fun assertParses() {
        val errors = PsiTreeUtil.collectElementsOfType(myFixture.file, PsiErrorElement::class.java)
        assertEmpty(errors.map { "${it.textOffset}: ${it.errorDescription}" })
    }
}
