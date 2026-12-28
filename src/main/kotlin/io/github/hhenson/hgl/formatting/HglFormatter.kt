package io.github.hhenson.hgl.formatting

import com.intellij.lang.ASTNode
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import io.github.hhenson.hgl.formatting.HglFormatter.Edit
import io.github.hhenson.hgl.psi.HglTokenSets
import io.github.hhenson.hgl.psi.HglTypes

/**
 * Layout for Reformat Code and Enter (SDOC-5).
 *
 * Only leading indentation, trailing spaces and blank lines change. Spaces between
 * tokens on a line stay as written: they carry meaning (LEX-27). Line breaks are
 * never removed between tokens and never added inside a declaration or statement,
 * so every declaration, statement and generic application ends where it did.
 * Comments, strings and text blocks keep their content: a multi-line one moves
 * with its first line only when the shift keeps its text (LEX-25, SDOC-2).
 */
object HglFormatter {
    const val INDENT: Int = 4

    data class Edit(val start: Int, val end: Int, val text: String)

    /** Whitespace edits for the lines meeting [ranges], or for every line when [ranges] is null. */
    fun edits(file: PsiFile, ranges: List<TextRange>? = null): List<Edit> = Layout(file.node).edits(ranges)

    /** The formatted text of [file]. */
    fun format(file: PsiFile): String = apply(file.text, edits(file))

    fun apply(text: String, edits: List<Edit>): String {
        val out = StringBuilder(text)
        for (edit in edits.sortedByDescending { it.start }) out.replace(edit.start, edit.end, edit.text)
        return out.toString()
    }

    /**
     * The indent of the line holding [offset] as Enter leaves it: an empty line takes its
     * block's indent, one more step after a token that cannot end the line. Null inside a
     * comment or text block, whose text the indent would change.
     */
    fun lineIndent(file: PsiFile, offset: Int): String? = Layout(file.node).indentAt(offset)
}

private enum class LineKind { CODE, BLANK, INTERIOR }

private class Line(val index: Int, val start: Int, val end: Int, val next: Int) {
    var kind = LineKind.BLANK
    /** Union-find link: a moving multi-line token's lines are formatted together with its first line. */
    var group = index
    /** End of the leading spaces and tabs (CODE and BLANK lines). */
    var indentEnd = start
    /** Index of the line's first token (CODE lines). */
    var first = -1
    var oldCols = 0
    var newCols = 0
    /** The indent an empty line would take here. */
    var enterCols = 0
    /** Columns a multi-line token's interior line moves by. */
    var shift = 0
    var insertBlank = false
    var delete = false
    /** A blank line left exactly as written. */
    var keep = false
}

private class Open(val kind: IElementType, val cols: Int, val offset: Int)

private class Layout(root: ASTNode) {
    private val text: CharSequence = root.chars
    private val leaves = ArrayList<ASTNode>()
    private val starts: IntArray
    private val lines = ArrayList<Line>()
    private val matchedGt = HashSet<ASTNode>()
    private val significantStart = HashMap<ASTNode, Int>()
    private val lineBreak: String

    init {
        collect(root)
        starts = IntArray(leaves.size) { leaves[it].startOffset }
        lineBreak = firstLineBreak()
        splitLines()
        classify()
        separateDefinitions(root)
        collapseBlankRuns()
        indent()
    }

    fun edits(ranges: List<TextRange>?): List<Edit> {
        val edits = ArrayList<Edit>()
        // A text block's value and a comment's text depend on all of its lines moving by the
        // same columns, so a selection touching any of them formats the token and its first line whole.
        val selected = HashSet<Int>()
        for (line in lines) {
            if (ranges == null || ranges.any { touches(it, line) }) selected += root(line)
        }
        for (line in lines) {
            if (root(line) !in selected) continue
            if (line.delete) {
                edits += Edit(line.start, line.next, "")
                continue
            }
            when (line.kind) {
                LineKind.BLANK -> if (line.indentEnd > line.start && !line.keep) {
                    edits += Edit(line.start, line.indentEnd, "")
                }
                LineKind.CODE -> {
                    var blank = if (line.insertBlank) lineBreak else ""
                    if (blank.startsWith('\n') && afterLoneCr(line)) {
                        // After a lone CR the added LF would join it into one CRLF (LEX-15): add it before the CR.
                        edits += Edit(line.start - 1, line.start - 1, blank)
                        blank = ""
                    }
                    val wanted = blank + " ".repeat(line.newCols)
                    if (!text.subSequence(line.start, line.indentEnd).contentEquals(wanted)) {
                        edits += Edit(line.start, line.indentEnd, wanted)
                    }
                }
                LineKind.INTERIOR -> when {
                    line.shift > 0 -> edits += Edit(line.start, line.start, " ".repeat(line.shift))
                    line.shift < 0 -> edits += Edit(line.start, line.start - line.shift, "")
                }
            }
            trailingSpace(line)?.let { edits += Edit(it, line.end, "") }
        }
        return edits
    }

    /**
     * A nonempty range meets the lines it overlaps, each line spanning its text and its line
     * break, the range's end exclusive: a selection of only a line break reaches that line, and
     * a selection of whole lines ending at the next line's start does not reach that line. An
     * empty range (the caret) meets its own line.
     */
    private fun touches(range: TextRange, line: Line): Boolean {
        if (range.isEmpty) return range.startOffset in line.start..line.end
        return range.startOffset < maxOf(line.next, line.start + 1) && line.start < range.endOffset
    }

    private fun afterLoneCr(line: Line): Boolean =
        line.start > 0 && text[line.start - 1] == '\r'

    private fun root(line: Line): Int {
        var at = line.index
        while (lines[at].group != at) at = lines[at].group
        return at
    }

    private fun join(a: Line, b: Line) {
        val ra = root(a)
        val rb = root(b)
        if (ra != rb) lines[maxOf(ra, rb)].group = minOf(ra, rb)
    }

    fun indentAt(offset: Int): String? {
        val line = lines.lastOrNull { it.start <= offset } ?: return ""
        return when (line.kind) {
            LineKind.CODE -> " ".repeat(line.newCols)
            LineKind.BLANK -> " ".repeat(line.enterCols)
            LineKind.INTERIOR -> null
        }
    }

    // ---- structure ---------------------------------------------------------

    private fun collect(node: ASTNode) {
        var child = node.firstChildNode
        if (child == null) {
            if (node.textLength > 0) leaves += node
            return
        }
        while (child != null) {
            collect(child)
            child = child.treeNext
        }
    }

    private fun firstLineBreak(): String {
        for (i in text.indices) {
            when (text[i]) {
                '\n' -> return "\n"
                '\r' -> return if (i + 1 < text.length && text[i + 1] == '\n') "\r\n" else "\r"
            }
        }
        return "\n"
    }

    private fun splitLines() {
        // LEX-16: a leading byte order mark is no indentation and is kept; the first line begins after it.
        var start = if (text.isNotEmpty() && text[0] == BYTE_ORDER_MARK) 1 else 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\n' || c == '\r') {
                val next = if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i + 2 else i + 1
                lines += Line(lines.size, start, i, next)
                start = next
                i = next
            } else {
                i++
            }
        }
        // After a final line break, the empty last line is where Enter at the end of the file lands.
        if (start < text.length || lines.isNotEmpty()) lines += Line(lines.size, start, text.length, text.length)
    }

    /** Index of the leaf holding [offset], or -1 past the end. */
    private fun leafAt(offset: Int): Int {
        var lo = 0
        var hi = starts.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (starts[mid] <= offset) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (found < 0 || offset >= leaves[found].let { it.startOffset + it.textLength }) return -1
        return found
    }

    private fun lineOf(offset: Int): Line {
        var lo = 0
        var hi = lines.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (lines[mid].start <= offset) lo = mid else hi = mid - 1
        }
        return lines[lo]
    }

    private fun classify() {
        for (line in lines) {
            val at = leafAt(line.start)
            if (at < 0) continue
            if (starts[at] < line.start) {
                line.kind = LineKind.INTERIOR
                line.first = at
                line.oldCols = columns(line.start, leadingEnd(line.start, line.end))
                continue
            }
            var first = at
            if (isIndentSpace(leaves[at])) {
                line.indentEnd = end(at)
                first = at + 1
            }
            line.oldCols = columns(line.start, line.indentEnd)
            if (first >= leaves.size || leaves[first].elementType == HglTypes.NEWLINE) continue
            line.kind = LineKind.CODE
            line.first = first
        }
    }

    // ---- blank lines -------------------------------------------------------

    /** SDOC-5: one blank line between top-level definitions; imports stay together. */
    private fun separateDefinitions(root: ASTNode) {
        var previous: ASTNode? = null
        var child = root.firstChildNode
        while (child != null) {
            val type = child.elementType
            when {
                type == TokenType.ERROR_ELEMENT -> previous = null
                child.firstChildNode != null -> {
                    val before = previous
                    if (before != null && isDefinition(before) && isDefinition(child) &&
                        !(before.elementType == HglTypes.USE_DECL && type == HglTypes.USE_DECL) &&
                        !(before.elementType in APPLICATION_STATEMENTS && type in APPLICATION_STATEMENTS)
                    ) {
                        groupStartWithoutBlank(before, child)?.let { lineOf(it).insertBlank = true }
                    }
                    previous = child
                }
            }
            child = child.treeNext
        }
    }

    private fun isDefinition(node: ASTNode): Boolean =
        node.elementType != HglTypes.MODULE_DECL && node.elementType != HglTypes.APPLICATION_DECL

    /**
     * The start of [next] with the comments on the lines directly above it, when exactly
     * one line break separates that group from [previous]'s last line.
     */
    private fun groupStartWithoutBlank(previous: ASTNode, next: ASTNode): Int? {
        var group = next.startOffset
        var breaks = 0
        var node = next.treePrev
        while (node != null && node !== previous) {
            val type = node.elementType
            when {
                type == TokenType.WHITE_SPACE -> if (node.chars.contains('\\')) return null
                type == HglTypes.NEWLINE -> if (++breaks > 1) return null
                type in HglTokenSets.COMMENTS -> {
                    if (breaks != 1 || node.chars.any { it == '\n' || it == '\r' }) return null
                    if (!firstOnLine(node.startOffset)) return group
                    group = node.startOffset
                    breaks = 0
                }
                else -> return null
            }
            node = node.treePrev
        }
        return if (node === previous && breaks == 1) group else null
    }

    private fun firstOnLine(offset: Int): Boolean {
        val line = lineOf(offset)
        return line.kind == LineKind.CODE && starts[line.first] == offset
    }

    /** Two or more blank lines separate as one does (LEX-5); keep one. */
    private fun collapseBlankRuns() {
        var i = 0
        while (i < lines.size) {
            if (lines[i].kind != LineKind.BLANK) {
                i++
                continue
            }
            var end = i
            while (end + 1 < lines.size && lines[end + 1].kind == LineKind.BLANK) end++
            // The run keeps one line, emptied. After a lone CR, a kept line whose break starts
            // with LF would join that CR into one CRLF (LEX-15) and drop a line break: keep a
            // line whose break starts with CR instead, or, with none, the first line's spaces.
            var kept = i
            if (i > 0 && lineBreakOf(lines[i - 1]).contentEquals("\r") && lineBreakOf(lines[i]).startsWith('\n')) {
                val other = (i..end).firstOrNull { lineBreakOf(lines[it]).startsWith('\r') }
                if (other != null) kept = other else lines[i].keep = true
            }
            // A run is formatted whole, so a selection never deletes part of it.
            for (k in i..end) {
                join(lines[k], lines[i])
                if (k != kept) lines[k].delete = true
            }
            i = end + 1
        }
    }

    private fun lineBreakOf(line: Line): CharSequence = text.subSequence(line.end, line.next)

    // ---- indentation -------------------------------------------------------

    private fun indent() {
        val stack = ArrayList<Open>()
        var cursor = 0
        var previous: Line? = null
        val shifts = HashMap<Int, Int>()
        for (line in lines) {
            while (cursor < leaves.size && starts[cursor] < line.start) {
                track(cursor, stack)
                cursor++
            }
            when (line.kind) {
                LineKind.INTERIOR -> {
                    val shift = shifts.getOrPut(line.first) { tokenShift(line.first) }
                    if (shift != 0) join(line, lineOf(starts[line.first]))
                    if (shift != 0 && hasContent(line, line.first)) line.shift = shift
                    line.newCols = line.oldCols + line.shift
                }
                LineKind.BLANK -> line.enterCols = enterIndent(line, stack)
                LineKind.CODE -> {
                    val (computed, free) = codeIndent(line, stack, previous)
                    line.newCols = computed
                    // A continuation aligned under a token of the line above (a table of
                    // expected values, a trailing comment) moves with that line instead.
                    if (free && previous != null && line.oldCols > computed && alignedWith(line, previous)) {
                        line.newCols = maxOf(computed, line.oldCols + previous.newCols - previous.oldCols)
                    }
                }
            }
            if (line.kind != LineKind.BLANK) previous = line
        }
    }

    private fun track(index: Int, stack: ArrayList<Open>) {
        val leaf = leaves[index]
        when (val type = leaf.elementType) {
            HglTypes.LBRACE, HglTypes.LPAREN, HglTypes.LBRACKET -> stack += Open(type, lineOf(starts[index]).newCols, starts[index])
            HglTypes.LT -> {
                val gt = closingGt(leaf) ?: return
                matchedGt += gt
                stack += Open(type, lineOf(starts[index]).newCols, starts[index])
            }
            HglTypes.RBRACE -> close(stack, HglTypes.LBRACE)
            HglTypes.RPAREN -> close(stack, HglTypes.LPAREN)
            HglTypes.RBRACKET -> close(stack, HglTypes.LBRACKET)
            HglTypes.GT -> if (leaf in matchedGt) close(stack, HglTypes.LT)
        }
    }

    private fun close(stack: ArrayList<Open>, kind: IElementType) {
        val at = stack.indexOfLast { it.kind == kind }
        if (at >= 0) while (stack.size > at) stack.removeAt(stack.size - 1)
    }

    /** A `<` opens a list when its own node closes it: generic parameters or arguments, not a comparison. */
    private fun closingGt(lt: ASTNode): ASTNode? {
        var sibling = lt.treeNext
        while (sibling != null) {
            if (sibling.elementType == HglTypes.GT) return sibling
            if (sibling.elementType == HglTypes.LT) return null
            sibling = sibling.treeNext
        }
        return null
    }

    private fun closerKind(leaf: ASTNode): IElementType? = when (leaf.elementType) {
        HglTypes.RBRACE -> HglTypes.LBRACE
        HglTypes.RPAREN -> HglTypes.LPAREN
        HglTypes.RBRACKET -> HglTypes.LBRACKET
        HglTypes.GT -> if (leaf in matchedGt) HglTypes.LT else null
        else -> null
    }

    /** The computed indent of a line with a token, and whether its written indent may stay deeper. */
    private fun codeIndent(line: Line, stack: List<Open>, previous: Line?): Pair<Int, Boolean> {
        val token = leaves[line.first]
        val closes = closerKind(token)
        if (closes != null) {
            stack.lastOrNull { it.kind == closes }?.let { return it.cols to false }
        }
        val top = stack.lastOrNull()
        val base = if (top == null) 0 else top.cols + HglFormatter.INDENT
        val grouped = top != null && top.kind != HglTypes.LBRACE
        val afterBackslash = afterBackslash(line)
        var continued = afterBackslash || (!grouped && continuesStatement(line.first, top))
        if (continued && !afterBackslash && opensOwnLine(line.first)) continued = false
        val computed = base + if (continued && !grouped) HglFormatter.INDENT else 0
        val free = grouped || continued || alignedComment(line, previous)
        return computed to free
    }

    private fun enterIndent(line: Line, stack: List<Open>): Int {
        val top = stack.lastOrNull()
        val base = if (top == null) 0 else top.cols + HglFormatter.INDENT
        if (top != null && top.kind != HglTypes.LBRACE) return base
        val before = previousSignificant(leafBefore(line.start))
        val continued = afterBackslash(line) || (before >= 0 && cannotEndLine(before))
        // As in [codeIndent], a line of a switch arm that began above takes one step, continued or not.
        return base + if (continued || (before >= 0 && inSwitchArm(before, top))) HglFormatter.INDENT else 0
    }

    /** True when [index] lies in a `case` or `default` arm of the innermost block. */
    private fun inSwitchArm(index: Int, top: Open?): Boolean {
        val limit = top?.offset ?: -1
        var node: ASTNode? = leaves[index].treeParent
        while (node != null && node.startOffset > limit) {
            if (node.elementType == HglTypes.SWITCH_CASE || node.elementType == HglTypes.SWITCH_DEFAULT) return true
            node = node.treeParent
        }
        return false
    }

    /**
     * True when a node inside the innermost block began before [index] on an earlier
     * line: the parser read the line break before it as a continuation (LEX-5).
     */
    private fun continuesStatement(index: Int, top: Open?): Boolean {
        val limit = top?.offset ?: -1
        val offset = starts[index]
        var node = leaves[index].treeParent
        while (node != null && node.treeParent != null) {
            if (node.startOffset <= limit) return false
            val start = significantStart(node)
            if (start in (limit + 1) until offset) return true
            node = node.treeParent
        }
        return false
    }

    private fun significantStart(node: ASTNode): Int = significantStart.getOrPut(node) {
        val end = node.startOffset + node.textLength
        var i = leafAt(node.startOffset).coerceAtLeast(0)
        while (i < leaves.size && starts[i] < end && isTrivia(leaves[i])) i++
        if (i < leaves.size && starts[i] < end) starts[i] else end
    }

    /** `else`, and a body's brace after its header (LEX-5), take the header's indent. */
    private fun opensOwnLine(index: Int): Boolean = when (leaves[index].elementType) {
        HglTypes.ELSE_KW -> true
        HglTypes.LBRACE -> {
            val before = previousSignificant(index - 1)
            before < 0 || !cannotEndLine(before)
        }
        else -> false
    }

    private fun cannotEndLine(index: Int): Boolean {
        val leaf = leaves[index]
        val type = leaf.elementType
        if (type == HglTypes.GT) return leaf !in matchedGt
        if (type == HglTypes.LT) return true
        // Only a cast continues after `as`. A use alias and a member name keep their own layout.
        if (type == HglTypes.AS_KW) return leaf.treeParent?.elementType == HglTypes.TYPE_TEST_EXPR
        if (type == HglTypes.IS_KW) return leaf.treeParent?.elementType != HglTypes.MEMBER_NAME
        if (type == HglTypes.IDENTIFIER || type in HglTokenSets.COMMENTS || type == HglTypes.STRING_LITERAL) return false
        return leaf.text in CONTINUING
    }

    private fun alignedComment(line: Line, previous: Line?): Boolean {
        if (leaves[line.first].elementType != HglTypes.LINE_COMMENT || previous == null) return false
        if (previous.kind != LineKind.CODE || previous.next != line.start) return false
        val last = lastOnLine(previous)
        return last > previous.first && leaves[last].elementType in HglTokenSets.COMMENTS
    }

    /** The line's first token, or the one after a leading operator, starts in a column where a token of [previous] starts. */
    private fun alignedWith(line: Line, previous: Line): Boolean {
        // A tab after the indent moves the tokens after it by other than the line's shift: the
        // column would not hold on a second pass (SDOC-5).
        val previousText = text.subSequence(if (previous.kind == LineKind.CODE) previous.indentEnd else previous.start, previous.end)
        if ('\t' in previousText || '\t' in text.subSequence(line.indentEnd, line.end)) return false
        val above = HashSet<Int>()
        var i = leafAt(previous.start).coerceAtLeast(0)
        while (i < leaves.size && starts[i] < previous.end) {
            val type = leaves[i].elementType
            if (starts[i] >= previous.start && type != TokenType.WHITE_SPACE && type != HglTypes.NEWLINE) {
                above += columns(previous.start, starts[i])
            }
            i++
        }
        if (line.oldCols in above) return true
        var second = line.first + 1
        while (second < leaves.size && leaves[second].elementType == TokenType.WHITE_SPACE) second++
        return second < leaves.size && starts[second] < line.end && leaves[second].elementType != HglTypes.NEWLINE &&
            columns(line.start, starts[second]) in above
    }

    private fun afterBackslash(line: Line): Boolean {
        val before = leafBefore(line.start)
        return before >= 0 && leaves[before].elementType == TokenType.WHITE_SPACE && leaves[before].chars.contains('\\')
    }

    private fun leafBefore(offset: Int): Int {
        val at = leafAt(offset)
        return if (at < 0) leaves.size - 1 else at - 1
    }

    private fun previousSignificant(from: Int): Int {
        var i = from
        while (i >= 0 && (isTrivia(leaves[i]))) i--
        return i
    }

    private fun lastOnLine(line: Line): Int {
        var i = leafAt(line.end - 1)
        if (i < 0) i = leaves.size - 1
        while (i > line.first && leaves[i].elementType == TokenType.WHITE_SPACE) i--
        return i
    }

    // ---- multi-line tokens -------------------------------------------------

    /**
     * Columns the interior lines of the token at [index] move with its first line, or 0
     * when moving them would change its text: a text block's value keeps the closing
     * delimiter's indent removed from each line (LEX-25), and a comment's text keeps
     * its common indent removed (SDOC-2).
     */
    private fun tokenShift(index: Int): Int {
        val leaf = leaves[index]
        val tokenStart = starts[index]
        val head = lineOf(tokenStart)
        val shift = head.newCols - head.oldCols
        if (shift == 0) return 0
        val type = leaf.elementType
        val block = type == HglTypes.STRING_LITERAL && leaf.chars.startsWith("\"\"\"")
        if (!block && type != HglTypes.BLOCK_COMMENT && type != HglTypes.DOC_COMMENT) return 0
        val end = tokenStart + leaf.textLength
        val interior = lines.filter { it.start > tokenStart && it.start < end }
        if (interior.isEmpty()) return 0
        if (block) {
            val closing = interior.last()
            val closingText = text.subSequence(closing.start, end)
            if (!CLOSING.matches(closingText)) return 0
        }
        if (shift < 0) {
            val removed = " ".repeat(-shift)
            if (interior.any { hasContent(it, index) && !text.subSequence(it.start, it.end).startsWith(removed) }) return 0
        }
        return shift
    }

    private fun hasContent(line: Line, index: Int): Boolean {
        val end = minOf(line.end, starts[index] + leaves[index].textLength)
        return (line.start until end).any { text[it] != ' ' && text[it] != '\t' }
    }

    // ---- helpers -----------------------------------------------------------

    private fun trailingSpace(line: Line): Int? {
        if (line.kind == LineKind.BLANK || line.end <= line.start) return null
        val at = leafAt(line.end - 1)
        if (at < 0 || !isIndentSpace(leaves[at])) return null
        val start = starts[at]
        if (end(at) != line.end || start < line.indentEnd || start <= line.start) return null
        if (line.kind == LineKind.INTERIOR && start < line.start) return null
        return start
    }

    private fun isIndentSpace(leaf: ASTNode): Boolean =
        leaf.elementType == TokenType.WHITE_SPACE && leaf.chars.none { it == '\\' || it == '\n' || it == '\r' || it == BYTE_ORDER_MARK }

    private fun isTrivia(leaf: ASTNode): Boolean {
        val type = leaf.elementType
        return type == TokenType.WHITE_SPACE || type == HglTypes.NEWLINE || type in HglTokenSets.COMMENTS
    }

    private fun end(index: Int): Int = starts[index] + leaves[index].textLength

    private fun leadingEnd(from: Int, to: Int): Int {
        var i = from
        while (i < to && (text[i] == ' ' || text[i] == '\t')) i++
        return i
    }

    private fun columns(from: Int, to: Int): Int {
        var cols = 0
        for (i in from until to) cols = if (text[i] == '\t') (cols / HglFormatter.INDENT + 1) * HglFormatter.INDENT else cols + 1
        return cols
    }

    companion object {
        private const val BYTE_ORDER_MARK = '\uFEFF'
        private val CLOSING = Regex("[ \\t]*\"\"\"")

        /** An application's statements between and after its declarations: they are not definitions (SVC-11, UNIT-14). */
        private val APPLICATION_STATEMENTS =
            setOf(HglTypes.BIND_STATEMENT, HglTypes.INJECT_DECL, HglTypes.STORE_CALL, HglTypes.RUN_STATEMENT)

        /** Tokens after which a line cannot end its declaration or statement. */
        private val CONTINUING = setOf(
            "=", "=>", "->", "+", "-", "*", "/", "//", "%", "**", "&&", "||", "==", "!=", "<=", ">=", "<=>",
            "&", "|", "^", ":", "::", ".", ",", "?", "+=", "-=", "*=", "/=", "//=", "%=", "!",
        )
    }
}
