package io.github.hhenson.hgl.debug

import com.google.gson.JsonObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Rewrites the debug protocol between the IDE and `lldb-dap`, so that everything the debugger shows and
 * accepts uses HGL names: frames, variables, types, values, expressions, errors and suggestions.
 * The LLDB console (`repl`) is left alone.
 */
internal class HglDapTranslator(private val naming: HglNaming) {
    /** What to pass on: a message for the IDE, or another attempt for the adapter. */
    class Routed(val toIde: JsonObject? = null, val toAdapter: JsonObject? = null)

    private class Request(val ideSeq: Int, val command: String, val arguments: JsonObject, val expression: HglExpression?)

    private val requests = ConcurrentHashMap<Int, Request>()
    private val nativeNames = ConcurrentHashMap<Pair<Int, String>, String>()
    private val retrySeq = AtomicInteger(1 shl 30)
    @Volatile private var columnBase = 1

    fun fromIde(message: JsonObject): JsonObject {
        if (message.string("type") != "request") return message
        val command = message.string("command") ?: return message
        val arguments = message.get("arguments") as? JsonObject ?: return message
        var expression: HglExpression? = null
        when (command) {
            "initialize" -> columnBase = if (arguments.get("columnsStartAt1")?.asBoolean == false) 0 else 1
            "evaluate" -> expression = evaluation(arguments)
            "completions" -> completion(arguments)
            "setVariable" -> arguments.string("name")?.let { name ->
                nativeNames[arguments.get("variablesReference").asInt to name]?.let { arguments.addProperty("name", it) }
            }
        }
        val seq = message.get("seq").asInt
        requests[seq] = Request(seq, command, arguments, expression)
        return message
    }

    private fun evaluation(arguments: JsonObject): HglExpression? {
        val context = arguments.string("context")
        val written = arguments.string("expression") ?: return null
        if (context == "repl") return null
        val expression = HglExpression.of(written, naming)
        arguments.addProperty("expression", expression.native)
        // The adapter's hover only follows variable paths. Anything else without effects is read as a watch.
        if (context == "hover" && !expression.isVariablePath && !expression.mayHaveEffects)
            arguments.addProperty("context", "watch")
        return expression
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
        if (message.string("type") == "event" && message.string("event") == "stopped") nativeNames.clear()
        if (message.string("type") != "response") return Routed(message)
        val request = requests.remove(message.get("request_seq").asInt) ?: return Routed(message)
        message.addProperty("request_seq", request.ideSeq)
        // Console output answers an evaluation that has no translated expression.
        if (request.command == "evaluate" && request.expression == null) return Routed(message)
        val body = message.get("body") as? JsonObject
        if (message.get("success")?.asBoolean == false) {
            if (request.command != "evaluate") return Routed(message)
            val error = body?.get("error") as? JsonObject
            val text = error?.string("format") ?: message.string("message").orEmpty()
            request.expression!!.without(text)?.let { return Routed(toAdapter = retry(request, it)) }
            error?.rewrite("format", naming::shownMessage)
            message.rewrite("message", naming::shownMessage)
        } else if (body != null) when (request.command) {
            "stackTrace" -> body.objects("stackFrames").forEach { it.rewrite("name", naming::shown) }
            "stepInTargets" -> body.objects("targets").forEach { it.rewrite("label", naming::shown) }
            "completions" -> body.objects("targets").forEach { target ->
                listOf("label", "text", "detail").forEach { target.rewrite(it, naming::shown) }
            }
            "variables" -> body.objects("variables").forEach { variable ->
                val native = variable.string("name") ?: return@forEach
                val shown = naming.shown(native)
                val parent = request.arguments.get("variablesReference").asInt
                if (shown != native) nativeNames[parent to shown] = native
                variable.addProperty("name", shown)
                variable.rewrite("evaluateName", naming::shown)
                showValue(variable, "value")
            }
            "evaluate" -> showValue(body, "result")
            "setVariable" -> showValue(body, "value")
        }
        return Routed(message)
    }

    private fun retry(request: Request, expression: HglExpression): JsonObject {
        val seq = retrySeq.incrementAndGet()
        val arguments = request.arguments.deepCopy().apply { addProperty("expression", expression.native) }
        requests[seq] = Request(request.ideSeq, request.command, arguments, expression)
        return JsonObject().apply {
            addProperty("seq", seq)
            addProperty("type", "request")
            addProperty("command", request.command)
            add("arguments", arguments)
        }
    }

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
        val MEMBER_PATH = Regex("""(?:[A-Za-z_]\w*(?:\s*\[\s*\d+\s*])*\s*(?:\.|->|::)\s*)+$""")
    }
}
