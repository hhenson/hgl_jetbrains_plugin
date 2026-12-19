package io.github.hhenson.hgl.editor

import com.intellij.lexer.DelegateLexer
import com.intellij.lexer.Lexer
import com.intellij.psi.PsiFile
import com.intellij.psi.impl.search.IndexPatternBuilder
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.TokenSet
import io.github.hhenson.hgl.lexer.HglLexerAdapter
import io.github.hhenson.hgl.psi.HglFile
import io.github.hhenson.hgl.psi.HglTokenSets
import io.github.hhenson.hgl.psi.HglTokenType
import io.github.hhenson.hgl.psi.HglTypes

/** A block or documentation comment that has no closing delimiter yet, as when one is being typed at the end of a file. */
private val UNFINISHED_COMMENT = HglTokenType("UNFINISHED_COMMENT")

/**
 * An expected error annotation (TST-12) is a pragma with no prose to find a `TODO` in. The platform
 * counts every comment token of the parser definition as a comment, so the indexing lexer reads one
 * as this type, which is none.
 */
private val EXPECTED_ERROR_PRAGMA = HglTokenType("EXPECTED_ERROR_PRAGMA")

private val INDEXED_COMMENTS = TokenSet.orSet(HglTokenSets.COMMENTS, TokenSet.create(UNFINISHED_COMMENT))

/**
 * The lexer reads a block comment with no closing delimiter as the same token as a closed one, and
 * the indexer trims the closing delimiter by token type, so an unfinished comment gets its own type.
 */
private class UnfinishedCommentLexer : DelegateLexer(HglLexerAdapter()) {
    override fun getTokenType(): IElementType? {
        val type = delegate.tokenType
        if (type == HglTypes.EXPECT_ERROR) return EXPECTED_ERROR_PRAGMA
        if (type != HglTypes.BLOCK_COMMENT && type != HglTypes.DOC_COMMENT) return type
        val text = delegate.tokenText
        return if (text.length >= 4 && text.endsWith("*/")) type else UNFINISHED_COMMENT
    }
}

/**
 * Feeds the TODO tool window and the editor's TODO highlighting from HGL comments only: a
 * `TODO` inside a string literal is a different token, so it is never found.
 */
class HglIndexPatternBuilder : IndexPatternBuilder {
    override fun getIndexingLexer(file: PsiFile): Lexer? = if (file is HglFile) UnfinishedCommentLexer() else null

    override fun getCommentTokenSet(file: PsiFile): TokenSet? = if (file is HglFile) INDEXED_COMMENTS else null

    /** One character of opener for a line comment, two for a block or documentation comment. */
    override fun getCommentStartDelta(tokenType: IElementType): Int = if (tokenType == HglTypes.LINE_COMMENT) 1 else 2

    /** Only a finished block or documentation comment has a closing delimiter to trim. */
    override fun getCommentEndDelta(tokenType: IElementType): Int =
        if (tokenType == HglTypes.BLOCK_COMMENT || tokenType == HglTypes.DOC_COMMENT) 2 else 0
}
