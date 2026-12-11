package io.github.hhenson.hgl.editor

import com.intellij.codeInsight.editorActions.moveUpDown.LineRange
import com.intellij.codeInsight.editorActions.moveUpDown.StatementUpDownMover
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.tree.IElementType
import io.github.hhenson.hgl.psi.HglApplicationDecl
import io.github.hhenson.hgl.psi.HglBlock
import io.github.hhenson.hgl.psi.HglFile
import io.github.hhenson.hgl.psi.HglModuleDecl
import io.github.hhenson.hgl.psi.HglNativeContractBody
import io.github.hhenson.hgl.psi.HglNativeTypeBody
import io.github.hhenson.hgl.psi.HglStructBody
import io.github.hhenson.hgl.psi.HglSwitchCase
import io.github.hhenson.hgl.psi.HglSwitchDefault
import io.github.hhenson.hgl.psi.HglTestContext
import io.github.hhenson.hgl.psi.HglTokenSets
import io.github.hhenson.hgl.psi.HglTypes

/**
 * Move Statement Up/Down over whole constructs of one line-structured container: a file's
 * declarations, a block's statements, a struct's fields, a test context's or native body's
 * members and a switch arm's statements. A unit is one child construct with its documentation
 * comment and any comment on its lines; a move swaps it with the next unit or blank line of
 * the same container and is refused at the container's edge.
 */
class HglStatementMover : StatementUpDownMover() {
    override fun checkAvailable(editor: Editor, file: PsiFile, info: MoveInfo, down: Boolean): Boolean {
        if (file !is HglFile) return false
        val document = editor.document
        val selection = getLineRangeFromSelection(editor)
        val lastLine = lastLine(document)
        val top = selection.startLine
        val bottom = minOf(selection.endLine - 1, lastLine)
        info.toMove = selection
        // The platform's line mover never runs on HGL: it would split a text block or a comment.
        if (top > bottom) return info.prohibitMove()
        var first = top
        var last = bottom
        while (first <= last && gapContainer(file, document, first) != null) first++
        while (last >= first && gapContainer(file, document, last) != null) last--
        val (container, moved) = if (first > last) {
            // Only blank lines between constructs: they step over one neighbour of their container.
            val container = container(gapContainer(file, document, top)!!) ?: return info.prohibitMove()
            container to LineRange(top, bottom + 1)
        } else {
            // A blank line inside a construct (a text block, a comment, a continued expression) selects it.
            val start = if (blank(document, first)) document.getLineStartOffset(first)
            else document.getLineStartOffset(first) + leadingBlank(document, first)
            val end = if (blank(document, last)) document.getLineStartOffset(last)
            else document.getLineEndOffset(last) - trailingBlank(document, last) - 1
            selectedUnits(file, document, start, end) ?: return info.prohibitMove()
        }
        info.toMove = moved
        info.toMove2 = target(document, container, moved, down) ?: return info.prohibitMove()
        // The move stays in its container, so every line keeps its indent.
        info.indentSource = false
        info.indentTarget = false
        return true
    }

    /** The innermost container whose units cover [start, end] on lines of their own. */
    private fun selectedUnits(file: PsiFile, document: Document, start: Int, end: Int): Pair<Container, LineRange>? {
        val leafStart = file.findElementAt(start) ?: return null
        val leafEnd = file.findElementAt(end) ?: return null
        var element: PsiElement? = leafStart
        while (element != null) {
            val container = container(element)
            if (container != null && element.textRange.contains(leafEnd.textRange)) {
                val units = container.units(document)
                val from = units.firstOrNull { it.range.contains(start) }
                val to = units.firstOrNull { it.range.contains(end) }
                if (from != null && to != null && from.clean && to.clean) {
                    return container to LineRange(from.firstLine, to.lastLine + 1)
                }
            }
            if (element is PsiFile) break
            element = element.parent
        }
        return null
    }

    private fun target(document: Document, container: Container, moved: LineRange, down: Boolean): LineRange? {
        val line = if (down) moved.endLine else moved.startLine - 1
        if (line < 0 || line > lastLine(document)) return null
        if (blank(document, line)) {
            val range = TextRange(document.getLineStartOffset(line), document.getLineEndOffset(line))
            val gap = gapContainer(container.element.containingFile, document, line)
            return if (container.inner.contains(range) && gap == container.element) LineRange(line, line + 1) else null
        }
        val unit = container.units(document).firstOrNull { (if (down) it.firstLine else it.lastLine) == line }
        return if (unit != null && unit.clean) LineRange(unit.firstLine, unit.lastLine + 1) else null
    }

    /**
     * The container a blank line separates constructs in, or null for a line with text or a
     * blank line inside a construct: a text block, a comment or a continued expression.
     */
    private fun gapContainer(file: PsiFile, document: Document, line: Int): PsiElement? {
        if (!blank(document, line)) return null
        val end = document.getLineEndOffset(line)
        // The line break ends the line; a last line without one ends in spaces.
        val leaf = when {
            end < document.textLength -> file.findElementAt(end)
            end > document.getLineStartOffset(line) -> file.findElementAt(end - 1)
            else -> null
        } ?: return null
        if (leaf.node.elementType != HglTypes.NEWLINE && leaf !is PsiWhiteSpace) return null
        val container = container(leaf.parent) ?: return null
        // A blank line between a documentation comment and its declaration belongs to that unit.
        val offset = document.getLineStartOffset(line)
        return leaf.parent.takeIf { container.units(document).none { it.range.contains(offset) } }
    }

    private class Span(val range: TextRange, val firstLine: Int, val lastLine: Int, val clean: Boolean)

    private class Container(val element: PsiElement, val inner: TextRange) {
        fun units(document: Document): List<Span> {
            val spans = mutableListOf<TextRange>()
            var doc: PsiElement? = null
            for (child in generateSequence(element.firstChild) { it.nextSibling }) {
                val range = child.textRange
                if (range.isEmpty || !inner.contains(range) || gap(child)) continue
                val type = child.node.elementType
                if (type == HglTypes.DOC_COMMENT) {
                    doc?.let { spans += it.textRange }
                    doc = child
                    continue
                }
                // As in HglDocumentation, a documentation comment belongs to the construct after it.
                val pending = doc
                doc = null
                if (pending != null && type !in HglTokenSets.COMMENTS) {
                    spans += TextRange(pending.textRange.startOffset, range.endOffset)
                } else {
                    pending?.let { spans += it.textRange }
                    spans += range
                }
            }
            doc?.let { spans += it.textRange }
            // Constructs and comments that share a line move together.
            val merged = mutableListOf<TextRange>()
            for (span in spans) {
                val previous = merged.lastOrNull()
                if (previous != null &&
                    document.getLineNumber(previous.endOffset - 1) == document.getLineNumber(span.startOffset)
                ) {
                    merged[merged.size - 1] = previous.union(span)
                } else {
                    merged += span
                }
            }
            return merged.map { span ->
                val firstLine = document.getLineNumber(span.startOffset)
                val lastLine = document.getLineNumber(span.endOffset - 1)
                val before = document.getText(TextRange(document.getLineStartOffset(firstLine), span.startOffset))
                val after = document.getText(TextRange(span.endOffset, document.getLineEndOffset(lastLine)))
                Span(span, firstLine, lastLine, before.isBlank() && after.isBlank())
            }
        }

        private fun gap(child: PsiElement): Boolean =
            child is PsiWhiteSpace || child.node.elementType == HglTypes.NEWLINE
    }

    private fun container(element: PsiElement): Container? {
        val range = element.textRange
        return when (element) {
            is HglFile -> {
                val header = generateSequence(element.firstChild) { it.nextSibling }
                    .firstOrNull { it is HglModuleDecl || it is HglApplicationDecl }
                Container(element, TextRange(header?.textRange?.endOffset ?: range.startOffset, range.endOffset))
            }
            is HglBlock, is HglStructBody, is HglTestContext, is HglNativeContractBody, is HglNativeTypeBody -> {
                val open = childOf(element, HglTypes.LBRACE, first = true) ?: return null
                val close = childOf(element, HglTypes.RBRACE, first = false)
                Container(element, TextRange(open.textRange.endOffset, close?.textRange?.startOffset ?: range.endOffset))
            }
            is HglSwitchCase, is HglSwitchDefault -> {
                val colon = childOf(element, HglTypes.COLON, first = true) ?: return null
                Container(element, TextRange(colon.textRange.endOffset, range.endOffset))
            }
            else -> null
        }
    }

    private fun childOf(element: PsiElement, type: IElementType, first: Boolean): PsiElement? {
        val children = generateSequence(element.firstChild) { it.nextSibling }.filter { it.node.elementType == type }
        return if (first) children.firstOrNull() else children.lastOrNull()
    }

    private companion object {
        /** The last line that holds text; a final newline does not start a movable line. */
        fun lastLine(document: Document): Int {
            val count = document.lineCount
            if (count == 0) return -1
            val chars = document.charsSequence
            return if (chars.isNotEmpty() && chars[chars.length - 1] == '\n') count - 2 else count - 1
        }

        fun lineText(document: Document, line: Int): CharSequence =
            document.charsSequence.subSequence(document.getLineStartOffset(line), document.getLineEndOffset(line))

        fun blank(document: Document, line: Int): Boolean = lineText(document, line).isBlank()

        fun leadingBlank(document: Document, line: Int): Int = lineText(document, line).takeWhile { it.isWhitespace() }.length

        fun trailingBlank(document: Document, line: Int): Int = lineText(document, line).takeLastWhile { it.isWhitespace() }.length
    }
}
