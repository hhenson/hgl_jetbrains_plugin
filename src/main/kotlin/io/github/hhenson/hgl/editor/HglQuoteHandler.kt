package io.github.hhenson.hgl.editor

import com.intellij.codeInsight.editorActions.MultiCharQuoteHandler
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.highlighter.HighlighterIterator
import com.intellij.psi.PsiFile
import io.github.hhenson.hgl.formatting.HglFormatter
import io.github.hhenson.hgl.lexer.HglLexerAdapter
import io.github.hhenson.hgl.psi.HglTypes

private const val TEXT_BLOCK_QUOTES = "\"\"\""

/** What may directly follow a string, so that a quote typed before it opens a new one. */
private const val AFTER_A_STRING = ")]},:;.=+-*/%<>!&|?#"

/**
 * Pairs `"` and `"""` while typing (LEX-2, LEX-25). The platform steps over and
 * deletes the quotes, and applies the IDE's quote insertion setting.
 */
class HglQuoteHandler : MultiCharQuoteHandler {
    override fun isOpeningQuote(iterator: HighlighterIterator, offset: Int): Boolean =
        isInsideLiteral(iterator) && offset == iterator.start

    /** Whether [offset] is in the delimiter that closes a string. */
    override fun isClosingQuote(iterator: HighlighterIterator, offset: Int): Boolean {
        if (!isInsideLiteral(iterator)) return false
        val token = iterator.document.immutableCharSequence.subSequence(iterator.start, iterator.end)
        // The lexer reads `"""` as a text block's opening only when the block closes.
        if (token.startsWith(TEXT_BLOCK_QUOTES)) return offset >= iterator.end - TEXT_BLOCK_QUOTES.length
        return offset == iterator.end - 1 && offset > iterator.start &&
            token.last() == '"' && !isEscaped(token, token.length - 1)
    }

    override fun isInsideLiteral(iterator: HighlighterIterator): Boolean = iterator.tokenType == HglTypes.STRING_LITERAL

    /** Whether the quote typed at [offset] gets a partner. */
    override fun hasNonClosedLiteral(editor: Editor, iterator: HighlighterIterator, offset: Int): Boolean {
        val text = editor.document.immutableCharSequence
        // After a quote only a text block gets one. The platform asks here before
        // it inserts what getClosingQuote returned.
        if (offset > 0 && text[offset - 1] == '"') return opensTextBlock(text, offset + 1)
        if (isEscaped(text, offset)) return false
        val next = text.getOrNull(offset + 1) ?: return true
        return next.isWhitespace() || next in AFTER_A_STRING
    }

    override fun getClosingQuote(iterator: HighlighterIterator, offset: Int): CharSequence? =
        TEXT_BLOCK_QUOTES.takeIf { opensTextBlock(iterator.document.immutableCharSequence, offset) }

    /** Whether the quote typed before [end] is the third of a text block that nothing closes. */
    private fun opensTextBlock(text: CharSequence, end: Int): Boolean {
        val start = end - TEXT_BLOCK_QUOTES.length
        if (start < 0 || !text.subSequence(start, end).startsWith(TEXT_BLOCK_QUOTES)) return false
        // Read the source as it was before this quote. There the first two quotes are
        // an empty string of their own, and no other `"""` is waiting for a partner:
        // the lexer reads an unpaired one as an empty string against a second string.
        val lexer = HglLexerAdapter()
        lexer.start(StringBuilder(text).deleteCharAt(end - 1))
        var opens = false
        var emptyEnd = -1
        while (lexer.tokenType != null) {
            if (lexer.tokenType == HglTypes.STRING_LITERAL) {
                if (lexer.tokenStart == emptyEnd) return false
                if (lexer.tokenEnd - lexer.tokenStart == 2) {
                    emptyEnd = lexer.tokenEnd
                    if (lexer.tokenStart == start) opens = true
                }
            }
            lexer.advance()
        }
        return opens
    }

    /** LEX-25: the content and the closing quotes take lines of their own, one step in. */
    override fun insertClosingQuote(editor: Editor, offset: Int, file: PsiFile, closingQuote: CharSequence) {
        val document = editor.document
        val lineStart = document.getLineStartOffset(document.getLineNumber(offset))
        val indent = document.immutableCharSequence.subSequence(lineStart, offset)
            .takeWhile { it == ' ' || it == '\t' }.toString() + " ".repeat(HglFormatter.INDENT)
        document.insertString(offset, "\n$indent\n$indent$closingQuote")
        editor.caretModel.moveToOffset(offset + 1 + indent.length)
    }

    /** Whether an odd run of `\` precedes [offset]. */
    private fun isEscaped(text: CharSequence, offset: Int): Boolean {
        var start = offset
        while (start > 0 && text[start - 1] == '\\') start--
        return (offset - start) % 2 != 0
    }
}
