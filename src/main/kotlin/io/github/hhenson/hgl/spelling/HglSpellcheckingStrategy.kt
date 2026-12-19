package io.github.hhenson.hgl.spelling

import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.spellchecker.inspections.PlainTextSplitter
import com.intellij.spellchecker.tokenizer.SpellcheckingStrategy
import com.intellij.spellchecker.tokenizer.TokenConsumer
import com.intellij.spellchecker.tokenizer.Tokenizer
import io.github.hhenson.hgl.psi.HglImportItem
import io.github.hhenson.hgl.psi.HglNamedElement
import io.github.hhenson.hgl.psi.HglTypes

/**
 * Spell-checks what a person writes: comments (documentation comments included), string
 * literals and declared names. Keywords, `use` paths, imported names and references are skipped.
 */
class HglSpellcheckingStrategy : SpellcheckingStrategy() {
    override fun getTokenizer(element: PsiElement): Tokenizer<*> = when {
        element.node?.elementType == HglTypes.STRING_LITERAL -> StringTokenizer
        // A pragma (TST-12): its category and code are checked against the catalog, not spelled.
        element.node?.elementType == HglTypes.EXPECT_ERROR -> EMPTY_TOKENIZER
        // An import names a declaration elsewhere; it is a reference, not a declaration.
        element is HglImportItem -> EMPTY_TOKENIZER
        // The default tokenizer checks the declared name of a named element, and comments.
        element is HglNamedElement -> super.getTokenizer(element)
        isComment(element) -> super.getTokenizer(element)
        else -> EMPTY_TOKENIZER
    }

    /** The text of a string without its escapes, so `\n` and `\t` are not read as the words `n` and `t`. */
    private object StringTokenizer : Tokenizer<PsiElement>() {
        // A whole `\u{...}` (LEX-24) or one escaped character. Matching from the left keeps `\\u{` as text.
        private val escape = Regex("""\\(?:u\{[0-9A-Fa-f]{1,6}\}|.)""")

        override fun tokenize(element: PsiElement, consumer: TokenConsumer) {
            val text = element.text
            var start = 0
            for (match in escape.findAll(text)) {
                consume(element, consumer, text, start, match.range.first)
                start = match.range.last + 1
            }
            consume(element, consumer, text, start, text.length)
        }

        private fun consume(element: PsiElement, consumer: TokenConsumer, text: String, from: Int, to: Int) {
            if (to > from) consumer.consumeToken(element, text, false, 0, TextRange(from, to), PlainTextSplitter.getInstance())
        }
    }
}
