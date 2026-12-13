package io.github.hhenson.hgl.editor

import com.intellij.lang.surroundWith.SurroundDescriptor
import com.intellij.lang.surroundWith.Surrounder
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.tree.TokenSet
import io.github.hhenson.hgl.formatting.HglFormatter
import io.github.hhenson.hgl.psi.HglBlock
import io.github.hhenson.hgl.psi.HglTokenSets
import io.github.hhenson.hgl.psi.HglTypes

/**
 * Surround With for statements. A selection offers the surrounders when it is one or more
 * complete statements, with their comments, of a single body. A selection that cuts a
 * statement, reaches into a declaration or spans two bodies offers nothing.
 */
class HglSurroundDescriptor : SurroundDescriptor {
    override fun getElementsToSurround(file: PsiFile, startOffset: Int, endOffset: Int): Array<PsiElement> {
        val text = file.viewProvider.contents
        var start = startOffset
        var end = minOf(endOffset, text.length)
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
        if (start >= end) return PsiElement.EMPTY_ARRAY
        val first = bodyItemAt(file, start) ?: return PsiElement.EMPTY_ARRAY
        val last = bodyItemAt(file, end - 1) ?: return PsiElement.EMPTY_ARRAY
        if (first.parent !== last.parent) return PsiElement.EMPTY_ARRAY
        if (first.textRange.startOffset != start || last.textRange.endOffset != end) return PsiElement.EMPTY_ARRAY
        val items = generateSequence(first) { if (it === last) null else it.nextSibling }.toList()
        if (items.last() !== last) return PsiElement.EMPTY_ARRAY
        val kept = ArrayList<PsiElement>()
        var statements = 0
        for (item in items) {
            val type = item.node.elementType
            when {
                item is PsiWhiteSpace || type == HglTypes.NEWLINE -> continue
                type in HglTokenSets.COMMENTS -> kept.add(item)
                type in STATEMENTS -> {
                    statements++
                    kept.add(item)
                }
                else -> return PsiElement.EMPTY_ARRAY
            }
        }
        return if (statements == 0) PsiElement.EMPTY_ARRAY else kept.toTypedArray()
    }

    override fun getSurrounders(): Array<Surrounder> = arrayOf(
        HglIfSurrounder(), HglIfElseSurrounder(), HglForSurrounder(), HglWhileSurrounder(),
    )

    override fun isExclusive(): Boolean = false

    /** The child of a body that holds the offset. */
    private fun bodyItemAt(file: PsiFile, offset: Int): PsiElement? {
        var element: PsiElement = file.findElementAt(offset) ?: return null
        // A brace belongs to the construct that owns its block, not to the block's own items.
        if (element.node.elementType == HglTypes.LBRACE || element.node.elementType == HglTypes.RBRACE) {
            element = element.parent ?: return null
        }
        while (element.parent !is HglBlock) {
            element = element.parent ?: return null
            if (element is PsiFile) return null
        }
        return element
    }

    private companion object {
        val STATEMENTS: TokenSet = TokenSet.create(
            HglTypes.LOCAL_DECL, HglTypes.STATE_DECL, HglTypes.CACHE_DECL, HglTypes.INJECT_DECL,
            HglTypes.LIFECYCLE_STMT, HglTypes.WHEN_STMT, HglTypes.FOR_STMT, HglTypes.WHILE_STMT,
            HglTypes.YIELD_STMT, HglTypes.SWITCH_STMT, HglTypes.RETURN_STMT, HglTypes.ASSERT_STMT,
            HglTypes.EXPRESSION_STMT,
        )
    }
}

/**
 * Wraps the selected statements in a statement form. The new text goes in as written, the
 * formatter indents it, and the placeholder on the header is selected for typing over.
 */
abstract class HglStatementSurrounder(
    private val description: String,
    /** The header up to its opening brace, as `if condition {`. */
    private val header: String,
    /** The part of [header] the caret selects. */
    private val placeholder: String,
    /** Text after the body's closing line, up to the construct's closing brace. */
    private val footer: String,
) : Surrounder {
    override fun getTemplateDescription(): String = description

    override fun isApplicable(elements: Array<out PsiElement>): Boolean = elements.isNotEmpty()

    override fun surroundElements(project: Project, editor: Editor, elements: Array<out PsiElement>): TextRange? {
        val document = editor.document
        val manager = PsiDocumentManager.getInstance(project)
        manager.commitDocument(document)
        val start = elements.first().textRange.startOffset
        val file = elements.first().containingFile
        val end = withTrailingComments(file, elements.last().textRange.endOffset)
        val chars = document.charsSequence
        val body = chars.subSequence(start, end).toString()

        val lineStart = document.getLineStartOffset(document.getLineNumber(start))
        val breakBefore = chars.subSequence(lineStart, start).isNotBlank()
        var from = start
        if (breakBefore) while (chars[from - 1] == ' ' || chars[from - 1] == '\t') from--
        val breakAfter = trailingCode(chars, document.getLineEndOffset(document.getLineNumber(end)), end)

        var to = end
        if (breakAfter) while (chars[to] == ' ' || chars[to] == '\t') to++

        val before = if (breakBefore) "\n" else ""
        val text = before + header + "\n" + body + "\n" + footer + (if (breakAfter) "\n" else "")
        val marker = from + before.length + header.indexOf(placeholder)
        document.replaceString(from, to, text)
        val range = document.createRangeMarker(marker, marker + placeholder.length)
        val formatted = document.createRangeMarker(from, minOf(from + text.length + (if (breakAfter) 1 else 0), document.textLength))
        manager.commitDocument(document)
        val edits = HglFormatter.edits(manager.getPsiFile(document) ?: file, listOf(TextRange(formatted.startOffset, formatted.endOffset)))
        for (edit in edits.sortedByDescending { it.start }) document.replaceString(edit.start, edit.end, edit.text)
        manager.commitDocument(document)
        formatted.dispose()
        val result = TextRange(range.startOffset, range.endOffset)
        range.dispose()
        return result
    }

    /**
     * The end of the comments that share the statement's last line. They move into the body with
     * the statement; a comment on a later line stays where it is.
     */
    private fun withTrailingComments(file: PsiFile, end: Int): Int {
        val chars = file.viewProvider.contents
        var offset = end
        while (true) {
            var next = offset
            while (next < chars.length && (chars[next] == ' ' || chars[next] == '\t')) next++
            if (next >= chars.length || chars[next] == '\n' || chars[next] == '\r') return offset
            val leaf = file.findElementAt(next) ?: return offset
            if (leaf.node.elementType !in HglTokenSets.COMMENTS) return offset
            offset = leaf.textRange.endOffset
        }
    }

    /** Whether code follows [end] on its line. Same-line comments are already inside the selection. */
    private fun trailingCode(chars: CharSequence, lineEnd: Int, end: Int): Boolean {
        var offset = end
        while (offset < lineEnd && (chars[offset] == ' ' || chars[offset] == '\t')) offset++
        return offset < lineEnd
    }
}

class HglIfSurrounder : HglStatementSurrounder("if", "if condition {", "condition", "}")

class HglIfElseSurrounder : HglStatementSurrounder("if / else", "if condition {", "condition", "} else {\n}")

class HglForSurrounder : HglStatementSurrounder("for", "for item in items {", "item in items", "}")

class HglWhileSurrounder : HglStatementSurrounder("while", "while condition {", "condition", "}")
