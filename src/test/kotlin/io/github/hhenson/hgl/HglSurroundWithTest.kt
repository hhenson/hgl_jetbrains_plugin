package io.github.hhenson.hgl

import com.intellij.codeInsight.generation.surroundWith.SurroundWithHandler
import com.intellij.lang.surroundWith.Surrounder
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.util.PsiTreeUtil
import io.github.hhenson.hgl.editor.HglForSurrounder
import io.github.hhenson.hgl.editor.HglIfElseSurrounder
import io.github.hhenson.hgl.editor.HglIfSurrounder
import io.github.hhenson.hgl.editor.HglSurroundDescriptor
import io.github.hhenson.hgl.editor.HglWhileSurrounder

/** Surround With for statements. */
class HglSurroundWithTest : HglEditorFixture() {

    private fun surround(surrounder: Surrounder, before: String, after: String) {
        myFixture.configureByText("a.hgl", before)
        SurroundWithHandler.invoke(project, myFixture.editor, myFixture.file, surrounder)
        val selection = myFixture.editor.selectionModel
        val text = myFixture.editor.document.text
        val actual = text.substring(0, selection.selectionStart) + "<selection>" +
            text.substring(selection.selectionStart, selection.selectionEnd) + "</selection>" + text.substring(selection.selectionEnd)
        assertEquals(after, actual)
        assertEmpty(PsiTreeUtil.findChildrenOfType(myFixture.file, PsiErrorElement::class.java))
    }

    private fun offered(source: String): Boolean {
        myFixture.configureByText("a.hgl", source)
        val selection = myFixture.editor.selectionModel
        return HglSurroundDescriptor()
            .getElementsToSurround(myFixture.file, selection.selectionStart, selection.selectionEnd).isNotEmpty()
    }

    private fun body(statements: String): String = "module m\n\nfn f() -> i64 {\n$statements\n    return 0\n}\n"

    private val one = "    <selection>let a = 1</selection>"
    private val several = "    <selection>let a = 1\n        # keep this\n    let b = 2</selection>"

    fun testIfOnOneStatement() = surround(
        HglIfSurrounder(), body(one),
        body("    if <selection>condition</selection> {\n        let a = 1\n    }"),
    )

    fun testIfOnSeveralStatementsKeepsComments() = surround(
        HglIfSurrounder(), body(several),
        body("    if <selection>condition</selection> {\n        let a = 1\n        # keep this\n        let b = 2\n    }"),
    )

    fun testIfElseOnOneStatement() = surround(
        HglIfElseSurrounder(), body(one),
        body("    if <selection>condition</selection> {\n        let a = 1\n    } else {\n    }"),
    )

    fun testIfElseOnSeveralStatementsKeepsComments() = surround(
        HglIfElseSurrounder(), body(several),
        body("    if <selection>condition</selection> {\n        let a = 1\n        # keep this\n        let b = 2\n    } else {\n    }"),
    )

    fun testForOnOneStatement() = surround(
        HglForSurrounder(), body(one),
        body("    for <selection>item in items</selection> {\n        let a = 1\n    }"),
    )

    fun testForOnSeveralStatementsKeepsComments() = surround(
        HglForSurrounder(), body(several),
        body("    for <selection>item in items</selection> {\n        let a = 1\n        # keep this\n        let b = 2\n    }"),
    )

    fun testWhileOnOneStatement() = surround(
        HglWhileSurrounder(), body(one),
        body("    while <selection>condition</selection> {\n        let a = 1\n    }"),
    )

    fun testWhileOnSeveralStatementsKeepsComments() = surround(
        HglWhileSurrounder(), body(several),
        body("    while <selection>condition</selection> {\n        let a = 1\n        # keep this\n        let b = 2\n    }"),
    )

    fun testASelectionWithItsLeadingAndTrailingComments() = surround(
        HglIfSurrounder(), body("    <selection># first\n    let a = 1 # last</selection>"),
        body("    if <selection>condition</selection> {\n        # first\n        let a = 1 # last\n    }"),
    )

    fun testIfElseKeepsAnUnselectedLineCommentWithItsStatement() = surround(
        HglIfElseSurrounder(), body("    <selection>let a = 1</selection> # explain a"),
        body("    if <selection>condition</selection> {\n        let a = 1 # explain a\n    } else {\n    }"),
    )

    fun testALineCommentOnTheNextLineStaysOutside() = surround(
        HglIfElseSurrounder(), body("    <selection>let a = 1</selection> # explain a\n    # next\n    let b = 2"),
        body("    if <selection>condition</selection> {\n        let a = 1 # explain a\n    } else {\n    }\n    # next\n    let b = 2"),
    )

    fun testASameLineBlockCommentStaysBeforeTheEnclosingBrace() = surround(
        HglIfSurrounder(), body("    for x in xs {\n        <selection>let a = x</selection> /* c */ }"),
        body("    for x in xs {\n        if <selection>condition</selection> {\n            let a = x /* c */\n        }\n    }"),
    )

    fun testAMultiLineStatementAndANestedBody() = surround(
        HglWhileSurrounder(), body("    <selection>for x in xs {\n    let a = x\n    }</selection>"),
        body("    while <selection>condition</selection> {\n        for x in xs {\n            let a = x\n        }\n    }"),
    )

    fun testSelectingAStatementInANestedBody() = surround(
        HglIfSurrounder(), body("    for x in xs {\n        <selection>let a = x</selection>\n    }"),
        body("    for x in xs {\n        if <selection>condition</selection> {\n            let a = x\n        }\n    }"),
    )

    fun testAStatementSharingItsLineMovesToItsOwn() = surround(
        HglIfSurrounder(), body("    for x in xs { <selection>let a = x</selection> }"),
        body("    for x in xs {\n        if <selection>condition</selection> {\n            let a = x\n        }\n    }"),
    )

    fun testTheCaretLineIsSurroundedWithoutASelection() = surround(
        HglIfSurrounder(), body("    let a<caret> = 1"),
        body("    if <selection>condition</selection> {\n        let a = 1\n    }"),
    )

    fun testTheResultIsAFormattedFixedPoint() {
        myFixture.configureByText("a.hgl", body(several))
        SurroundWithHandler.invoke(project, myFixture.editor, myFixture.file, HglIfElseSurrounder())
        val text = myFixture.editor.document.text
        assertEquals(text, io.github.hhenson.hgl.formatting.HglFormatter.format(myFixture.file))
    }

    fun testASelectionThatCutsAStatementOffersNothing() {
        assertFalse(offered(body("    let a = <selection>1</selection>")))
        assertFalse(offered(body("    <selection>let a = 1\n    let b</selection> = 2")))
        assertFalse(offered(body("    let a = 1\n    l<selection>et b = 2</selection>")))
        assertFalse(offered(body("    <selection>for x in xs {\n        let a = x</selection>\n    }")))
    }

    fun testASelectionSpanningTwoBodiesOffersNothing() {
        assertFalse(offered(body("    for x in xs {\n        <selection>let a = x\n    }\n    let b = 1</selection>")))
        assertFalse(offered(body("    for x in xs {\n        let a = x\n    }\n    <selection>let b = 1\n    for y in ys {\n        let c = y</selection>\n    }")))
    }

    fun testOnlyCommentsOrNothingOfferNothing() {
        assertFalse(offered(body("    <selection># only a comment</selection>\n    let a = 1")))
        assertFalse(offered(body("    <caret>let a = 1")))
        assertFalse(offered(body("    let a = 1\n<selection>\n</selection>")))
    }

    fun testDeclarationsAndBracesOfferNothing() {
        assertFalse(offered("module m\n\n<selection>fn g() -> i64 => 1</selection>\n"))
        assertFalse(offered("module m\n\n<selection>fn f() -> i64 {\n    return 0\n}</selection>\n"))
        assertFalse(offered("module m\n\nfn f() -> i64 {\n<selection>    return 0\n}</selection>\n"))
    }

    fun testStatementsOfABodyAreOffered() {
        assertTrue(offered(body(several)))
        assertTrue(offered(body("    <selection>let a = 1\n    return a</selection>")))
    }
}
