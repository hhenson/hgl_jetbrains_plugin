package io.github.hhenson.hgl.debug

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.platform.dap.connection.DebugAdapterHandle
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/** The adapter's streams with every protocol message passed through [HglDapTranslator]. */
internal class HglDebugAdapterHandle(private val adapter: DebugAdapterHandle, naming: HglNaming) : DebugAdapterHandle {
    private val translator = HglDapTranslator(naming)
    private val source = adapter.input
    private val sink = adapter.output

    override val input: InputStream = object : InputStream() {
        private var message = ByteArray(0)
        private var position = 0

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            while (position == message.size) {
                val routed = translator.fromAdapter(DapFraming.read(source) ?: return -1)
                routed.toAdapter?.let(::send)
                message = routed.toIde?.let(DapFraming::frame) ?: ByteArray(0)
                position = 0
            }
            val count = minOf(length, message.size - position)
            message.copyInto(bytes, offset, position, position + count)
            position += count
            return count
        }

        override fun available() = message.size - position + source.available()
        override fun close() = source.close()
    }

    override val output: OutputStream = object : OutputStream() {
        private val written = ByteArrayOutputStream()

        override fun write(byte: Int) = write(byteArrayOf(byte.toByte()), 0, 1)

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            written.write(bytes, offset, length)
            var rest = written.toByteArray().inputStream()
            var consumed = false
            while (true) {
                rest.mark(0)
                val message = DapFraming.read(rest) ?: break
                consumed = true
                send(translator.fromIde(message))
            }
            if (consumed) {
                rest.reset()
                written.reset()
                rest.transferTo(written)
            }
        }

        override fun flush() = sink.flush()
        override fun close() = sink.close()
    }

    // The IDE's requests and the translator's retries share the adapter's input.
    private fun send(message: JsonObject) = synchronized(sink) {
        sink.write(DapFraming.frame(message))
        sink.flush()
    }

    override suspend fun disconnect() = adapter.disconnect()
}

/** The Debug Adapter Protocol's `Content-Length` framing. */
internal object DapFraming {
    private val GSON = GsonBuilder().disableHtmlEscaping().serializeNulls().create()
    private val LENGTH = Regex("""(?im)^Content-Length:\s*(\d{1,9})\s*$""")

    fun frame(message: JsonObject): ByteArray {
        val body = GSON.toJson(message).toByteArray()
        return "Content-Length: ${body.size}\r\n\r\n".toByteArray() + body
    }

    /** The next message, or null if the stream ends before a whole one. */
    fun read(stream: InputStream): JsonObject? {
        val header = StringBuilder()
        while (!header.endsWith("\r\n\r\n")) {
            val byte = stream.read()
            if (byte < 0) return null
            header.append(byte.toChar())
        }
        val length = checkNotNull(LENGTH.find(header)) { "A debug adapter message has no length" }.groupValues[1].toInt()
        val body = stream.readNBytes(length)
        return if (body.size < length) null else JsonParser.parseString(body.decodeToString()).asJsonObject
    }
}
