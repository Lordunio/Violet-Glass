package pl.violetglass.launcher.assist

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

internal const val spokenPhrasePrefix = "phrase:"

internal fun normalizeWakePhrase(phrase: String): String =
    phrase.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}]+"), " ").trim()

internal fun validWakePhrase(phrase: String): Boolean =
    phrase.length in 5..60 && phrase.split(' ').size in 2..5

internal class PolishWakeDetector(context: Context, override val phrase: String) : AssistWakeDetector {
    private val normalizedPhrase = normalizeWakePhrase(phrase)
    private val model = Model(PolishWakeModel.directory(context).absolutePath)
    private val recognizer = try {
        Recognizer(model, 16_000f, JSONArray(listOf(normalizedPhrase, "[unk]")).toString())
    } catch (e: Exception) {
        model.close()
        throw e
    }
    private val batch = ByteArray(320 * 8)
    private var buffered = 0

    override fun detects(bytes: ByteArray): Boolean {
        require(bytes.size == 320)
        bytes.copyInto(batch, buffered)
        buffered += bytes.size
        if (buffered < batch.size) return false
        buffered = 0
        if (!recognizer.acceptWaveForm(batch, batch.size)) return false
        // Check the whole utterance and keep unknown words from matching.
        return JSONObject(recognizer.result).optString("text") == normalizedPhrase
    }

    override fun reset() {
        buffered = 0
        recognizer.reset()
    }

    override fun close() {
        try {
            recognizer.close()
        } finally {
            model.close()
        }
    }
}

internal object PolishWakeModel {
    private const val name = "vosk-model-small-pl-0.22"
    private const val sha256 = "c4cd16498ea544f446f9e9a55cbd602b71cfe5a2b6f2b0834d81e1b6fce15f0d"

    fun directory(context: Context) = File(context.noBackupFilesDir, name)
    fun isInstalled(context: Context) = File(directory(context), "am/final.mdl").isFile

    suspend fun install(context: Context) = withContext(Dispatchers.IO) {
        if (isInstalled(context)) return@withContext
        val target = directory(context)
        val staging = java.nio.file.Files.createTempDirectory(context.noBackupFilesDir.toPath(), "wake-").toFile()
        try {
            val archive = File(staging, "model.zip")
            val digest = MessageDigest.getInstance("SHA-256")
            val connection = URI("https://alphacephei.com/vosk/models/$name.zip").toURL().openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 15_000
                connection.readTimeout = 15_000
                connection.instanceFollowRedirects = false
                check(connection.responseCode == HttpURLConnection.HTTP_OK)
                DigestInputStream(connection.inputStream, digest).use { input ->
                    archive.outputStream().use { output ->
                        val buffer = ByteArray(32 * 1024)
                        var total = 0L
                        while (true) {
                            ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            check(total <= 60_000_000L)
                            output.write(buffer, 0, count)
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }
            check(digest.digest().joinToString("") { "%02x".format(it) } == sha256)
            val unpacked = File(staging, name).canonicalFile
            ZipInputStream(archive.inputStream().buffered()).use { input ->
                while (true) {
                    ensureActive()
                    val entry = input.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val file = File(staging, entry.name).canonicalFile
                    check(file.toPath().startsWith(unpacked.toPath()))
                    file.parentFile?.mkdirs()
                    file.outputStream().use { input.copyTo(it) }
                }
            }
            Model(unpacked.absolutePath).close()
            if (!isInstalled(context)) java.nio.file.Files.move(unpacked.toPath(), target.toPath())
        } finally {
            staging.deleteRecursively()
        }
    }
}
