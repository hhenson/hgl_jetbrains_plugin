package io.github.hhenson.hgl.debug

/**
 * An expression as the user typed it, with HGL names, and the native C++ to send for it.
 *
 * Every name that may be generated is first sent in its generated spelling. The adapter says which
 * ones it does not know (C++ types, runtime members, native names), and [without] puts those back.
 * So `price` and `price_hgl` stay distinct, and literals are never rewritten.
 */
internal class HglExpression private constructor(
    private val written: String,
    private val naming: HglNaming,
    private val names: List<Name>,
) {
    private enum class Place { FREE, MEMBER, QUALIFIED }

    private class Name(val range: IntRange, val native: String, val place: Place)

    val native: String = names.foldRight(written) { name, text -> text.replaceRange(name.range, name.native) }

    /** A path to a variable, the only thing the adapter evaluates for a hover. */
    val isVariablePath: Boolean get() = PATH.matches(native)

    /** Whether evaluating could change the program: a call, an assignment, or an increment. */
    val mayHaveEffects: Boolean get() =
        EFFECT.containsMatchIn(TOKEN.replace(written) { if (it.value.last() == '"' || it.value.last() == '\'') "0" else it.value })

    /** This expression with the names the adapter rejected put back, or null if it rejected none of them. */
    fun without(message: String): HglExpression? {
        val rejected = REJECTIONS.flatMap { (pattern, places) ->
            pattern.findAll(message).flatMap { match ->
                match.groupValues[1].split("::").map { it to places }
            }.toList()
        }
        val kept = names.filterNot { name -> rejected.any { (native, places) -> name.native == native && name.place in places } }
        return if (kept.size == names.size) null else HglExpression(written, naming, kept)
    }

    companion object {
        /** String, character and number literals, and identifiers; everything else is left between matches. */
        val TOKEN = Regex(
            """(?:u8|[uUL])?R"([^()\\\s"]{0,16})\((?s:.*?)\)\1"|(?:u8|[uUL])?"(?:\\.|[^"\\])*"?""" +
                """|(?:u8|[uUL])?'(?:\\[^'\n]{1,10}|\\'|[^'\\\n])'|\$?[0-9](?:'?[A-Za-z0-9_.])*|\$?[A-Za-z_][A-Za-z0-9_]*""")

        fun isIdentifier(token: String) =
            (token[0] == '_' || token[0].isLetter()) && token.last() != '"' && token.last() != '\''

        private val PATH = Regex(
            """\s*[*&]*\s*[A-Za-z_]\w*(?:\s*(?:\.|->)\s*[A-Za-z_]\w*|\s*\.?\[\s*\d+\s*])*\s*""")
        private val EFFECT = Regex(
            """\+\+|--|(?:<<|>>)=|(?<![=!<>])=(?!=)|\b(?:new|delete|throw)\b|(?:[A-Za-z_]\w*|[\])])\s*\(|[\w>]>\(""")
        private val REJECTIONS = listOf(
            Regex("""undeclared identifier '([^']+)'""") to setOf(Place.FREE, Place.QUALIFIED),
            Regex("""no member named '([^']+)' in (?:namespace|the global namespace)""") to setOf(Place.QUALIFIED),
            Regex("""no member named '([^']+)' in '""") to setOf(Place.MEMBER, Place.QUALIFIED),
            Regex(""""([^"]+)" is not a member of""") to setOf(Place.MEMBER),
            Regex("""no (?:type|template) named '([^']+)'""") to setOf(Place.FREE, Place.QUALIFIED),
        )

        /** Namespaces the compiler generates around HGL names. */
        private val GENERATED = setOf("hgl", "m_", "t_", "n_", "impl_")
        private val NATIVE_ROOTS = setOf("std", "hgraph", "hglrt")
        private val KEYWORDS = """
            alignof and and_eq auto bitand bitor bool break case catch char char8_t char16_t char32_t class compl
            const const_cast constexpr continue decltype default delete do double dynamic_cast else enum explicit
            false float for friend goto if inline int long mutable namespace new noexcept not not_eq nullptr operator
            or or_eq private protected public register reinterpret_cast return short signed sizeof static static_cast
            struct switch template this throw true try typedef typeid typename union unsigned using virtual void
            volatile wchar_t while xor xor_eq
        """.trim().split(Regex("""\s+""")).toSet()

        fun of(written: String, naming: HglNaming): HglExpression {
            val names = mutableListOf<Name>()
            // An LLDB command is not C++; send it as typed.
            if (naming != HglNaming.WRITTEN && !written.trimStart().startsWith('`')) {
                var root = ""
                for (match in TOKEN.findAll(written)) {
                    val token = match.value
                    if (!isIdentifier(token)) continue
                    var before = match.range.first - 1
                    while (before >= 0 && written[before].isWhitespace()) before--
                    var after = match.range.last + 1
                    while (after < written.length && written[after].isWhitespace()) after++
                    val follows = written.substring(0, before + 1)
                    val continues = follows.endsWith("::")
                    val scoped = written.startsWith("::", after)
                    if (!continues) root = token
                    val place = when {
                        continues || scoped -> Place.QUALIFIED
                        follows.endsWith(".") || follows.endsWith("->") -> Place.MEMBER
                        else -> Place.FREE
                    }
                    if (token in KEYWORDS) continue
                    if (place == Place.QUALIFIED && (token in GENERATED || root in NATIVE_ROOTS)) continue
                    names += Name(match.range, naming.nativeName(token), place)
                }
            }
            return HglExpression(written, naming, names)
        }
    }
}
