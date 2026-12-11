package io.github.hhenson.hgl

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.util.TextRange
import com.intellij.psi.codeStyle.CodeStyleManager

/** Reformat Code and Enter in an HGL editor. */
class HglFormattingEditorTest : HglEditorFixture() {

    fun testReformatCode() {
        myFixture.configureByText(
            "a.hgl",
            "module m\nfn f() -> i64 {\nlet x = g(\n1,\n)\n        return x\n}\nfn g(a: i64) -> i64 => a\n",
        )
        WriteCommandAction.runWriteCommandAction(project) {
            CodeStyleManager.getInstance(project).reformat(myFixture.file)
        }
        myFixture.checkResult(
            "module m\nfn f() -> i64 {\n    let x = g(\n        1,\n    )\n    return x\n}\n\nfn g(a: i64) -> i64 => a\n",
        )
    }

    fun testReformatSelectionChangesOnlyItsLines() {
        val text = "module m\n\nfn f() -> i64 {\nlet x = 1\nreturn x\n}\n"
        myFixture.configureByText("a.hgl", text)
        val line = text.indexOf("return")
        WriteCommandAction.runWriteCommandAction(project) {
            CodeStyleManager.getInstance(project).reformatText(myFixture.file, listOf(TextRange(line, line + 6)))
        }
        myFixture.checkResult("module m\n\nfn f() -> i64 {\nlet x = 1\n    return x\n}\n")
    }

    /** Selecting a text block's content moves the whole block with its line, so its value stays (LEX-25). */
    fun testReformatSelectionInsideATextBlock() {
        val quotes = "\"\"\""
        val text = "module m\n\nfn f() -> str {\nlet t = $quotes\n    Usage\n    $quotes\nreturn t\n}\n"
        myFixture.configureByText("a.hgl", text)
        val content = text.indexOf("Usage")
        WriteCommandAction.runWriteCommandAction(project) {
            CodeStyleManager.getInstance(project).reformatText(myFixture.file, listOf(TextRange(content, content + 5)))
        }
        myFixture.checkResult("module m\n\nfn f() -> str {\n    let t = $quotes\n        Usage\n        $quotes\nreturn t\n}\n")
    }

    fun testEnterBetweenBraces() {
        myFixture.configureByText("a.hgl", "module m\n\nfn f() -> i64 {<caret>}\n")
        myFixture.type('\n')
        myFixture.checkResult("module m\n\nfn f() -> i64 {\n    <caret>\n}\n")
    }

    fun testEnterAfterAnOperatorContinues() {
        myFixture.configureByText("a.hgl", "module m\n\nfn f(a: i64) -> i64 {\n    let x = a +<caret>\n    return x\n}\n")
        myFixture.type('\n')
        myFixture.checkResult("module m\n\nfn f(a: i64) -> i64 {\n    let x = a +\n        <caret>\n    return x\n}\n")
    }

    fun testEnterInAnArgumentList() {
        myFixture.configureByText("a.hgl", "module m\n\nfn f() -> i64 {\n    return g(1,<caret>2)\n}\n")
        myFixture.type('\n')
        myFixture.checkResult("module m\n\nfn f() -> i64 {\n    return g(1,\n        <caret>2)\n}\n")
    }

    fun testEnterAfterAStatementKeepsTheBlockIndent() {
        myFixture.configureByText("a.hgl", "module m\n\nfn f() -> i64 {\n    let x = 1<caret>\n}\n")
        myFixture.type('\n')
        myFixture.checkResult("module m\n\nfn f() -> i64 {\n    let x = 1\n    <caret>\n}\n")
    }
}
