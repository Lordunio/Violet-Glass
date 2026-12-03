package pl.violetglass.launcher.assist

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import pl.violetglass.launcher.R
import pl.violetglass.launcher.ha.HaUrls
import pl.violetglass.launcher.ha.HaSettings

internal fun Context.voicePrefs() = getSharedPreferences("ha_assist_satellite", Context.MODE_PRIVATE)
internal fun voicePermissions() = buildList {
    add(Manifest.permission.RECORD_AUDIO)
    if (Build.VERSION.SDK_INT >= 37) add("android.permission.ACCESS_LOCAL_NETWORK")
}.toTypedArray()
internal fun Context.resumeAssist(tap: Boolean = false) {
    val prefs = voicePrefs()
    if ((prefs.getBoolean("enabled", false) || prefs.getBoolean("tap_enabled", false)) &&
        voicePermissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED })
        runCatching { ContextCompat.startForegroundService(this, Intent(this, AssistService::class.java).putExtra("tap", tap)) }
            .onFailure { assistPhase.value = AssistPhase.ERROR }
}
internal fun Context.configurePetAssist(settings: HaSettings, enabled: Boolean) {
    val prefs = voicePrefs()
    val wasEnabled = prefs.getBoolean("tap_enabled", false)
    val host = HaUrls.endpoint(settings.localUrl, false)?.host
    val allowed = enabled && host != null
    val hostChanged = allowed && prefs.getString("host", null) != host
    prefs.edit().putBoolean("tap_enabled", allowed).apply {
        if (allowed) putString("host", host)
    }.apply()
    if (hostChanged || wasEnabled && !allowed && !prefs.getBoolean("enabled", false))
        stopService(Intent(this, AssistService::class.java))
    if (allowed && (!wasEnabled || hostChanged)) resumeAssist()
}
class AssistService : Service() {
    internal companion object {
        @Volatile private var runningEngine: AssistEngine? = null
        fun requestConversation(): Boolean = runningEngine?.requestConversation() == true
        fun interruptConversation() {
            runningEngine?.let { engine -> engine.interruptConversation() }
        }
        @androidx.annotation.VisibleForTesting
        internal var frameReader: FrameReader = microphoneFrames
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var engine: AssistEngine? = null
    private var lock: PowerManager.WakeLock? = null
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = voicePrefs()
        val tapEnabled = prefs.getBoolean("tap_enabled", false)
        if (!prefs.getBoolean("enabled", false) && !tapEnabled) { stopSelf(); return START_NOT_STICKY }
        val tapped = tapEnabled && intent?.getBooleanExtra("tap", false) == true
        if (job?.isActive == true) {
            if (tapped) engine?.requestConversation(waitForConnection = true)
            return START_STICKY
        }
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel("assist", getString(R.string.assist_title), NotificationManager.IMPORTANCE_LOW))
            val note = Notification.Builder(this, "assist").setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(getString(R.string.assist_title)).setContentText(getString(R.string.assist_notification)).setOngoing(true).build()
            startForeground(10700, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VioletGlass:Assist").apply { acquire() }
            val satellite = AssistEngine(this, prefs.getString("host", "").orEmpty(), frameReader, wakeWord = {
                if (!prefs.getBoolean("enabled", false)) null
                else if (prefs.getString("word", null) == "spoken_phrase")
                    spokenPhrasePrefix + prefs.getString("spoken_phrase", "").orEmpty()
                else prefs.getString("word", "hey_jarvis")
            })
            if (tapped) satellite.requestConversation(waitForConnection = true)
            engine = satellite
            runningEngine = satellite
            job = scope.launch {
                try { satellite.run() }
                catch (e: Exception) {
                    if (isActive) { android.util.Log.w("VioletAssist", "Satellite stopped", e); assistPhase.value = AssistPhase.ERROR; stopSelf() }
                }
            }
        } catch (e: Exception) { assistPhase.value = AssistPhase.ERROR; stopSelf(); return START_NOT_STICKY }
        return START_STICKY
    }
    override fun onDestroy() {
        if (runningEngine === engine) runningEngine = null
        scope.cancel()
        engine?.close()
        lock?.let { if (it.isHeld) it.release() }
        if (assistPhase.value != AssistPhase.ERROR || !voicePrefs().getBoolean("enabled", false)) assistPhase.value = AssistPhase.OFF
        super.onDestroy()
    }
}
