package io.github.hhenson.hgl.debug

import java.util.Arrays

/**
 * How the launching compiler writes HGL names into C++. The spelling alone cannot tell the two
 * apart: `price_hgl` is a written name before 2026.12.3 and a suffixed `price` from then on.
 */
internal enum class HglNaming {
    /** Before 2026.12.3: a native name is the HGL name. */
    WRITTEN,

    /**
     * From 2026.12.3: `price` is `price_hgl`, and a name that starts or ends with `_`, or
     * contains `__`, has each `_` written as `_1` before `_1hgl`.
     */
    SUFFIXED;

    fun hglName(native: String): String {
        if (this == WRITTEN) return native
        val written = if (native.endsWith("_1hgl")) native.removeSuffix("_1hgl").replace("_1", "_")
            else native.removeSuffix("_hgl")
        return written.ifEmpty { native }
    }

    fun nativeName(written: String): String = when {
        this == WRITTEN -> written
        written.startsWith('_') || written.endsWith('_') || "__" in written -> written.replace("_", "_1") + "_1hgl"
        else -> written + "_hgl"
    }

    /** C++ from the debugger (a type, a value, a frame title, a path) with HGL names. Literals are kept. */
    fun shown(cpp: String): String = if (this == WRITTEN) cpp else HglExpression.TOKEN.replace(cpp) {
        if (HglExpression.isIdentifier(it.value)) hglName(it.value) else it.value
    }

    /** Like [shown], but only inside names qualified by the generated `hgl` namespace. */
    fun shownQualified(cpp: String): String = if (this == WRITTEN) cpp else QUALIFIED.replace(cpp) {
        if (it.value.startsWith("hgl::")) shown(it.value) else it.value
    }

    /** An adapter error with HGL names. Its copy of the native expression and caret marks are left out. */
    fun shownMessage(message: String): String = if (this == WRITTEN) message else
        message.lineSequence().filterNot(SOURCE_ECHO::containsMatchIn)
            .joinToString("\n") { line -> IDENTIFIER.replace(line) { hglName(it.value) } }
            .trim()

    companion object {
        private val QUALIFIED = Regex(""""(?:\\.|[^"\\])*"|\bhgl::[A-Za-z0-9_:]+""")
        private val SOURCE_ECHO = Regex("""^\s*\d*\s*\|""")
        private val IDENTIFIER = Regex("[A-Za-z_][A-Za-z0-9_]*")

        /** Reads `hgl --version` output. Unrecognized output keeps native names. */
        fun fromVersion(output: String): HglNaming {
            val release = Regex("""^hgl (\d{1,9})\.(\d{1,9})\.(\d{1,9})""").find(output)
                ?.destructured?.let { (year, month, count) -> intArrayOf(year.toInt(), month.toInt(), count.toInt()) }
                ?: return WRITTEN
            return if (Arrays.compare(release, intArrayOf(2026, 12, 3)) >= 0) SUFFIXED else WRITTEN
        }
    }
}
