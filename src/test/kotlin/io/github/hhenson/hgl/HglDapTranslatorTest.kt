package io.github.hhenson.hgl

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.platform.dap.connection.DebugAdapterHandle
import io.github.hhenson.hgl.debug.DapFraming
import io.github.hhenson.hgl.debug.HglDapTranslator
import io.github.hhenson.hgl.debug.HglDebugAdapterHandle
import io.github.hhenson.hgl.debug.HglExpression
import io.github.hhenson.hgl.debug.HglNaming
import junit.framework.TestCase
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class HglDapTranslatorTest : TestCase() {
    private val suffixed = HglNaming.SUFFIXED
    private fun json(text: String) = JsonParser.parseString(text).asJsonObject
    private fun request(seq: Int, command: String, arguments: String) =
        json("""{"seq":$seq,"type":"request","command":"$command","arguments":$arguments}""")
    private fun response(seq: Int, body: String, success: Boolean = true) =
        json("""{"seq":900,"type":"response","request_seq":$seq,"success":$success,"body":$body}""")
    private fun JsonObject.arguments() = getAsJsonObject("arguments")
    private fun native(expression: String) = HglExpression.of(expression, suffixed).native

    fun testExpressionsKeepLiteralsAndDistinctNames() {
        assertEquals("price_hgl + price_hgl_hgl", native("price + price_hgl"))
        assertEquals("""text_hgl == "price \" price" && c_hgl != 'p'""", native("""text == "price \" price" && c != 'p'"""))
        assertEquals("""u8"price" + R"x(price)x" + 1'000 + 0x1f""", native("""u8"price" + R"x(price)x" + 1'000 + 0x1f"""))
        assertEquals("(long)book_hgl.top_hgl->bid_hgl + a_1_1b_1hgl", native("(long)book.top->bid + a__b"))
        assertEquals("hgl::demo_hgl::m_::twice_hgl(sizeof(int)) + std::max(1, 2) + \$0",
            native("hgl::demo::m_::twice(sizeof(int)) + std::max(1, 2) + \$0"))
        assertEquals("`frame variable price", native("`frame variable price"))
        assertEquals("price", HglExpression.of("price", HglNaming.WRITTEN).native)
    }

    fun testOnlyNamesTheAdapterRejectsAreSentAsTyped() {
        val expression = HglExpression.of("text.size() + out_ + quote.size", suffixed)
        val retry = expression.without("""use of undeclared identifier 'out_1_1hgl'
            no member named 'size_hgl' in 'std::basic_string<char>'""")!!
        assertEquals("text_hgl.size() + out_ + quote_hgl.size", retry.native)
        assertNull(retry.without("no member named 'other' in 'Quote'"))
        assertEquals("quote_hgl.zz", HglExpression.of("quote.zz", suffixed)
            .without(""""zz_hgl" is not a member of "(Quote) quote_hgl"""")!!.native)
    }

    fun testHoverReadsExpressionsWithoutEffectsAsWatches() {
        fun context(expression: String): String {
            val sent = HglDapTranslator(suffixed).fromIde(request(1, "evaluate",
                """{"context":"hover","expression":${com.google.gson.JsonPrimitive(expression)}}"""))
            return sent.arguments().get("context").asString
        }
        for (path in listOf("price", "quote.bid", "*book->top", "pair.[0]")) assertEquals(path, "hover", context(path))
        for (read in listOf("price + 1", "(price) * 2 > (1)", "price == 1", "price <= 2", "\"a = f()\""))
            assertEquals(read, "watch", context(read))
        for (effect in listOf("twice(price)", "price = 1", "price += 1", "price <<= 1", "price++", "f<int>(1)", "delete p"))
            assertEquals(effect, "hover", context(effect))
    }

    fun testFramesVariablesAndSetValueUseHglNames() {
        val translator = HglDapTranslator(suffixed)
        translator.fromIde(request(1, "stackTrace", """{"threadId":1}"""))
        val frames = translator.fromAdapter(response(1,
            """{"stackFrames":[{"id":1,"name":"hgl::demo_hgl::m_::total_hgl(Quote_hgl const&)"}]}""")).toIde!!
        assertEquals("hgl::demo::m_::total(Quote const&)",
            frames.getAsJsonObject("body").getAsJsonArray("stackFrames")[0].asJsonObject.get("name").asString)

        translator.fromIde(request(2, "variables", """{"variablesReference":7}"""))
        val variables = translator.fromAdapter(response(2, """{"variables":[
            {"name":"side_hgl","value":"sell_hgl","type":"hgl::m_::Side_hgl","evaluateName":"book_hgl.side_hgl"},
            {"name":"text_hgl","value":"\"price_hgl hgl::x_hgl\"","type":"const std::string"},
            {"name":"call","value":"0x1 (a.out`hgl::m_::f_hgl(long))","type":"void *"}]}""")).toIde!!
            .getAsJsonObject("body").getAsJsonArray("variables").map { it.asJsonObject }
        assertEquals(listOf("side", "text", "call"), variables.map { it.get("name").asString })
        assertEquals(listOf("sell", "\"price_hgl hgl::x_hgl\"", "0x1 (a.out`hgl::m_::f(long))"),
            variables.map { it.get("value").asString })
        assertEquals("hgl::m_::Side", variables[0].get("type").asString)
        assertEquals("book.side", variables[0].get("evaluateName").asString)

        val set = translator.fromIde(request(3, "setVariable", """{"variablesReference":7,"name":"side","value":"1"}"""))
        assertEquals("side_hgl", set.arguments().get("name").asString)
        val other = translator.fromIde(request(4, "setVariable", """{"variablesReference":8,"name":"side","value":"1"}"""))
        assertEquals("side", other.arguments().get("name").asString)
    }

    fun testRejectedEvaluationIsRetriedUnderTheRequestOfTheIde() {
        val translator = HglDapTranslator(suffixed)
        val sent = translator.fromIde(request(5, "evaluate", """{"context":"watch","expression":"out_ + price","frameId":3}"""))
        assertEquals("out_1_1hgl + price_hgl", sent.arguments().get("expression").asString)
        val rejected = translator.fromAdapter(response(5,
            """{"error":{"format":"use of undeclared identifier 'out_1_1hgl'"}}""", success = false))
        assertNull(rejected.toIde)
        val retry = rejected.toAdapter!!
        assertEquals("out_ + price_hgl", retry.arguments().get("expression").asString)
        assertEquals(3, retry.arguments().get("frameId").asInt)
        val answer = translator.fromAdapter(response(retry.get("seq").asInt, """{"result":"2","type":"long"}""")).toIde!!
        assertEquals(5, answer.get("request_seq").asInt)

        translator.fromIde(request(6, "evaluate", """{"context":"watch","expression":"1 + \"a\"","frameId":3}"""))
        val error = "error: <e>:1:1: bad operand 'Quote_hgl'\n    1 | 1 + x_hgl\n      |   ^\n"
        val failed = translator.fromAdapter(response(6,
            """{"error":{"format":${com.google.gson.JsonPrimitive(error)}}}""", success = false)).toIde!!
        assertEquals("error: <e>:1:1: bad operand 'Quote'",
            failed.getAsJsonObject("body").getAsJsonObject("error").get("format").asString)
    }

    fun testSuggestionsFollowAnHglPath() {
        fun sent(text: String) = HglDapTranslator(suffixed)
            .fromIde(request(1, "completions", """{"text":"$text","column":${text.length + 1}}""")).arguments()
        for ((typed, native) in listOf("pri" to "pri", "quote." to "quote_hgl.", "1 + book.top.b" to "1 + book_hgl.top_hgl.b",
                "a__" to "a", "expression quote.bi" to "expression quote_hgl.bi", "settings set target" to "settings set target")) {
            assertEquals(typed, native, sent(typed).get("text").asString)
            assertEquals(typed, native.length + 1, sent(typed).get("column").asInt)
        }
    }

    fun testTheLldbConsoleAndOlderCompilersAreLeftAsTheyAre() {
        for ((naming, context) in listOf(suffixed to "repl", HglNaming.WRITTEN to "watch")) {
            val translator = HglDapTranslator(naming)
            val sent = translator.fromIde(request(1, "evaluate", """{"context":"$context","expression":"price_hgl"}"""))
            assertEquals("price_hgl", sent.arguments().get("expression").asString)
            val answer = translator.fromAdapter(response(1,
                """{"result":"price_hgl","type":"hgl::m_::Side_hgl"}""")).toIde!!.getAsJsonObject("body")
            assertEquals("price_hgl", answer.get("result").asString)
            assertEquals("hgl::m_::Side_hgl", answer.get("type").asString)
            translator.fromIde(request(2, "evaluate", """{"context":"$context","expression":"x_hgl"}"""))
            val failed = translator.fromAdapter(response(2,
                """{"error":{"format":"no 'x_hgl'"}}""", success = false)).toIde!!.getAsJsonObject("body")
            assertEquals("no 'x_hgl'", failed.getAsJsonObject("error").get("format").asString)
        }
    }

    fun testStreamsCarryWholeMessagesHoweverTheyArrive() {
        val replies = ByteArrayOutputStream()
        replies.write(DapFraming.frame(response(1, """{"result":"é","type":"str"}""")))
        replies.write(DapFraming.frame(json("""{"seq":2,"type":"event","event":"output","body":{"output":"x_hgl\n"}}""")))
        val received = ByteArrayOutputStream()
        val handle = HglDebugAdapterHandle(object : DebugAdapterHandle {
            override val input = ByteArrayInputStream(replies.toByteArray())
            override val output = received
            override suspend fun disconnect() = Unit
        }, suffixed)
        val requests = DapFraming.frame(request(1, "evaluate", """{"context":"watch","expression":"\"é\" + price"}""")) +
            DapFraming.frame(request(2, "threads", "{}"))
        for (byte in requests) handle.output.write(byte.toInt())
        val sent = ByteArrayInputStream(received.toByteArray())
        assertEquals("\"é\" + price_hgl", DapFraming.read(sent)!!.arguments().get("expression").asString)
        assertEquals("threads", DapFraming.read(sent)!!.get("command").asString)
        assertNull(DapFraming.read(sent))

        val read = ByteArrayInputStream(handle.input.readAllBytes())
        assertEquals("é", DapFraming.read(read)!!.getAsJsonObject("body").get("result").asString)
        assertEquals("x_hgl\n", DapFraming.read(read)!!.getAsJsonObject("body").get("output").asString)
        assertNull(DapFraming.read(read))
    }
}
