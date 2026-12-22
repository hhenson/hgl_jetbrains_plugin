package io.github.hhenson.hgl

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import io.github.hhenson.hgl.debug.HglDapTranslator
import io.github.hhenson.hgl.debug.HglNaming
import junit.framework.TestCase
import kotlin.random.Random

class HglHoverTest : TestCase() {
    /** What `lldb-dap` answers for each path: the value and the C++ type, as its hover shows them. */
    private val program = mapOf(
        "price_hgl" to ("7" to "hgraph::Int"),
        "least_hgl" to ("-9223372036854775808" to "const hgraph::Int"),
        "most_hgl" to ("9223372036854775807" to "long"),
        "exact_hgl" to ("9007199254740993" to "long"),
        "ratio_hgl" to ("10.5" to "const hgraph::Float"),
        "nan_hgl" to ("NaN" to "double"),
        "top_hgl" to ("+Inf" to "hgraph::Float"),
        "flag_hgl" to ("true" to "const hgraph::Bool"),
        "name_hgl" to ("\"a\\\"b\"" to "const hgraph::Str"),
        "cut_hgl" to ("\"abc\"..." to "const hgraph::Str"),
        "label_hgl" to ("0x00007fffffffdca0 \"é\"" to "const hgraph::Str &"),
        "*label_hgl" to ("\"é\"" to "const std::__cxx11::basic_string<char, std::char_traits<char>, std::allocator<char> >"),
        "count_hgl" to ("0x000055555566ec88" to "long &"),
        "*count_hgl" to ("5" to "long"),
        "tag_hgl" to ("\"t\"" to "const std::basic_string<char>"),
        "wide_hgl" to ("L\"t\"" to "std::basic_string<wchar_t>"),
        "scale_hgl" to ("hgraph::Scalar<...> @ 0x1" to "hgraph::Scalar<hgraph::fixed_string<6>, long>"),
        "*scale_hgl.borrowed_" to ("3" to "const long"),
        "side_hgl" to ("sell_hgl" to "const hgl::m_::Side_hgl"),
        "other_hgl" to ("buy_hgl" to "hgl::m_::Side_hgl"),
        "quote_hgl" to ("hgl::m_::Quote_hgl @ 0x2" to "const hgl::m_::Quote_hgl"),
        "quote_hgl.bid_hgl" to ("9" to "hgraph::Int"),
        "bid_hgl" to ("7 [modified]" to "hgraph::In<hgraph::fixed_string<3>, hgraph::TS<long> >"),
        "note_hgl" to ("\"x\" [modified]" to
            "hgraph::In<hgraph::fixed_string<4>, hgraph::TS<std::__cxx11::basic_string<char, std::char_traits<char>, std::allocator<char> > > >"),
        "gone_hgl" to ("null" to "hgraph::In<hgraph::fixed_string<4>, hgraph::TS<hgraph::Optional<long int> > >"),
        "some_hgl" to ("4" to "hgraph::In<hgraph::fixed_string<4>, hgraph::TS<hgraph::Optional<long int> > >"),
        "out_1_1hgl" to ("<invalid>" to "hgraph::Out<hgraph::TS<bool> >"),
        "book_hgl" to ("hgraph::In<...> @ 0x3" to
            "hgraph::In<hgraph::fixed_string<4>, hgraph::NominalTSB<Book_hgl, hgraph::Field<hgraph::fixed_string<3>, hgraph::TS<long> > > >"),
    )

    private class Hover(val sent: List<JsonObject>, val answer: JsonObject) {
        val success = answer.get("success").asBoolean
        val body: JsonObject = answer.getAsJsonObject("body")
        val result get() = body.get("result").asString
        val error get() = body.getAsJsonObject("error").get("format").asString
    }

    private fun json(text: String) = JsonParser.parseString(text).asJsonObject

    /** Hovers [expression], answering the adapter's requests from [program] until the IDE has its answer. */
    private fun hover(expression: String, naming: HglNaming = HglNaming.SUFFIXED): Hover {
        val translator = HglDapTranslator(naming)
        val sent = mutableListOf(translator.fromIde(json("""{"seq":1,"type":"request","command":"evaluate",
            "arguments":{"context":"hover","frameId":3,"expression":${JsonPrimitive(expression)}}}""")))
        while (true) {
            assertTrue(expression, sent.size < 50)
            val request = sent.last()
            val arguments = request.getAsJsonObject("arguments")
            val known = arguments.get("expression")?.asString?.let(program::get)
            val body = if (request.get("command").asString == "threads") """{"threads":[]}"""
                else if (known != null) """{"result":${JsonPrimitive(known.first)},"type":${JsonPrimitive(known.second)}}"""
                else """{"error":{"format":"use of undeclared identifier '${arguments.get("expression").asString}'"}}"""
            val success = "\"error\"" !in body
            val routed = translator.fromAdapter(json("""{"seq":900,"type":"response",
                "request_seq":${request.get("seq").asInt},"success":$success,"body":$body}"""))
            routed.toIde?.let {
                assertEquals(expression, 1, it.get("request_seq").asInt)
                return Hover(sent, it)
            }
            sent += routed.toAdapter!!
        }
    }

    /** Everything a hover may ask of the adapter: to follow a variable path, or to list its threads. */
    private fun assertOnlyReads(expression: String, hover: Hover) {
        val path = Regex("""[*&]*[A-Za-z_]\w*((\.|->|::)[A-Za-z_]\w*|\.?\[\d+])*""")
        for (request in hover.sent) {
            val arguments = request.getAsJsonObject("arguments")
            when (request.get("command").asString) {
                "threads" -> assertEquals(expression, 0, arguments.size())
                "evaluate" -> {
                    assertEquals(expression, "hover", arguments.get("context").asString)
                    val sent = arguments.get("expression").asString
                    assertTrue("$expression sent $sent", path.matches(sent))
                }
                else -> fail("$expression sent $request")
            }
        }
    }

    private fun check(expected: Map<String, String>) {
        for ((expression, value) in expected) {
            val hover = hover(expression)
            assertOnlyReads(expression, hover)
            assertTrue("$expression: ${hover.body}", hover.success)
            assertEquals(expression, value, "${hover.result} ${hover.body.get("type").asString}")
        }
    }

    private fun refused(expected: Map<String, String>) {
        for ((expression, message) in expected) {
            val hover = hover(expression)
            assertOnlyReads(expression, hover)
            assertFalse("$expression: ${hover.body}", hover.success)
            assertTrue("$expression: ${hover.error}", message in hover.error)
        }
    }

    fun testComputesArithmeticAsHglDoes() = check(mapOf(
        "price + 1" to "8 i64",
        "1 + 2 * 3 - (4 - price)" to "10 i64",
        "- -price" to "7 i64",
        "-price // 2" to "-4 i64",
        "-price % 2" to "1 i64",
        "price % -2" to "-1 i64",
        "least % -1" to "0 i64",
        "price / 2" to "3.5 f64",
        "price / 0" to "inf f64",
        "-price / 0" to "-inf f64",
        "0 / 0" to "nan f64",
        "0 / -price" to "-0.0 f64",
        "exact / 1" to "9.007199254740992E15 f64",
        "price + ratio" to "17.5 f64",
        "ratio // 2" to "5.0 f64",
        "-ratio % 4" to "1.5 f64",
        "-7.0 // 0.0" to "-inf f64",
        "7.0 % 0.0" to "nan f64",
        "-1.0 // top" to "-0.0 f64",
        "-1.0 % top" to "-1.0 f64",
        "1.0 // 0.1" to "9.0 f64",
        "0x1f + 0b11 + 1_000" to "1034 i64",
        "2.5e1" to "25.0 f64",
        "quote.bid * 2" to "18 i64",
        "price /* the first */ + 1 # and the rest" to "8 i64",
    ))

    fun testComputesComparisonsAndLogic() = check(mapOf(
        "price > 3 && flag" to "true bool",
        "!flag || price == 7" to "true bool",
        "price != 7" to "false bool",
        "ratio <= 10.5" to "true bool",
        "exact == 9007199254740992.0" to "false bool",
        "exact > 9007199254740992.0" to "true bool",
        "most < top" to "true bool",
        "nan == nan" to "false bool",
        "nan != nan" to "true bool",
        "nan < 1" to "false bool",
        "-0.0 == 0" to "true bool",
        "side == side" to "true bool",
        "side != other" to "true bool",
        """name == "a\"b"""" to "true bool",
        """name + "!" + label""" to """"a\"b!é" str""",
        // LEX-7: the least i64 is written as a minus on 2^63.
        "-9223372036854775808" to "-9223372036854775808 i64",
        "-9_223_372_036_854_775_808 < 0" to "true bool",
        "least == -9223372036854775808" to "true bool",
        "price > - 9223372036854775808" to "true bool",
        // The right side is not read when the left one decides.
        "flag || missing" to "true bool",
        "!flag && missing" to "false bool",
    ))

    fun testReadsReferencesConstantsAndEndpoints() = check(mapOf(
        "count + 1" to "6 i64",
        "price * scale" to "21 i64",
        """tag + "u"""" to """"tu" str""",
        "bid + 1" to "8 i64",
        "some * 2" to "8 i64",
        """note + "y"""" to """"xy" str""",
        "(flag)" to "true const hgraph::Bool",
    ))

    fun testAPathIsLeftToTheAdapter() {
        for ((expression, native) in listOf("price" to "price_hgl", "quote.bid" to "quote_hgl.bid_hgl",
                " quote . bid " to "quote_hgl.bid_hgl", "*count" to "*count_hgl", "side" to "side_hgl")) {
            val hover = hover(expression)
            assertOnlyReads(expression, hover)
            assertEquals(expression, listOf(native),
                hover.sent.map { it.getAsJsonObject("arguments").get("expression").asString })
            assertTrue(expression, hover.success)
        }
        assertEquals("sell", hover("side").result)
        assertEquals("price_hgl", hover("price_hgl", HglNaming.WRITTEN).sent.single()
            .getAsJsonObject("arguments").get("expression").asString)
    }

    fun testSaysWhyThereIsNoValue() = refused(mapOf(
        "price = 1" to "does not assign or change",
        "price += 1" to "does not assign or change",
        "price and_eq 0" to "does not assign or change",
        "price or_eq 1" to "does not assign or change",
        "price xor_eq 1" to "does not assign or change",
        "price++" to "does not assign or change",
        "--price" to "does not assign or change",
        "twice(price)" to "does not call functions",
        "price + quote.total()" to "does not call functions",
        "`expression price = 1" to "does not compute '`'",
        "price <=> 1" to "does not compute '<=>'",
        "price in name" to "does not compute 'in'",
        "price +{zero: .nan} 1" to "does not compute '{'",
        "(long) price" to "does not compute 'price'",
        "price + null" to "does not compute 'null'",
        "price + 5m" to "does not compute '5m'",
        "*count + 1" to "does not compute '*'",
        "xs[price]" to "only a number as an index",
        "price +" to "incomplete",
        "" to "incomplete",
        "-".repeat(100_000) + "price" to "an expression this long",
        "most + 1" to "numeric.out_of_range",
        "9223372036854775808" to "does not fit in i64",
        "-(9223372036854775808)" to "does not fit in i64",
        "price - 9223372036854775808" to "does not fit in i64",
        "- -9223372036854775808" to "numeric.out_of_range",
        "-least" to "numeric.out_of_range",
        "least // -1" to "numeric.out_of_range",
        "price // 0" to "numeric.division_by_zero",
        "price % 0" to "numeric.division_by_zero",
        "quote + quote" to "'quote' is hgl::m_::Quote",
        "book + 1" to "'book' is hgraph::In<",
        "name < \"b\"" to "cannot apply '<' to str and str",
        "name + 1" to "cannot apply '+' to str and i64",
        "wide == wide" to "'wide' is std::basic_string<wchar_t>",
        "price && flag" to "cannot apply '&&' to i64",
        "cut + \"\"" to "cannot read the whole value",
        "gone + 1" to "'gone' is null",
        "out_ && flag" to "'out_' has no valid value",
        "nothing + 1" to "Hover cannot read 'nothing': use of undeclared identifier 'nothing'",
        "side == Side.sell" to "Hover cannot read 'Side.sell'",
    ))

    // Whatever is hovered, the adapter is asked only to follow paths, which cannot change the program.
    fun testNoExpressionReachesTheAdapter() {
        val pieces = listOf("price", "quote", "bid", "count", "scale", "flag", "1", "0", "\"s\"", "(", ")", "[", "]", "{", "}",
            ".", "->", "::", "+", "-", "*", "/", "//", "%", "&", "&&", "|", "||", "!", "=", "==", "+=", "&=", "<<=", "++", "--",
            "<", ">", "<=>", ",", ";", "?", ":", "`", "'", "\"", "\\", "@", "$", "#", "and_eq", "or_eq", "xor_eq", "new",
            "delete", "sizeof", "static_cast", "operator", "expression", "p", " ", " ", " ", "\n")
        val random = Random(219)
        repeat(20_000) {
            val expression = List(random.nextInt(1, 9)) { pieces.random(random) }.joinToString("")
            for (naming in HglNaming.entries) assertOnlyReads(expression, hover(expression, naming))
        }
    }
}
