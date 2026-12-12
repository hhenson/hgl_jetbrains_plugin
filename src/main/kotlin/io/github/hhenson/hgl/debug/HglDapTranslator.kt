package io.github.hhenson.hgl.debug

import com.google.gson.JsonObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Rewrites the debug protocol between the IDE and `lldb-dap`, so that everything the debugger shows and
 * accepts uses HGL names: frames, variables, types, values, expressions, errors and suggestions.
 * The LLDB console (`repl`) and adapter output are left alone.
 *
 * A hover stays a hover: the adapter then only follows a variable path, which cannot change the program.
 */
internal class HglDapTranslator(private val naming: HglNaming) {
    /** What to pass on: a message for the IDE, or another attempt for the adapter. */
    class Routed(val toIde: JsonObject? = null, val toAdapter: JsonObject? = null)

    private class Request(
        val ideSeq: Int,
        val command: String,
        val arguments: JsonObject,
        val expression: HglExpression?,
        /** Set for an evaluation the translator makes itself, in order to set a value. */
        val step: Step? = null,
    )

    private class Step(val answered: (result: String, type: String) -> Routed, val failed: (error: String) -> Routed)

    /** What the adapter said about a variable; [enum] is its C++ type if it holds a generated enumerator. */
    private class Variable(val native: String, val enum: String?)

    private val requests = ConcurrentHashMap<Int, Request>()
    private val variables = ConcurrentHashMap<Pair<Int, String>, Variable>()
    private val frames = ConcurrentHashMap<Int, Int>()
    private val ownSeq = AtomicInteger(1 shl 30)
    @Volatile private var columnBase = 1

    fun fromIde(message: JsonObject): JsonObject {
        if (message.string("type") != "request") return message
        val command = message.string("command") ?: return message
        val arguments = message.get("arguments") as? JsonObject ?: return message
        val seq = message.get("seq").asInt
        var expression: HglExpression? = null
        when (command) {
            "initialize" -> columnBase = if (arguments.get("columnsStartAt1")?.asBoolean == false) 0 else 1
            "evaluate" -> expression = evaluation(arguments)
            "completions" -> completion(arguments)
            "setVariable" -> assignment(seq, arguments)?.let { return it }
        }
        requests[seq] = Request(seq, command, arguments, expression)
        return message
    }

    private fun evaluation(arguments: JsonObject): HglExpression? {
        val written = arguments.string("expression") ?: return null
        if (arguments.string("context") == "repl") return null
        val expression = HglExpression.of(written, naming)
        arguments.addProperty("expression", expression.native)
        return expression
    }

    /**
     * The adapter's Set Value only reads literals. Anything else is first evaluated, with HGL names, in the
     * variable's frame; an enum is written by the ordinal of the enumerator it names. Returns that first
     * evaluation, or null if the request can go to the adapter with its variable's native name.
     */
    private fun assignment(seq: Int, arguments: JsonObject): JsonObject? {
        val reference = arguments.get("variablesReference").asInt
        val variable = arguments.string("name")?.let { variables[reference to it] } ?: return null
        arguments.addProperty("name", variable.native)
        val written = arguments.string("value")?.trim() ?: return null
        val frame = frames[reference] ?: return null
        if (LITERAL.matches(written)) return null

        fun write(value: String): Routed {
            val literal = arguments.deepCopy().apply { addProperty("value", value) }
            return Routed(toAdapter = send(Request(seq, "setVariable", literal, null)))
        }
        fun refuse(reason: String) = Routed(refusal(seq, reason))
        val unusable = "'$written' does not give a value that Set Value can write"
        fun ordinal(enumerator: String, otherwise: (String) -> Routed) = evaluate(seq, frame,
            HglExpression.of("(long)$enumerator", HglNaming.WRITTEN), Step({ result, _ -> write(result) }, otherwise))
        fun typed() = evaluate(seq, frame, HglExpression.of(written, naming), Step({ result, type ->
            val enum = variable.enum
            when {
                enum == null -> if (LITERAL.matches(result)) write(result) else refuse(unusable)
                plain(type) == enum && NAME.matches(result) -> Routed(toAdapter = ordinal("$enum::$result", ::refuse))
                else -> refuse(unusable)
            }
        }, ::refuse))

        val enum = variable.enum
        // A bare name in an enum's box means the enumerator, as the view shows it.
        return if (enum != null && NAME.matches(written))
            ordinal("$enum::${naming.nativeName(written)}") { Routed(toAdapter = typed()) }
        else typed()
    }

    private fun evaluate(ideSeq: Int, frame: Int, expression: HglExpression, step: Step): JsonObject {
        val arguments = JsonObject().apply {
            addProperty("expression", expression.native)
            addProperty("frameId", frame)
            addProperty("context", "watch")
        }
        return send(Request(ideSeq, "evaluate", arguments, expression, step))
    }

    /** A request of the translator's own, remembered until the adapter answers it. */
    private fun send(request: Request): JsonObject {
        val seq = ownSeq.incrementAndGet()
        requests[seq] = request
        return JsonObject().apply {
            addProperty("seq", seq)
            addProperty("type", "request")
            addProperty("command", request.command)
            add("arguments", request.arguments)
        }
    }

    private fun refusal(ideSeq: Int, reason: String) = JsonObject().apply {
        addProperty("seq", ownSeq.incrementAndGet())
        addProperty("type", "response")
        addProperty("request_seq", ideSeq)
        addProperty("command", "setVariable")
        addProperty("success", false)
        addProperty("message", reason)
        add("body", JsonObject().apply {
            add("error", JsonObject().apply {
                addProperty("id", 1)
                addProperty("format", reason)
            })
        })
    }

    /** Members are only suggested after a path the adapter knows, so the path is sent in its native spelling. */
    private fun completion(arguments: JsonObject) {
        val text = arguments.string("text") ?: return
        if (naming == HglNaming.WRITTEN || '\n' in text) return
        val offset = (arguments.get("column").asInt - columnBase).coerceIn(0, text.length)
        val head = text.substring(0, offset)
        val partial = head.takeLastWhile { it == '_' || it.isLetterOrDigit() }
        val stem = head.dropLast(partial.length)
        val path = MEMBER_PATH.find(stem)?.value.orEmpty()
        // A generated name need not start with everything typed (`a_` is `a_1…`), so ask with less.
        val sent = stem.dropLast(path.length) + HglExpression.of(path, naming).native +
            partial.substringBefore('_').ifEmpty { partial }
        arguments.addProperty("text", sent + text.substring(offset))
        arguments.addProperty("column", sent.length + columnBase)
    }

    fun fromAdapter(message: JsonObject): Routed {
        if (message.string("type") == "event" && message.string("event") == "stopped") {
            variables.clear()
            frames.clear()
        }
        if (message.string("type") != "response") return Routed(message)
        val request = requests.remove(message.get("request_seq").asInt) ?: return Routed(message)
        message.addProperty("request_seq", request.ideSeq)
        // Console output answers an evaluation that has no translated expression.
        if (request.command == "evaluate" && request.expression == null) return Routed(message)
        val body = message.get("body") as? JsonObject
        if (message.get("success")?.asBoolean == false) return failure(message, request, body)
        request.step?.let {
            return it.answered(body?.string("result").orEmpty(), body?.string("type").orEmpty())
        }
        if (body != null) when (request.command) {
            "stackTrace" -> body.objects("stackFrames").forEach { it.rewrite("name", naming::shown) }
            "stepInTargets" -> body.objects("targets").forEach { it.rewrite("label", naming::shown) }
            "completions" -> body.objects("targets").forEach { target ->
                listOf("label", "text", "detail").forEach { target.rewrite(it, naming::shown) }
            }
            "scopes" -> body.objects("scopes").forEach { remember(it, request.arguments.get("frameId")?.asInt) }
            "variables" -> body.objects("variables").forEach { variable ->
                val native = variable.string("name") ?: return@forEach
                val shown = naming.shown(native)
                val parent = request.arguments.get("variablesReference").asInt
                variables[parent to shown] = Variable(native, enumType(variable))
                remember(variable, frames[parent])
                variable.addProperty("name", shown)
                variable.rewrite("evaluateName", naming::shown)
                showValue(variable, "value")
            }
            "evaluate" -> {
                remember(body, request.arguments.get("frameId")?.asInt)
                showValue(body, "result")
            }
            "setVariable" -> showValue(body, "value")
        }
        return Routed(message)
    }

    private fun failure(message: JsonObject, request: Request, body: JsonObject?): Routed {
        val error = body?.get("error") as? JsonObject
        val text = error?.string("format") ?: message.string("message").orEmpty()
        request.expression?.without(text)?.let {
            val arguments = request.arguments.deepCopy().apply { addProperty("expression", it.native) }
            return Routed(toAdapter = send(Request(request.ideSeq, request.command, arguments, it, request.step)))
        }
        request.step?.let { return it.failed(naming.shownMessage(text)) }
        // A rejected literal is quoted back; it stays as typed.
        val typed = request.arguments.string("value")?.let { "'$it'" }
        val shown = { reason: String ->
            if (typed == null) naming.shownMessage(reason)
            else naming.shownMessage(reason.replace(typed, "\u0000")).replace("\u0000", typed)
        }
        error?.rewrite("format", shown)
        message.rewrite("message", shown)
        return Routed(message)
    }

    /** Set Value on a child needs the frame its parent was read from. */
    private fun remember(owner: JsonObject, frame: Int?) {
        val reference = owner.get("variablesReference")?.asInt ?: return
        if (reference > 0 && frame != null) frames[reference] = frame
    }

    private fun enumType(variable: JsonObject): String? {
        val type = variable.string("type")?.takeIf { "hgl::" in it } ?: return null
        val value = variable.string("value") ?: return null
        return if (NAME.matches(value) && !LITERAL.matches(value)) plain(type) else null
    }

    private fun plain(type: String) = type.removePrefix("const ").removeSuffix("&").trim()

    private fun showValue(owner: JsonObject, key: String) {
        // Generated enum values are bare names; elsewhere only qualified names can be told from data.
        val generated = owner.string("type")?.contains("hgl::") == true
        owner.rewrite(key, if (generated) naming::shown else naming::shownQualified)
        owner.rewrite("type", naming::shown)
    }

    private fun JsonObject.string(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asString
    private fun JsonObject.rewrite(key: String, change: (String) -> String) { string(key)?.let { addProperty(key, change(it)) } }
    private fun JsonObject.objects(key: String) = getAsJsonArray(key)?.map { it.asJsonObject }.orEmpty()

    private companion object {
        val NAME = Regex("""[A-Za-z_]\w*""")
        val LITERAL = Regex(
            """-?(?:0[xX][0-9a-fA-F]+|0[bB][01]+|(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?)[uUlLfF]*""" +
                """|true|false|nullptr|'(?:\\.|[^'\\])+'|"(?:\\.|[^"\\])*"""")
        val MEMBER_PATH = Regex("""(?:[A-Za-z_]\w*(?:\s*\[\s*\d+\s*])*\s*(?:\.|->|::)\s*)+$""")
    }
}
