package io.github.hhenson.hgl.highlighting

import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.impl.source.tree.LeafPsiElement
import com.intellij.psi.util.PsiTreeUtil
import io.github.hhenson.hgl.psi.HglTypes

/**
 * The source rejections an `expect-error` annotation may name (TST-12): category to codes. Read from
 * `diagnostic-catalogue.tsv`, which tools/refresh_test_data.py extracts from the pinned hgl_spec
 * diagnostic catalog, so the lists move with the pin and not by hand.
 */
object HglDiagnosticCatalogue {
    /** The category that may also name an accepted code of the module (TST-12, ERR-16), which a file cannot check. */
    const val CONSTRAINT = "constraint"

    val codesByCategory: Map<String, Set<String>> by lazy {
        val text = HglDiagnosticCatalogue::class.java.getResourceAsStream(RESOURCE)?.use { it.reader().readText() }
            ?: error("Missing $RESOURCE")
        val rows = text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t') }
        val result = LinkedHashMap<String, MutableSet<String>>()
        for ((category, code) in rows.map { it[0] to it[1] }) result.getOrPut(category) { LinkedHashSet() }.add(code)
        result
    }

    val categories: Set<String> get() = codesByCategory.keys

    private const val RESOURCE = "/io/github/hhenson/hgl/diagnostic-catalogue.tsv"
}

/** The parts of a lexed `# expect-error(category, "code")` token, as ranges within its text. */
internal class ExpectErrorParts(val keyword: TextRange, val category: TextRange, val code: TextRange) {
    fun categoryIn(text: String): String = category.substring(text)

    /** The code between its quotes. An escape is kept as written, as no catalogued code has one. */
    fun codeIn(text: String): String = code.substring(text).removePrefix("\"").removeSuffix("\"")

    companion object {
        private val SHAPE = Regex("""#[ \t]*(expect-error)\([ \t]*([A-Za-z_][A-Za-z0-9_\-]*)[ \t]*,[ \t]*("(?:[^"\\\r\n]|\\[^\r\n])*")[ \t]*\)[ \t]*""")

        fun of(text: String): ExpectErrorParts? {
            val match = SHAPE.matchEntire(text) ?: return null
            fun range(group: Int) = match.groups[group]!!.range.let { TextRange(it.first, it.last + 1) }
            return ExpectErrorParts(range(1), range(2), range(3))
        }
    }
}

/** Colours the parts of an expected error annotation and warns about one that cannot be expected (TST-12). */
internal object HglExpectErrorAnnotator {
    private val BEGINS_ANNOTATION = Regex("""^#[ \t]*expect-error""")

    fun annotate(leaf: LeafPsiElement, holder: AnnotationHolder) {
        when (leaf.elementType) {
            HglTypes.EXPECT_ERROR -> annotateAnnotation(leaf, holder)
            // A line comment that begins `expect-error` without the form is invalid metadata (TST-14).
            HglTypes.LINE_COMMENT -> if (BEGINS_ANNOTATION.containsMatchIn(leaf.text)) {
                warn(holder, leaf.textRange, "Malformed expected error annotation: write # expect-error(category, \"code\") (TST-12)")
            }
        }
    }

    private fun annotateAnnotation(leaf: LeafPsiElement, holder: AnnotationHolder) {
        val text = leaf.text
        val parts = ExpectErrorParts.of(text) ?: return
        val start = leaf.textRange.startOffset
        fun at(range: TextRange) = range.shiftRight(start)
        colour(holder, at(parts.keyword), HglColors.EXPECT_ERROR_KEYWORD)
        colour(holder, at(parts.category), HglColors.EXPECT_ERROR_CATEGORY)
        colour(holder, at(parts.code), HglColors.EXPECT_ERROR_CODE)

        if (!aloneOnItsLine(leaf)) {
            warn(holder, leaf.textRange, "An expected error annotation stands alone on its line (TST-12)")
        }
        val category = parts.categoryIn(text)
        val codes = HglDiagnosticCatalogue.codesByCategory[category]
        if (codes == null) {
            warn(holder, at(parts.category), "Unknown diagnostic category `$category`; the catalog has ${HglDiagnosticCatalogue.categories.joinToString { "`$it`" }} (TST-12)")
            return
        }
        val code = parts.codeIn(text)
        // With `constraint`, any accepted code of the module may be named (TST-12, ERR-16): the compiler checks it.
        if (code !in codes && category != HglDiagnosticCatalogue.CONSTRAINT) {
            warn(holder, at(parts.code), "`$code` is no code of the `$category` category of the diagnostic catalog (TST-12)")
        }
    }

    /** Whether only spaces and tabs stand before the annotation on its line. */
    private fun aloneOnItsLine(leaf: PsiElement): Boolean {
        var previous = PsiTreeUtil.prevLeaf(leaf)
        while (previous != null) {
            val text = previous.text
            val lineBreak = text.lastIndexOfAny(charArrayOf('\n', '\r'))
            if (lineBreak >= 0) return text.substring(lineBreak + 1).isBlank()
            if (text.isNotBlank()) return false
            previous = PsiTreeUtil.prevLeaf(previous)
        }
        return true
    }

    private fun colour(holder: AnnotationHolder, range: TextRange, key: TextAttributesKey) {
        holder.newSilentAnnotation(HighlightSeverity.INFORMATION).range(range).textAttributes(key).create()
    }

    private fun warn(holder: AnnotationHolder, range: TextRange, message: String) {
        holder.newAnnotation(HighlightSeverity.WARNING, message).range(range).create()
    }
}
