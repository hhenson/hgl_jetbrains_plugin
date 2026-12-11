package io.github.hhenson.hgl.editor

import com.intellij.lexer.Lexer
import com.intellij.psi.PsiFile
import com.intellij.psi.impl.search.IndexPatternBuilder
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.TokenSet
import io.github.hhenson.hgl.lexer.HglLexerAdapter
import io.github.hhenson.hgl.psi.HglFile
import io.github.hhenson.hgl.psi.HglTokenSets
import io.github.hhenson.hgl.psi.HglTypes

/**
 * Feeds the TODO tool window and the editor's TODO highlighting from HGL comments only: a
 * `TODO` inside a string literal is a different token, so it is never found.
 */
class HglIndexPatternBuilder : IndexPatternBuilder {
    override fun getIndexingLexer(file: PsiFile): Lexer? = if (file is HglFile) HglLexerAdapter() else null

    override fun getCommentTokenSet(file: PsiFile): TokenSet? = if (file is HglFile) HglTokenSets.COMMENTS else null

    /** One character of opener for a line comment, two for a block or documentation comment. */
    override fun getCommentStartDelta(tokenType: IElementType): Int = if (tokenType == HglTypes.LINE_COMMENT) 1 else 2

    override fun getCommentEndDelta(tokenType: IElementType): Int = if (tokenType == HglTypes.LINE_COMMENT) 0 else 2
}
