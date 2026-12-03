package pl.violetglass.launcher.assist

import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.*
import pl.violetglass.launcher.R
import pl.violetglass.launcher.ha.HaSettings
import pl.violetglass.launcher.ha.HaUrls
import pl.violetglass.launcher.pet.PetAppearance
import pl.violetglass.launcher.pet.PetUiState
import pl.violetglass.launcher.pet.drawCharacter
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@Composable
internal fun rememberAssistPetAction(settings: HaSettings): () -> Unit {
    val context = LocalContext.current
    val phase by assistPhase.collectAsStateWithLifecycle()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (voicePermissions().all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED })
            context.resumeAssist(tap = true)
        else android.widget.Toast.makeText(context, R.string.assist_permission, android.widget.Toast.LENGTH_SHORT).show()
    }
    return {
        context.configurePetAssist(settings, true)
        if (HaUrls.endpoint(settings.localUrl, false) == null) {
            android.widget.Toast.makeText(context, R.string.assist_permission, android.widget.Toast.LENGTH_SHORT).show()
        } else if (voicePermissions().any { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) {
            permission.launch(voicePermissions())
        } else if (!AssistService.requestConversation()) {
            if (phase in listOf(AssistPhase.OFF, AssistPhase.CONNECT, AssistPhase.ERROR)) context.resumeAssist(tap = true)
            val message = if (phase == AssistPhase.OFF) R.string.assist_connect else phase.label
            android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}

private val AssistPhase.label get() = when (this) {
    AssistPhase.WAIT -> R.string.assist_wait
    AssistPhase.LISTEN -> R.string.assist_listen
    AssistPhase.THINK -> R.string.assist_think
    AssistPhase.SPEAK -> R.string.assist_speak
    AssistPhase.CONNECT -> R.string.assist_connect
    AssistPhase.ERROR -> R.string.assist_error
    AssistPhase.OFF -> R.string.assist_off
}

@Composable
internal fun AssistPetButton(appearance: PetAppearance, modifier: Modifier = Modifier) {
    val talk = rememberAssistPetAction(pl.violetglass.launcher.ui.LocalLauncherPreferences.current.ha)
    val label = stringResource(R.string.pet_talk_mode)
    Surface(modifier, shape = MaterialTheme.shapes.large, tonalElevation = 4.dp) {
        Box(Modifier.size(52.dp).testTag("assistPet").semantics { contentDescription = label }
            .clickable(role = Role.Button, onClickLabel = label, onClick = talk), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(37.dp)) {
                drawCharacter(PetUiState(ready = true, visible = true, appearance = appearance,
                    feet = Offset(size.width / 2, size.height), sizePx = size.minDimension))
            }
        }
    }
}

@Composable internal fun AssistFox() {
    val phase by assistPhase.collectAsStateWithLifecycle()
    if (phase !in activeAssistPhases) return
    val scope = rememberCoroutineScope()
    val stop = stringResource(R.string.assist_interrupt)
    val pulse by rememberInfiniteTransition(label = "fox").animateFloat(
        initialValue = 0.92f, targetValue = 1.08f, animationSpec = infiniteRepeatable(tween(450), RepeatMode.Reverse), label = "pulse")
    Box(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp), contentAlignment = Alignment.TopCenter) {
        Surface(shape = MaterialTheme.shapes.large, tonalElevation = 5.dp) {
            Row(
                Modifier.testTag("assistInterrupt")
                    .clickable(role = Role.Button, onClickLabel = stop) {
                        scope.launch(Dispatchers.IO) { AssistService.interruptConversation() }
                    }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Canvas(Modifier.size(30.dp).scale(pulse)) {
                    drawCharacter(PetUiState(ready = true, visible = true, appearance = PetAppearance.PIXEL_FOX,
                        feet = Offset(size.width / 2, size.height), sizePx = size.minDimension))
                }
                Spacer(Modifier.width(7.dp))
                Text(stringResource(phase.label))
                Spacer(Modifier.width(10.dp))
                Text("×", style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

@Composable internal fun AssistControls(settings: HaSettings) {
    val ctx = LocalContext.current
    val prefs = remember(ctx) { ctx.voicePrefs() }
    var enabled by remember { mutableStateOf(prefs.getBoolean("enabled", false)) }
    var word by remember { mutableStateOf(prefs.getString("word", "hey_jarvis")) }
    var phrase by rememberSaveable { mutableStateOf(prefs.getString("spoken_phrase", "").orEmpty()) }
    var configuring by remember { mutableStateOf(false) }
    val editable = !enabled && !configuring
    val host = HaUrls.endpoint(settings.localUrl, false)?.host
    var error by remember { mutableIntStateOf(0) }
    val phase by assistPhase.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    fun disable() {
        prefs.edit().putBoolean("enabled", false).apply()
        enabled = false
        if (!prefs.getBoolean("tap_enabled", false)) ctx.stopService(Intent(ctx, AssistService::class.java))
    }
    fun enable() {
        if (word == "spoken_phrase" && !PolishWakeModel.isInstalled(ctx)) {
            error = R.string.assist_phrase_download_error
            return
        }
        if (host == null || !voicePermissions().all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            error = R.string.assist_permission
            return
        }
        error = 0
        prefs.edit().putString("host", host).putBoolean("enabled", true).apply()
        enabled = true
        ctx.resumeAssist()
    }
    LaunchedEffect(host) { if (enabled && prefs.getString("host", "") != host) disable() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { enable() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            configuring = true
            val success = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = ctx.contentResolver.openInputStream(uri)!!.use { input ->
                        val output = java.io.ByteArrayOutputStream()
                        val chunk = ByteArray(8192)
                        while (true) {
                            val count = input.read(chunk)
                            if (count < 0) break
                            require(output.size() + count <= 2_000_000)
                            output.write(chunk, 0, count)
                        }
                        output.toByteArray()
                    }
                    require(bytes.size in 8..2_000_000)
                    val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() }
                    MicroWakeWordModel("custom", buffer, .97f, 5).use { model -> repeat(32) { model.processAudioFeatures(FloatArray(40)) } }
                    val target = File(ctx.filesDir, "assist-custom.tflite")
                    val temp = File.createTempFile("wake", ".tmp", ctx.filesDir)
                    try { temp.writeBytes(bytes); java.nio.file.Files.move(temp.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
                    finally { temp.delete() }
                }.isSuccess
            }
            if (success) { word = "custom"; prefs.edit().putString("word", word).apply(); error = 0 }
            else error = R.string.assist_model_error
            configuring = false
        }
    }
    HorizontalDivider()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.assist_title), Modifier.weight(1f))
        Switch(checked = enabled, enabled = !configuring, onCheckedChange = { on ->
            if (!on) disable()
            else if (voicePermissions().all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) enable()
            else permission.launch(voicePermissions())
        })
    }
    Text(stringResource(R.string.assist_setup))
    Text(stringResource(if (enabled) phase.label else R.string.assist_off))
    if (error != 0) Text(stringResource(error), color = MaterialTheme.colorScheme.error)
    listOf("hey_jarvis" to "Hey Jarvis", "okay_nabu" to "Okay Nabu").forEach { (id, name) ->
        TextButton(enabled = editable, onClick = { word = id; prefs.edit().putString("word", id).apply(); error = 0 }) {
            Text(if (word == id) "✓ $name" else name)
        }
    }
    val savedPhrase = prefs.getString("spoken_phrase", "").orEmpty()
    OutlinedTextField(
        value = phrase,
        onValueChange = { phrase = it.take(60) },
        modifier = Modifier.fillMaxWidth(),
        enabled = editable,
        singleLine = true,
        label = { Text(stringResource(R.string.assist_phrase_label)) },
        placeholder = { Text(stringResource(R.string.assist_phrase_example)) },
        supportingText = { Text(stringResource(R.string.assist_phrase_hint)) },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    )
    if (word == "spoken_phrase") Text(stringResource(R.string.assist_phrase_selected, savedPhrase))
    val normalized = normalizeWakePhrase(phrase)
    if (configuring) LinearProgressIndicator(Modifier.fillMaxWidth())
    TextButton(enabled = editable && validWakePhrase(normalized) &&
        (word != "spoken_phrase" || savedPhrase != normalized || !PolishWakeModel.isInstalled(ctx)),
        onClick = {
            configuring = true
            error = 0
            scope.launch {
                try {
                    PolishWakeModel.install(ctx)
                    prefs.edit().putString("spoken_phrase", normalized).putString("word", "spoken_phrase").apply()
                    word = "spoken_phrase"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("VioletAssist", "Could not install Polish wake model", e)
                    error = R.string.assist_phrase_download_error
                } finally {
                    configuring = false
                }
            }
        }) {
        Text(stringResource(R.string.assist_phrase_save))
    }
    TextButton(enabled = editable, onClick = { picker.launch(arrayOf("*/*")) }) {
        Text((if (word == "custom") "✓ " else "") + stringResource(R.string.assist_custom))
    }
}
