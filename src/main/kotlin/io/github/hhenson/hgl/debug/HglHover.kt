package io.github.hhenson.hgl.debug

import java.math.BigDecimal
import java.math.MathContext
import kotlin.math.floor
import kotlin.math.withSign

/**
 * The expression under the pointer. A hover may only read, so the adapter is never given the expression:
 * it gets variable paths, which it follows without running code, and the operators are computed here,
 * on built-in values and with HGL's meaning.
 */
internal class HglHover private constructor(private val root: Node) {
    /** The variable path the expression consists of, if that is all it is. The adapter answers it itself. */
    val path: String? get() = (root as? Node.Read)?.path

    /** The result, from the [values] read so far. Throws [Unread] for the next path, [Refused] if there is none. */
    fun value(values: Map<String, Value>): Value = root.value(values)

    class Unread(val path: String) : RuntimeException()

    class Refused(val reason: String) : RuntimeException()

    /** A built-in value, or an enumerator of a generated enum. [text] is how the hover shows it. */
    sealed class Value(val type: String, val text: String) {
        class I64(val value: Long) : Value("i64", value.toString())
        class F64(val value: Double) : Value("f64", when {
            value.isNaN() -> "nan"
            value.isInfinite() -> if (value > 0) "inf" else "-inf"
            else -> value.toString()
        })
        class Bool(val value: Boolean) : Value("bool", value.toString())
        class Str(val value: String) : Value("str", quoted(value))
        class Enum(type: String, val name: String) : Value(type, name)
    }

    private sealed class Node {
        abstract fun value(values: Map<String, Value>): Value

        class Literal(private val value: Value) : Node() {
            override fun value(values: Map<String, Value>) = value
        }

        class Read(val path: String) : Node() {
            override fun value(values: Map<String, Value>) = values[path] ?: throw Unread(path)
        }

        class Unary(private val operator: String, private val operand: Node) : Node() {
            override fun value(values: Map<String, Value>): Value {
                val value = operand.value(values)
                return when {
                    operator == "!" && value is Value.Bool -> Value.Bool(!value.value)
                    operator == "-" && value is Value.F64 -> Value.F64(-value.value)
                    operator == "-" && value is Value.I64 -> Value.I64(checked { Math.negateExact(value.value) })
                    else -> throw Refused("Hover cannot apply '$operator' to ${value.type}")
                }
            }
        }

        class Binary(private val operator: String, private val left: Node, private val right: Node) : Node() {
            override fun value(values: Map<String, Value>): Value {
                val a = left.value(values)
                if (operator == "&&" || operator == "||") {
                    // As in HGL, the right side is read only if the left does not decide.
                    if (truth(a) == (operator == "||")) return a
                    return right.value(values).also { truth(it) }
                }
                return apply(operator, a, right.value(values))
            }

            private fun truth(value: Value) = (value as? Value.Bool)?.value
                ?: throw Refused("Hover cannot apply '$operator' to ${value.type}")
        }
    }

    private class Parser(private val tokens: List<String>) {
        private var next = 0

        fun parse(): Node {
            plainPath()?.let { return it }
            val node = binary(0)
            if (next < tokens.size) unsupported(tokens[next])
            return node
        }

        /** A whole expression that is a path, possibly behind `*` or `&`, which the adapter also follows. */
        private fun plainPath(): Node? {
            val prefix = tokens.takeWhile { it == "*" || it == "&" }
            if (prefix.isEmpty()) return null
            next = prefix.size
            val path = if (isName(peek())) path() else null
            if (path != null && next == tokens.size) return Node.Read(prefix.joinToString("") + path)
            next = 0
            return null
        }

        private fun binary(level: Int): Node {
            if (level == LEVELS.size) return unary()
            var node = binary(level + 1)
            while (peek() in LEVELS[level]) node = Node.Binary(tokens[next++], node, binary(level + 1))
            return node
        }

        private fun unary(): Node = when {
            // LEX-7: 2^63 is an i64 only as the direct operand of a unary minus.
            peek() == "-" && isLeastMagnitude(tokens.getOrNull(next + 1)) -> {
                next += 2
                Node.Literal(Value.I64(Long.MIN_VALUE))
            }
            peek() == "-" || peek() == "!" -> Node.Unary(tokens[next++], unary())
            else -> primary()
        }

        private fun primary(): Node {
            val token = peek() ?: throw Refused("Hover cannot compute an incomplete expression")
            if (token == "(") {
                next++
                val inner = binary(0)
                expect(")")
                return inner
            }
            if (token == "true" || token == "false") {
                next++
                return Node.Literal(Value.Bool(token == "true"))
            }
            if (token.startsWith('"')) {
                next++
                return Node.Literal(Value.Str(stringLiteral(token)))
            }
            if (token[0].isDigit()) {
                next++
                return Node.Literal(number(token))
            }
            if (!isName(token) || token == "null") unsupported(token)
            val path = path()
            if (peek() == "(") throw Refused("Hover does not call functions")
            return Node.Read(path)
        }

        /** A name and its `.member`, `->member`, `::name` and `[index]` steps. */
        private fun path(): String {
            val path = StringBuilder(tokens[next++])
            while (true) {
                val step = peek()
                if (step == "." || step == "->" || step == "::") {
                    path.append(tokens[next++])
                    if (step == "." && peek() == "[") continue
                    val name = peek()
                    if (name == null || !isName(name)) unsupported(step)
                    path.append(tokens[next++])
                } else if (step == "[") {
                    next++
                    val index = peek()
                    if (index == null || !INDEX.matches(index)) throw Refused("Hover reads only a number as an index")
                    next++
                    expect("]")
                    path.append('[').append(index).append(']')
                } else return path.toString()
            }
        }

        private fun peek() = tokens.getOrNull(next)

        private fun expect(token: String) {
            if (peek() != token) peek()?.let(::unsupported) ?: throw Refused("Hover cannot compute an incomplete expression")
            next++
        }
    }

    companion object {
        /** Binary operators, loosest first. */
        private val LEVELS = listOf(
            setOf("||"), setOf("&&"), setOf("==", "!="), setOf("<", "<=", ">", ">="), setOf("+", "-"), setOf("*", "/", "//", "%"))
        private val TOKEN = Regex(
            """(?<skip>\s+|#[^\n]*|/\*(?s:.*?)\*/)|"(?:\\.|[^"\\\n])*"|[0-9](?:[eE][+-](?=[0-9])|\.(?=[0-9])|[A-Za-z0-9_])*""" +
                """|[A-Za-z_]\w*|<=>|//=|\+\+|--|->|::|&&|\|\||==|!=|<=|>=|//|[-+*/%&|^]=|.""")
        private val ASSIGNMENTS =
            setOf("=", "+=", "-=", "*=", "/=", "//=", "%=", "&=", "|=", "^=", "++", "--", "and_eq", "or_eq", "xor_eq")
        private val INDEX = Regex("""\d+""")
        private val ENUMERATOR = Regex("""[A-Za-z_]\w*""")
        private val DECIMAL = Regex("""\d(_?\d)*""")
        private val FLOAT = Regex("""\d(_?\d)*(\.\d(_?\d)*([eE][+-]?\d(_?\d)*)?|[eE][+-]?\d(_?\d)*)""")
        private val RADIX = Regex("""0x[0-9a-fA-F](_?[0-9a-fA-F])*|0b[01](_?[01])*""", RegexOption.IGNORE_CASE)
        private val EXACT = -(1L shl 53)..(1L shl 53)
        private val LEAST_MAGNITUDE = Long.MIN_VALUE.toBigInteger().negate()
        private const val LONGEST = 500

        /** Throws [Refused] for anything a hover does not do. */
        fun parse(written: String): HglHover {
            val tokens = TOKEN.findAll(written).filter { it.groups["skip"] == null }.map { it.value }.take(LONGEST + 1).toList()
            // Parsing and computing recurse; a selection this large is not something to hover.
            if (tokens.size > LONGEST) throw Refused("Hover does not compute an expression this long")
            return HglHover(Parser(tokens).parse())
        }

        /**
         * The native path that holds the value of [native], whose type is [type]: what a reference refers
         * to, or what a node's constant parameter borrows. Null if the adapter's answer is the value.
         */
        fun holder(native: String, type: String): String? = when {
            native.startsWith('*') -> null
            type.endsWith('&') -> "*$native"
            type.removePrefix("const ").startsWith("hgraph::Scalar<") -> "*$native.borrowed_"
            else -> null
        }

        /** The value of [path] from the adapter's [result] and [type]. Throws [Refused] if it is not built in. */
        fun read(path: String, result: String, type: String, naming: HglNaming): Value {
            val plain = type.removePrefix("const ").removeSuffix("&").trim()
            val series = seriesType(plain)
            if (series != null) {
                val text = result.removeSuffix(" [modified]")
                when (text) {
                    "null" -> throw Refused("'$path' is null")
                    "<invalid>" -> throw Refused("'$path' has no valid value")
                }
                return builtIn(series, text) ?: throw unusable(path, naming.shown(series))
            }
            builtIn(plain, result)?.let { return it }
            if ("hgl::" in plain && ENUMERATOR.matches(result) && result != "true" && result != "false")
                return Value.Enum(naming.shown(plain), naming.hglName(result))
            throw unusable(path, naming.shown(plain))
        }

        private fun unusable(path: String, type: String) = Refused(
            "Hover computes operators only on i64, f64, bool, str and enum values; '$path' is $type")

        /** The value type of a scalar time-series endpoint, which the SDK shows as `value [modified]`. */
        private fun seriesType(type: String): String? {
            val arguments = when {
                type.startsWith("hgraph::In<") -> templateArguments(type).getOrNull(1)
                type.startsWith("hgraph::Out<") -> templateArguments(type).getOrNull(0)
                else -> null
            } ?: return null
            val value = arguments.takeIf { it.startsWith("hgraph::TS<") }?.let { templateArguments(it).singleOrNull() }
            // The formatter shows a nullable value as `null` or as the value itself.
            return if (value?.startsWith("hgraph::Optional<") == true) templateArguments(value).singleOrNull() else value
        }

        private fun templateArguments(type: String): List<String> {
            val arguments = mutableListOf<String>()
            var depth = 0
            var start = 0
            for ((index, character) in type.withIndex()) {
                when (character) {
                    '<', '(', '{' -> if (depth++ == 0) start = index + 1
                    '>', ')', '}' -> if (--depth == 0) return arguments + type.substring(start, index).trim()
                    ',' -> if (depth == 1) {
                        arguments += type.substring(start, index).trim()
                        start = index + 1
                    }
                }
            }
            return emptyList()
        }

        /** [text] read as the built-in type [type] names, or null if it names none. */
        private fun builtIn(type: String, text: String): Value? {
            fun unreadable(): Nothing = throw Refused("Hover cannot read the whole value $text")
            return when {
                type in setOf("hgraph::Int", "long", "long int", "long long") ->
                    Value.I64(text.toLongOrNull() ?: unreadable())
                type in setOf("hgraph::Float", "double") -> Value.F64(when (text.lowercase()) {
                    "inf", "+inf" -> Double.POSITIVE_INFINITY
                    "-inf" -> Double.NEGATIVE_INFINITY
                    "nan", "+nan", "-nan" -> Double.NaN
                    else -> text.toDoubleOrNull() ?: unreadable()
                })
                type in setOf("hgraph::Bool", "bool") -> Value.Bool(text.toBooleanStrictOrNull() ?: unreadable())
                type == "hgraph::Str" || type == "std::string" || STD_STRING.matches(type) ->
                    Value.Str(summaryString(text) ?: unreadable())
                else -> null
            }
        }

        private val STD_STRING = Regex("""std::(__\w+::)?basic_string<char[,>].*""")

        private val SUMMARY_ESCAPE = Regex("""\\(U[0-9a-fA-F]{8}|.)""")

        /** A string as LLDB prints it. Null if it was cut short or holds bytes that are not text. */
        private fun summaryString(text: String): String? {
            if (text.length < 2 || !text.startsWith('"') || !text.endsWith('"')) return null
            var readable = true
            val value = SUMMARY_ESCAPE.replace(text.substring(1, text.length - 1)) {
                val escape = it.groupValues[1]
                when (escape) {
                    "\"", "\\" -> escape
                    "n" -> "\n"
                    "r" -> "\r"
                    "t" -> "\t"
                    "0" -> "\u0000"
                    "a" -> "\u0007"
                    "b" -> "\b"
                    "f" -> "\u000c"
                    "v" -> "\u000b"
                    else -> {
                        val code = if (escape.length == 9) escape.drop(1).toInt(16) else -1
                        if (Character.isValidCodePoint(code)) String(Character.toChars(code))
                        else "".also { readable = false }
                    }
                }
            }
            return value.takeIf { readable }
        }

        private val LITERAL_ESCAPE = Regex("""\\(u\{[0-9a-fA-F]{1,6}}|.)""")

        private fun stringLiteral(token: String): String {
            if (token.length < 2 || !token.endsWith('"')) unsupported(token)
            return LITERAL_ESCAPE.replace(token.substring(1, token.length - 1)) {
                val escape = it.groupValues[1]
                when (escape) {
                    "\"", "\\" -> escape
                    "n" -> "\n"
                    "r" -> "\r"
                    "t" -> "\t"
                    else -> {
                        val code = if (escape.length > 1) escape.substring(2, escape.length - 1).toInt(16) else -1
                        if (!Character.isValidCodePoint(code)) throw Refused("'\\$escape' is not an HGL escape")
                        String(Character.toChars(code))
                    }
                }
            }
        }

        private fun quoted(value: String) = value.asIterable().joinToString("", "\"", "\"") {
            when (it) {
                '"' -> "\\\""
                '\\' -> "\\\\"
                '\n' -> "\\n"
                '\r' -> "\\r"
                '\t' -> "\\t"
                else -> if (it.isISOControl()) "\\u{${it.code.toString(16)}}" else it.toString()
            }
        }

        private fun isLeastMagnitude(token: String?) =
            token != null && DECIMAL.matches(token) && token.replace("_", "").toBigInteger() == LEAST_MAGNITUDE

        private fun number(token: String): Value {
            val digits = token.replace("_", "")
            val value = when {
                DECIMAL.matches(token) -> digits.toLongOrNull()?.let { Value.I64(it) }
                RADIX.matches(token) ->
                    digits.drop(2).toLongOrNull(if (digits[1].lowercaseChar() == 'x') 16 else 2)?.let { Value.I64(it) }
                FLOAT.matches(token) -> Value.F64(digits.toDouble())
                else -> unsupported(token)
            }
            return value ?: throw Refused("'$token' does not fit in i64")
        }

        private fun isName(token: String?) = token != null && (token[0] == '_' || token[0].isLetter())

        private fun unsupported(token: String): Nothing = throw Refused(
            if (token in ASSIGNMENTS) "Hover does not assign or change values"
            else "Hover does not compute '$token'; a watch or Evaluate Expression runs it as C++")

        private fun <T> checked(operation: () -> T): T = try {
            operation()
        } catch (_: ArithmeticException) {
            throw Refused("The result does not fit in i64 (numeric.out_of_range)")
        }

        private fun apply(operator: String, a: Value, b: Value): Value {
            fun mismatch(): Nothing = throw Refused("Hover cannot apply '$operator' to ${a.type} and ${b.type}")
            val numbers = (a is Value.I64 || a is Value.F64) && (b is Value.I64 || b is Value.F64)
            when (operator) {
                "==", "!=" -> {
                    val equal = when {
                        numbers -> compare(a, b) == 0
                        a is Value.Bool && b is Value.Bool -> a.value == b.value
                        a is Value.Str && b is Value.Str -> a.value == b.value
                        a is Value.Enum && b is Value.Enum && a.type == b.type -> a.name == b.name
                        else -> mismatch()
                    }
                    return Value.Bool(equal == (operator == "=="))
                }
                "<", "<=", ">", ">=" -> {
                    if (!numbers) mismatch()
                    val order = compare(a, b) ?: return Value.Bool(false)
                    return Value.Bool(when (operator) {
                        "<" -> order < 0
                        "<=" -> order <= 0
                        ">" -> order > 0
                        else -> order >= 0
                    })
                }
            }
            if (operator == "+" && a is Value.Str && b is Value.Str) return Value.Str(a.value + b.value)
            if (!numbers) mismatch()
            if (a is Value.I64 && b is Value.I64) return integers(operator, a.value, b.value)
            val x = if (a is Value.I64) a.value.toDouble() else (a as Value.F64).value
            val y = if (b is Value.I64) b.value.toDouble() else (b as Value.F64).value
            return Value.F64(when (operator) {
                "+" -> x + y
                "-" -> x - y
                "*" -> x * y
                "/" -> x / y
                // A zero divisor follows IEEE, HGL's default for a division with an f64 operand.
                "//" -> if (y == 0.0) x / y else floorQuotient(x, y)
                else -> if (y == 0.0) Double.NaN else floorRemainder(x, y)
            })
        }

        private fun integers(operator: String, a: Long, b: Long): Value {
            if ((operator == "//" || operator == "%") && b == 0L) throw Refused("Division by zero (numeric.division_by_zero)")
            return when (operator) {
                "+" -> Value.I64(checked { Math.addExact(a, b) })
                "-" -> Value.I64(checked { Math.subtractExact(a, b) })
                "*" -> Value.I64(checked { Math.multiplyExact(a, b) })
                "//" -> Value.I64(if (b == -1L) checked { Math.negateExact(a) } else Math.floorDiv(a, b))
                "%" -> Value.I64(Math.floorMod(a, b))
                // The f64 nearest the exact quotient.
                else -> Value.F64(if (b == 0L || a in EXACT && b in EXACT) a.toDouble() / b.toDouble()
                    else BigDecimal(a).divide(BigDecimal(b), MathContext(120)).toDouble())
            }
        }

        /** Exact, also between i64 and f64. Null if one of the numbers is NaN. */
        private fun compare(a: Value, b: Value): Int? {
            if (a is Value.I64 && b is Value.I64) return a.value.compareTo(b.value)
            val x = if (a is Value.F64) a.value else null
            val y = if (b is Value.F64) b.value else null
            if (x?.isNaN() == true || y?.isNaN() == true) return null
            if (x?.isInfinite() == true || y?.isInfinite() == true) {
                // An i64 is finite, so any finite number stands for it here.
                val left = x ?: 0.0
                val right = y ?: 0.0
                return if (left < right) -1 else if (left > right) 1 else 0
            }
            val left = x?.let(::BigDecimal) ?: BigDecimal((a as Value.I64).value)
            val right = y?.let(::BigDecimal) ?: BigDecimal((b as Value.I64).value)
            return left.compareTo(right)
        }

        // The runtime's floor division and remainder of f64 operands.
        private fun floorQuotient(x: Double, y: Double): Double {
            if (!x.isFinite() || !y.isFinite()) {
                val quotient = x / y
                return if (quotient.isFinite()) floor(quotient).withSign(quotient) else quotient
            }
            val remainder = x % y
            var whole = (x - remainder) / y
            if (remainder != 0.0 && (y < 0.0) != (remainder < 0.0)) whole -= 1.0
            if (whole == 0.0) return 0.0.withSign(x / y)
            val floored = floor(whole)
            return if (whole - floored > 0.5) floored + 1.0 else floored
        }

        private fun floorRemainder(x: Double, y: Double): Double {
            if (!x.isFinite() || !y.isFinite()) return if (x.isNaN() || y.isNaN() || x.isInfinite()) Double.NaN else x
            val remainder = x % y
            return when {
                remainder == 0.0 -> 0.0.withSign(y)
                (y < 0.0) != (remainder < 0.0) -> remainder + y
                else -> remainder
            }
        }
    }
}
