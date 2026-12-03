package pl.violetglass.launcher.assist

import android.annotation.SuppressLint
import android.content.Context
import android.media.*
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.net.*
import java.util.Collections
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicLong

internal enum class AssistPhase { OFF, CONNECT, WAIT, LISTEN, THINK, SPEAK, ERROR }
internal val assistPhase = MutableStateFlow(AssistPhase.OFF)
internal val activeAssistPhases = setOf(AssistPhase.LISTEN, AssistPhase.THINK, AssistPhase.SPEAK)

private class Playback(data: JSONObject) : AutoCloseable {
    private val rate = data.getInt("rate").also { require(it in 8000..96000) }
    private val channels = data.getInt("channels").also { require(it in 1..2 && data.getInt("width") == 2) }
    private val mask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
    private val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(mask).build())
        .setBufferSizeInBytes(AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(rate / 4))
        .build()
    private var bytes = 0L
    init { track.setStartThresholdInFrames(1); track.play() }
    suspend fun write(audio: ByteArray, interrupted: () -> Boolean) {
        var offset = 0
        while (offset < audio.size && !interrupted()) {
            val written = track.write(audio, offset, audio.size - offset, AudioTrack.WRITE_NON_BLOCKING)
            check(written >= 0)
            if (written == 0) delay(5)
            offset += written
            bytes += written
        }
    }
    suspend fun drain(interrupted: () -> Boolean) {
        val frames = bytes / (2 * channels)
        val deadline = SystemClock.elapsedRealtime() + 2500
        while (!interrupted() && track.playbackHeadPosition.toLong() < frames &&
            SystemClock.elapsedRealtime() < deadline) delay(10)
        check(interrupted() || track.playbackHeadPosition.toLong() >= frames)
    }
    override fun close() {
        try {
            track.pause()
            track.flush()
        } finally {
            track.release()
        }
    }
}

internal fun interface FrameReader {
    fun read(recorder: AudioRecord, frame: ByteArray, offset: Int): Int
}
internal val microphoneFrames = FrameReader { recorder, frame, offset ->
    recorder.read(frame, offset, frame.size - offset)
}
internal class AssistEngine(private val context: Context, private val host: String,
                            private val frames: FrameReader, private val wakeWord: () -> String?) : AutoCloseable {
    private val server = ServerSocket()
    private val clients = Collections.synchronizedSet(mutableSetOf<Socket>())
    private val active = AtomicReference<Wyoming?>()
    private val interrupted = AtomicReference<Wyoming?>()
    private val tapRequest = AtomicReference<Wyoming?>()
    private val pendingTap = AtomicLong(0)
    fun interruptConversation() {
        val wire = active.get() ?: return
        synchronized(this) {
            if (active.get() !== wire || assistPhase.value !in activeAssistPhases ||
                !interrupted.compareAndSet(null, wire)) return
            // End this pipeline, including any late response. HA reconnects the satellite.
            wire.socket.close()
        }
    }
    fun requestConversation(waitForConnection: Boolean = false): Boolean {
        val wire = active.get()
        if (wire == null && waitForConnection && !closed) {
            pendingTap.set(SystemClock.elapsedRealtime() + 15_000)
            return true
        }
        if (wire == null) return false
        if (closed || assistPhase.value != AssistPhase.WAIT || !tapRequest.compareAndSet(null, wire)) return false
        if (active.get() === wire && !closed) return true
        tapRequest.compareAndSet(wire, null)
        return false
    }
    @Volatile private var closed = false
    @Volatile private var since = 0L
    private fun phase(value: AssistPhase) {
        since = SystemClock.elapsedRealtime()
        if (value == AssistPhase.WAIT) tapRequest.set(null)
        assistPhase.value = value
    }

    suspend fun run(): Unit = coroutineScope {
        server.reuseAddress = true
        server.bind(InetSocketAddress(10700), 4)
        phase(AssistPhase.CONNECT)
        while (isActive && !closed) {
            val socket = server.accept()
            val ip = socket.inetAddress
            val local = ip.isSiteLocalAddress || ip.isLoopbackAddress || ip.isLinkLocalAddress ||
                (ip is Inet6Address && (ip.address[0].toInt() and 0xfe) == 0xfc)
            if (!local || !runCatching { ip in InetAddress.getAllByName(host) }.getOrDefault(false) || clients.size >= 4) {
                socket.close()
                continue
            }
            clients.add(socket)
            launch {
                try { socket.use { serve(it) } }
                catch (e: Exception) { if (isActive && !closed) android.util.Log.d("VioletAssist", "Wyoming connection ended", e) }
                finally { clients.remove(socket) }
            }
        }
    }

    private suspend fun serve(socket: Socket): Unit = coroutineScope {
        socket.soTimeout = 90000
        socket.tcpNoDelay = true
        val wire = Wyoming(socket)
        var capture: Job? = null
        var playback: Playback? = null
        try {
            while (isActive && !closed && interrupted.get() !== wire) {
                val event = wire.next()
                when (event.type) {
                    "describe" -> wire.send("info", satelliteInfo)
                    "ping" -> wire.send("pong", event.data)
                    "run-satellite" -> if (active.get() !== wire) {
                        // HA retries closed connections. Keeping this socket open would
                        // answer pings without ever starting the microphone.
                        if (!active.compareAndSet(null, wire)) break
                        phase(AssistPhase.WAIT)
                        if (pendingTap.getAndSet(0) > SystemClock.elapsedRealtime()) tapRequest.compareAndSet(null, wire)
                        capture = launch {
                            try { microphone(wire) }
                            catch (e: Exception) {
                                if (isActive && !closed && interrupted.get() !== wire) {
                                    android.util.Log.w("VioletAssist", "Microphone unavailable", e)
                                    phase(AssistPhase.ERROR)
                                }
                            } finally { socket.close() }
                        }
                    }
                    "pause-satellite" -> break
                    else -> if (active.get() === wire && interrupted.get() !== wire) when (event.type) {
                        "voice-stopped", "transcript" -> synchronized(this@AssistEngine) {
                            if (assistPhase.value == AssistPhase.LISTEN) phase(AssistPhase.THINK)
                        }
                        "audio-start" -> synchronized(this@AssistEngine) {
                            if (interrupted.get() === wire) return@synchronized
                            phase(AssistPhase.SPEAK)
                            playback?.close()
                            playback = Playback(event.data)
                        }
                        "audio-chunk" -> playback?.write(event.payload) { interrupted.get() === wire }
                        "audio-stop" -> if (playback != null) {
                            playback?.drain { interrupted.get() === wire }
                            playback?.close()
                            playback = null
                            synchronized(this@AssistEngine) {
                                if (interrupted.get() !== wire) {
                                    wire.send("played")
                                    phase(AssistPhase.WAIT)
                                }
                            }
                        }
                        "error" -> synchronized(this@AssistEngine) {
                            if (interrupted.get() !== wire) phase(AssistPhase.WAIT)
                        }
                    }
                }
            }
        } finally {
            socket.close()
            withContext(NonCancellable) {
                try {
                    capture?.cancelAndJoin()
                    playback?.close()
                } finally {
                    synchronized(this@AssistEngine) {
                        if (active.get() === wire) {
                            tapRequest.compareAndSet(wire, null)
                            active.compareAndSet(wire, null)
                            if (!closed && assistPhase.value != AssistPhase.ERROR) phase(AssistPhase.CONNECT)
                        }
                        interrupted.compareAndSet(wire, null)
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openMicrophone(): AudioRecord {
        val minimum = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0)
        val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(3200, minimum))
        try {
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            return recorder
        } catch (e: Exception) {
            recorder.release()
            throw e
        }
    }

    private suspend fun microphone(wire: Wyoming) {
        var recorder: AudioRecord? = null
        var detector: AssistWakeDetector? = null
        var detectorWord: String? = null
        val beep = ToneGenerator(AudioManager.STREAM_MUSIC, 70)
        try {
            val frame = ByteArray(320)
            val packet = ByteArray(1280)
            var buffered = 0
            while (currentCoroutineContext().isActive && !closed && interrupted.get() !== wire) {
                val word = wakeWord()
                if (word != detectorWord) {
                    detector?.close()
                    detector = null
                    detector = word?.let {
                        if (it.startsWith(spokenPhrasePrefix))
                            PolishWakeDetector(context, it.removePrefix(spokenPhrasePrefix))
                        else WakeDetector(context, it)
                    }
                    detectorWord = word
                }
                if (word == null && assistPhase.value != AssistPhase.LISTEN && tapRequest.get() !== wire) {
                    recorder?.release()
                    recorder = null
                    if (assistPhase.value == AssistPhase.THINK && SystemClock.elapsedRealtime() - since > 45_000)
                        wire.socket.close()
                    delay(40)
                    continue
                }
                val input = recorder ?: openMicrophone().also { recorder = it }
                var count = 0
                while (count < frame.size) {
                    val n = frames.read(input, frame, count)
                    check(n > 0)
                    count += n
                }
                synchronized(this) {
                    if (interrupted.get() === wire) return@synchronized
                    val elapsed = SystemClock.elapsedRealtime() - since
                    when (assistPhase.value) {
                        AssistPhase.WAIT -> {
                            val tapped = tapRequest.compareAndSet(wire, null)
                            if (!tapped && (elapsed <= 650 || detector?.detects(frame) != true)) return@synchronized
                            detector?.reset()
                            buffered = 0
                            beep.startTone(ToneGenerator.TONE_PROP_BEEP, 85)
                            if (!tapped) wire.send("detection", fields("name" to checkNotNull(detector).phrase))
                            wire.send("run-pipeline", fields("start_stage" to "asr", "end_stage" to "tts", "restart_on_end" to false))
                            wire.send("audio-start", micFormat)
                            phase(AssistPhase.LISTEN)
                        }
                        AssistPhase.LISTEN -> if (elapsed > 15000) {
                            wire.send("audio-stop")
                            phase(AssistPhase.THINK)
                        } else if (elapsed >= 100) {
                            frame.copyInto(packet, buffered)
                            buffered += frame.size
                            if (buffered == packet.size) { wire.send("audio-chunk", micFormat, packet); buffered = 0 }
                        }
                        AssistPhase.THINK -> if (elapsed > 45000) wire.socket.close()
                        else -> Unit
                    }
                }
            }
        } finally {
            recorder?.release()
            detector?.close()
            beep.release()
        }
    }
    override fun close() {
        closed = true
        tapRequest.set(null)
        pendingTap.set(0)
        server.close()
        synchronized(clients) { clients.forEach { it.close() } }
    }
}
