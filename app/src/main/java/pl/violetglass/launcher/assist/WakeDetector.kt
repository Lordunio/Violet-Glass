package pl.violetglass.launcher.assist

import android.content.Context
import com.example.microfeatures.MicroFrontend
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal interface AssistWakeDetector : AutoCloseable {
    val phrase: String
    fun detects(bytes: ByteArray): Boolean
    fun reset() {}
}

internal class WakeDetector(context: Context, id: String) : AssistWakeDetector {
    override val phrase: String
    private val model: MicroWakeWordModel
    private val frontend: MicroFrontend
    private val frame = ByteBuffer.allocateDirect(320).order(ByteOrder.nativeOrder())
    private var refractoryFrames = 0

    init {
        require(id in setOf("hey_jarvis", "okay_nabu", "custom"))
        val custom = id == "custom"
        val bytes = if (custom) File(context.filesDir, "assist-custom.tflite").readBytes()
            else context.assets.open("assist/$id.tflite").use { it.readBytes() }
        val metadata = if (custom) null else JSONObject(context.assets.open("assist/$id.json").bufferedReader().use { it.readText() })
        phrase = metadata?.getString("wake_word") ?: "Custom"
        val settings = metadata?.getJSONObject("micro")
        model = MicroWakeWordModel(id, ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() },
            settings?.getDouble("probability_cutoff")?.toFloat() ?: 0.97f, settings?.getInt("sliding_window_size") ?: 5)
        frontend = MicroFrontend()
    }

    override fun detects(bytes: ByteArray): Boolean {
        require(bytes.size == 320)
        frame.clear()
        frame.put(bytes).rewind()
        val hit = model.processAudioFeatures(frontend.processSamples(frame).features)
        if (refractoryFrames > 0) {
            refractoryFrames--
            return false
        }
        if (hit) refractoryFrames = 90
        return hit
    }

    override fun close() { frontend.close(); model.close() }
}
