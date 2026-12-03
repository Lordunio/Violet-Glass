package pl.violetglass.launcher.assist

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.net.Socket

internal fun fields(vararg values: Pair<String, Any>) = JSONObject().apply { values.forEach { put(it.first, it.second) } }
internal val micFormat get() = fields("rate" to 16000, "width" to 2, "channels" to 1)
internal data class Event(val type: String, val data: JSONObject, val payload: ByteArray)
internal class Wyoming(val socket: Socket) {
    private val input = DataInputStream(socket.getInputStream().buffered())
    private val output = socket.getOutputStream().buffered()
    fun next(): Event {
        val line = ByteArrayOutputStream()
        while (line.size() < 8192) {
            val byte = input.read()
            if (byte < 0) throw EOFException()
            if (byte == 10) break
            line.write(byte)
        }
        require(line.size() < 8192)
        val header = JSONObject(line.toString("UTF-8"))
        fun bytes(key: String, limit: Int): ByteArray {
            val size = header.optLong(key, 0)
            require(size in 0L..limit.toLong())
            return ByteArray(size.toInt()).also(input::readFully)
        }
        val data = header.optJSONObject("data") ?: JSONObject()
        val extra = bytes("data_length", 65536)
        if (extra.isNotEmpty()) {
            val values = JSONObject(extra.toString(Charsets.UTF_8))
            values.keys().forEach { data.put(it, values.get(it)) }
        }
        return Event(header.getString("type"), data, bytes("payload_length", 262144))
    }
    @Synchronized fun send(type: String, data: JSONObject = JSONObject(), payload: ByteArray? = null) {
        val header = fields("type" to type, "data" to data)
        if (payload != null) header.put("payload_length", payload.size)
        output.write(header.toString().toByteArray())
        output.write(10)
        if (payload != null) output.write(payload)
        output.flush()
    }
}

internal val satelliteInfo get() = fields("satellite" to fields("name" to "Violet Glass", "description" to "Violet Glass Assist",
    "attribution" to fields("name" to "Violet Glass", "url" to "https://github.com/Lordunio"), "installed" to true,
    "version" to "1", "has_vad" to false, "supports_trigger" to false))
