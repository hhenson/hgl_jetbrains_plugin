package io.github.hhenson.hgl

import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.util.PsiTreeUtil

/** Typing quotes in an HGL editor. */
class HglQuoteTypingTest : HglEditorFixture() {

    private val block = "\"\"\""

    private fun typing(before: String, keys: String, after: String) {
        myFixture.configureByText("a.hgl", before)
        keys.forEach { myFixture.type(it) }
        myFixture.checkResult(after)
    }

    fun testAQuoteIsPairedWhereAStringCanStart() {
        typing("let a = <caret>", "\"", "let a = \"<caret>\"")
        typing("let a = <caret>\nlet b = 1\n", "\"", "let a = \"<caret>\"\nlet b = 1\n")
        typing("let a = f(<caret>)\n", "\"", "let a = f(\"<caret>\")\n")
        typing("let a = f(<caret>, 1)\n", "\"", "let a = f(\"<caret>\", 1)\n")
        typing("let a = xs[<caret>]\n", "\"", "let a = xs[\"<caret>\"]\n")
        typing("let a = <caret> + \"b\"\n", "\"", "let a = \"<caret>\" + \"b\"\n")
        typing("<caret>", "\"", "\"<caret>\"")
    }

    fun testTypingTheClosingQuoteStepsOverIt() {
        typing("let a = <caret>\n", "\"\"", "let a = \"\"<caret>\n")
        typing("let a = <caret>", "\"ab\"", "let a = \"ab\"<caret>")
        typing("let a = \"a\\\\<caret>\"\n", "\"", "let a = \"a\\\\\"<caret>\n")
    }

    fun testBeforeAnUnterminatedString() {
        typing("let a = <caret>\nlet b = \"x\n", "\"", "let a = \"<caret>\"\nlet b = \"x\n")
        typing("let a = f(<caret>, \"x\n", "\"", "let a = f(\"<caret>\", \"x\n")
        typing("let a = <caret> \"x", "\"", "let a = \"<caret>\" \"x")
        // Directly before it, the quote stays single.
        typing("let a = <caret>\"x\n", "\"", "let a = \"<caret>\"x\n")
    }

    fun testNoPartnerBeforeAWord() {
        typing("let a = <caret>word\n", "\"", "let a = \"<caret>word\n")
        typing("let a = <caret>word\"\n", "\"", "let a = \"<caret>word\"\n")
        typing("let a = <caret>1\n", "\"", "let a = \"<caret>1\n")
    }

    fun testBackspaceRemovesAnEmptyPair() {
        typing("let a = <caret>", "\"\b", "let a = <caret>")
        typing("let a = f(\"<caret>\")\n", "\b", "let a = f(<caret>)\n")
        typing("let a = \"\"<caret>\n", "\b", "let a = \"<caret>\n")
        typing("let a = \"b<caret>\"\n", "\b", "let a = \"<caret>\"\n")
        typing("# \"<caret>\"\n", "\b", "# <caret>\"\n")
        typing("let a = \"\\\"<caret>\"\n", "\b", "let a = \"\\<caret>\"\n")
    }

    fun testNoPairingInAComment() {
        typing("# say <caret>", "\"", "# say \"<caret>")
        typing("# say <caret>\n", "\"\"\"", "# say \"\"\"<caret>\n")
        typing("/* say <caret> */\n", "\"", "/* say \"<caret> */\n")
        typing("/** say <caret>\n*/\n", "\"\"\"", "/** say \"\"\"<caret>\n*/\n")
        typing("/* say <caret>", "\"", "/* say \"<caret>")
    }

    fun testNoPairingInsideAnotherString() {
        typing("let a = \"b <caret> c\"\n", "\"", "let a = \"b \"<caret> c\"\n")
        typing("let a = \"b <caret>", "\"", "let a = \"b \"<caret>")
        typing("let a = $block\n    b <caret>\n    $block\n", "\"", "let a = $block\n    b \"<caret>\n    $block\n")
        typing("let a = $block\n    <caret>\n    $block\n", "\"\"", "let a = $block\n    \"\"<caret>\n    $block\n")
    }

    fun testNoPairingAfterAnEscape() {
        typing("let a = \"b\\<caret>", "\"", "let a = \"b\\\"<caret>")
        typing("let a = \"b\\<caret>\"\n", "\"", "let a = \"b\\\"<caret>\"\n")
        typing("let a = \\<caret>\n", "\"", "let a = \\\"<caret>\n")
    }

    fun testAnApostropheIsNotAQuote() {
        typing("let a = <caret>\n", "'", "let a = '<caret>\n")
    }

    fun testTheThirdQuoteClosesATextBlock() {
        typing("let t = <caret>", block, "let t = $block\n    <caret>\n    $block")
        typing("let t = \"\"<caret>\n", "\"", "let t = $block\n    <caret>\n    $block\n")
        typing("let t = f(<caret>)\n", block, "let t = f($block\n    <caret>\n    $block)\n")
        typing(
            "let t = <caret>\nlet u = \"x\n", block,
            "let t = $block\n    <caret>\n    $block\nlet u = \"x\n",
        )
        val later = "let u = f(\n    $block\n    x\n    $block,\n)\n"
        typing("let t = <caret>\n$later", block, "let t = $block\n    <caret>\n    $block\n$later")
    }

    fun testATypedTextBlockParses() {
        myFixture.configureByText("a.hgl", "module m\n\nfn f() -> str {\n    let t = <caret>\n    return t\n}\n")
        (block + "Usage").forEach { myFixture.type(it) }
        myFixture.checkResult(
            "module m\n\nfn f() -> str {\n    let t = $block\n        Usage<caret>\n        $block\n    return t\n}\n",
        )
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        assertNull(PsiTreeUtil.findChildOfType(myFixture.file, PsiErrorElement::class.java))
    }

    fun testTheClosingQuotesOfATextBlockAreNotPaired() {
        // Stepping over the quotes already there.
        typing("let t = $block\n    a\n    <caret>$block\n", block, "let t = $block\n    a\n    $block<caret>\n")
        // Writing a missing closing delimiter.
        typing("let t = $block\n    a\n    <caret>", block, "let t = $block\n    a\n    $block<caret>")
        typing("let t = $block\n    a\n    <caret>\n", block, "let t = $block\n    a\n    $block<caret>\n")
        // Writing the opening above a closing delimiter that is already there.
        typing("let t = <caret>\n    a\n    $block\n", block, "let t = $block<caret>\n    a\n    $block\n")
    }

    fun testTheQuoteInsertionSettingIsRespected() {
        val settings = CodeInsightSettings.getInstance()
        val before = settings.AUTOINSERT_PAIR_QUOTE
        settings.AUTOINSERT_PAIR_QUOTE = false
        try {
            typing("let a = <caret>\n", "\"", "let a = \"<caret>\n")
            typing("let a = <caret>\n", block, "let a = $block<caret>\n")
            typing("let a = \"<caret>\"\n", "\"", "let a = \"\"<caret>\"\n")
            typing("let a = \"<caret>\"\n", "\b", "let a = <caret>\"\n")
        } finally {
            settings.AUTOINSERT_PAIR_QUOTE = before
        }
    }
}
