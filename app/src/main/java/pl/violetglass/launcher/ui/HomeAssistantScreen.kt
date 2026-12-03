package pl.violetglass.launcher.ui

import android.content.Intent
import android.os.Build
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import pl.violetglass.launcher.R
import pl.violetglass.launcher.ha.*
import pl.violetglass.launcher.settings.GlassTarget

@Composable
fun HomeAssistantScreen(settings: HaSettings, onHome: () -> Unit, onSettings: () -> Unit, active: Boolean = true, refreshKey: Int = 0) {
    val context = LocalContext.current
    val network by remember(context) { context.dashboardNetworks() }.collectAsStateWithLifecycle(initialValue = null)
    val target = HaUrls.target(settings, network?.ssid)
    var external by remember { mutableStateOf<String?>(null) }
    var view by remember { mutableStateOf<HaWebView?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val localPermission = "android.permission.ACCESS_LOCAL_NETWORK"
    val host = runCatching { java.net.URI(target ?: "").host }.getOrNull().orEmpty().removeSurrounding("[", "]")
    val needsLan = Build.VERSION.SDK_INT >= 37 && host !in listOf("127.0.0.1", "localhost", "::1") &&
        (HaUrls.useLocal(settings, network?.ssid) || HaUrls.privateHost(host))
    var lanGranted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, localPermission) == PackageManager.PERMISSION_GRANTED) }
    val mayLoad = target != null && (!needsLan || lanGranted)
    var networkReady by remember(target, network, mayLoad, refreshKey) { mutableStateOf(false) }
    var generation by remember(target, network, refreshKey, lanGranted) { mutableIntStateOf(0) }
    val failure = remember(target, network, refreshKey, lanGranted, generation) { mutableStateOf<HaFailure?>(null) }
    val error = failure.value
    LaunchedEffect(target, network, mayLoad, refreshKey) {
        if (target == null || !mayLoad || network == null) return@LaunchedEffect
        // Android can report Wi-Fi before HA is reachable on the new route.
        // Give the route time to settle before the WebView starts its session.
        delay(700)
        repeat(3) { attempt ->
            if (checkDashboard(target) != HaReachability.UNREACHABLE || attempt == 2) {
                networkReady = true
                return@LaunchedEffect
            }
            delay(1_000)
        }
    }
    DisposableEffect(lifecycle, context) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME)
            lanGranted = ContextCompat.checkSelfPermission(context, localPermission) == PackageManager.PERMISSION_GRANTED }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    BackHandler(enabled = active) { onHome() }
    LaunchedEffect(target, network, failure, error, active, lifecycle) {
        if (target != null && active && error == HaFailure.CONNECTION && (!needsLan || lanGranted)) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var interval = 2_000L
                while (failure.value == HaFailure.CONNECTION) {
                    delay(interval)
                    if (checkDashboard(target) == HaReachability.RESPONDING) {
                        generation++
                        break
                    }
                    interval = (interval * 2).coerceAtMost(10_000L)
                }
            }
        }
    }
    DisposableEffect(view, lifecycle, active) {
        val current = view
        if (!active) current?.onPause()
        else if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) { current?.resumeTimers(); current?.resumePage(); current?.onResume() }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) { current?.onPause(); current?.pauseTimers() }
            if (event == Lifecycle.Event.ON_START && active) { current?.resumeTimers(); current?.resumePage(); current?.onResume() }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    Surface(Modifier.fillMaxSize().testTag("haScreen"), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
            when {
                network == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                target == null -> Column(Modifier.padding(24.dp)) {
                    Text(stringResource(R.string.ha_invalid)); Text(stringResource(R.string.ha_settings_path))
                }
                needsLan && !lanGranted -> Column(Modifier.padding(24.dp).verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.ha_lan_hint))
                    Text(stringResource(R.string.ha_settings_path))
                }
                !networkReady -> LinearProgressIndicator(Modifier.fillMaxWidth())
                error != null -> Column(Modifier.padding(24.dp).verticalScroll(rememberScrollState())) {
                    Text(stringResource(when(error) {
                        HaFailure.CERTIFICATE -> R.string.ha_certificate_error
                        HaFailure.RENDERER -> R.string.ha_renderer_error
                        HaFailure.ADDRESS -> R.string.ha_invalid
                        HaFailure.SERVER -> R.string.ha_server_error
                        else -> R.string.ha_connection_error
                    }), modifier = Modifier.testTag("haError"))
                    Text(stringResource(R.string.ha_settings_path))
                    TextButton(onClick = { generation++ }) { Text(stringResource(R.string.ha_refresh)) }
                }
                else -> key(target, network, refreshKey, generation) {
                    AndroidView(factory = { nativeContext -> HaWebView(nativeContext, HaUrls.trustedOrigins(settings),
                        loading = {}, failure = { failure.value = it }, external = { external = it }).also {
                        view = it
                        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) { it.open(target); if(!active) it.onPause() }
                        else { it.resumeUrl = target; it.suspendPage() }
                    } }, modifier = Modifier.weight(1f).fillMaxWidth().testTag("haWebView"),
                        onReset = null, onRelease = { it.release(); if (view === it) view = null })
                }
            }
        }
    }
    external?.let { value ->
        GlassAlertDialog(onDismissRequest = { external = null }, title = { Text(stringResource(R.string.ha_external_title)) },
            text = { Text(stringResource(R.string.ha_external_hint, runCatching { java.net.URI(value).host }.getOrNull() ?: stringResource(R.string.ha_external_app))) },
            confirmButton = { TextButton(onClick = {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, value.toUri()).apply {
                    if(value.startsWith("http")) addCategory(Intent.CATEGORY_BROWSABLE)
                }) }.onFailure { android.widget.Toast.makeText(context, R.string.ha_external_missing, android.widget.Toast.LENGTH_LONG).show() }
                external = null
            }) { Text(stringResource(R.string.ha_browser)) } },
            dismissButton = { TextButton(onClick = { external = null }) { Text(stringResource(R.string.cancel)) } })
    }
}

@Composable
fun HaSettingsControls(settings: HaSettings, onSave: (HaSettings) -> Unit) {
    val context = LocalContext.current
    val localPermission = "android.permission.ACCESS_LOCAL_NETWORK"
    var lanGranted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, localPermission) == PackageManager.PERMISSION_GRANTED) }
    val lanRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { lanGranted = it }
    var local by remember(settings) { mutableStateOf(settings.localUrl) }
    var remote by remember(settings) { mutableStateOf(settings.remoteUrl) }
    var path by remember(settings) { mutableStateOf(settings.dashboardPath) }
    val wifiFields = remember(settings.homeWifiNetworks) {
        mutableStateListOf<Pair<Int, String>>().apply {
            addAll(settings.homeWifiNetworks.sorted().ifEmpty { listOf("") }.mapIndexed { index, name -> index to name })
        }
    }
    val location = android.Manifest.permission.ACCESS_FINE_LOCATION
    var enableAutoOnGrant by remember { mutableStateOf(false) }
    var locationGranted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, location) == PackageManager.PERMISSION_GRANTED) }
    val network by remember(context, locationGranted) { context.dashboardNetworks() }.collectAsStateWithLifecycle(initialValue = null)
    var wifiHint by remember { mutableStateOf(false) }
    val currentSave by rememberUpdatedState(onSave)
    val currentSettings by rememberUpdatedState(settings)
    val locationRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        locationGranted = it[location] == true
        if (locationGranted && enableAutoOnGrant) currentSave(currentSettings.copy(connection = HaConnection.AUTO))
        else wifiHint = true
    }
    var invalid by remember { mutableStateOf(false) }
    var forget by remember { mutableStateOf(false) }
    var forgotten by remember { mutableStateOf(false) }
    Toggle(stringResource(R.string.ha_enabled), settings.enabled, "haEnabled") { onSave(settings.copy(enabled = it)) }
    val selectedLocal = if (settings.enabled && (settings.connection != HaConnection.AUTO || network != null))
        HaUrls.useLocal(settings, network?.ssid) else null
    val status = dashboardStatus(settings, network, selectedLocal)
    val route = selectedLocal?.let { stringResource(if (it) R.string.ha_status_local else R.string.ha_status_remote) }
    val statusLabel = stringResource(status)
    StatusDot(dashboardStatusColor(status), if (route == null) statusLabel
        else stringResource(R.string.ha_status_summary, route, statusLabel), Modifier.testTag("haConnectionStatus"))
    val ssid = network?.ssid
    Text(when {
        ssid != null -> stringResource(R.string.ha_wifi_current, ssid)
        network == null -> stringResource(R.string.ha_wifi_detecting)
        network?.wifi == true -> stringResource(R.string.ha_wifi_unknown)
        else -> stringResource(R.string.ha_wifi_disconnected)
    })
    if (network?.wifi == true && ssid == null && !locationGranted) {
        TextButton(onClick = {
            enableAutoOnGrant = false
            locationRequest.launch(arrayOf(android.Manifest.permission.ACCESS_COARSE_LOCATION, location))
        }) { Text(stringResource(R.string.ha_wifi_allow_name)) }
    }
    Text(stringResource(R.string.ha_hint), style = MaterialTheme.typography.bodySmall)
    if(Build.VERSION.SDK_INT >= 37 && !lanGranted) {
        TextButton(onClick = { lanRequest.launch(localPermission) }, modifier = Modifier.testTag("haLanPermission")) { Text(stringResource(R.string.ha_lan_allow)) }
        TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())) }) { Text(stringResource(R.string.ha_lan_settings)) }
    }
    OutlinedTextField(local, { local = it }, label = { Text(stringResource(R.string.ha_local)) },
        trailingIcon = { DashboardAddressDot(selectedLocal == true && local == settings.localUrl, status) },
        singleLine = true, modifier = Modifier.fillMaxWidth().testTag("haLocal"))
    OutlinedTextField(remote, { remote = it }, label = { Text(stringResource(R.string.ha_remote)) },
        trailingIcon = { DashboardAddressDot(selectedLocal == false && remote == settings.remoteUrl, status) },
        singleLine = true, modifier = Modifier.fillMaxWidth().testTag("haRemote"))
    OutlinedTextField(path, { path = it }, label = { Text(stringResource(R.string.ha_path)) }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("haPath"))
    Text(stringResource(R.string.ha_wifi_ssid), style = MaterialTheme.typography.titleSmall)
    wifiFields.forEachIndexed { index, (id, name) ->
        key(id) {
            val current = ssid != null && name == ssid
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(name, { wifiFields[index] = id to it },
                    label = { Text(stringResource(R.string.ha_wifi_entry, index + 1)) },
                    supportingText = if (current) { { StatusDot(Color(0xFF2EAA65), stringResource(R.string.ha_wifi_active)) } } else null,
                    singleLine = true, modifier = Modifier.weight(1f).testTag("haWifiField:$id"))
                TextButton(onClick = { wifiFields.removeAt(index) }) { Text(stringResource(R.string.remove)) }
            }
        }
    }
    TextButton(onClick = { wifiFields.add(((wifiFields.lastOrNull()?.first ?: -1) + 1) to "") },
        modifier = Modifier.testTag("haAddWifi")) {
        Text(stringResource(R.string.ha_wifi_add))
    }
    if (invalid) Text(stringResource(R.string.ha_invalid), color = MaterialTheme.colorScheme.error)
    Button(onClick = {
        invalid = HaUrls.endpoint(local, false) == null || remote.isNotBlank() && HaUrls.endpoint(remote, true) == null || HaUrls.path(path) == null
        val networks = wifiFields.map { it.second }.filter(String::isNotBlank).toSet()
        if (settings.connection == HaConnection.AUTO && (networks.isEmpty() || remote.isBlank())) invalid = true
        if (!invalid) onSave(settings.copy(localUrl = local.trim().trimEnd('/'), remoteUrl = remote.trim().trimEnd('/'),
            dashboardPath = HaUrls.path(path)!!, homeWifiNetworks = networks))
    }, modifier = Modifier.testTag("haSave")) { Text(stringResource(R.string.save)) }
    HaConnection.entries.forEach { mode ->
        val label = when(mode) { HaConnection.LOCAL -> R.string.ha_use_local; HaConnection.REMOTE -> R.string.ha_use_remote; HaConnection.AUTO -> R.string.ha_wifi_auto }
        RadioRow(stringResource(label), settings.connection == mode, "haConnection:${mode.name}") {
            if (mode == HaConnection.AUTO) {
                wifiHint = true
                if (settings.homeWifiNetworks.isNotEmpty() && HaUrls.endpoint(settings.remoteUrl, true) != null) {
                    if (ContextCompat.checkSelfPermission(context, location) == PackageManager.PERMISSION_GRANTED) onSave(settings.copy(connection = mode))
                    else {
                        enableAutoOnGrant = true
                        locationRequest.launch(arrayOf(android.Manifest.permission.ACCESS_COARSE_LOCATION, location))
                    }
                }
            } else if (mode == HaConnection.LOCAL || HaUrls.endpoint(settings.remoteUrl, true) != null) onSave(settings.copy(connection = mode)) else invalid = true
        }
    }
    if (wifiHint || settings.connection == HaConnection.AUTO) Text(stringResource(R.string.ha_wifi_hint))
    Text(stringResource(R.string.ha_http_hint), style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = { forget = true }, modifier = Modifier.testTag("haForget")) { Text(stringResource(R.string.ha_forget)) }
    if (forgotten) Text(stringResource(R.string.ha_forgotten))
    if (forget) GlassAlertDialog(onDismissRequest = { forget = false }, title = { Text(stringResource(R.string.ha_forget)) },
        text = { Text(stringResource(R.string.ha_forget_hint)) }, confirmButton = {
            TextButton(onClick = {
                CookieManager.getInstance().removeAllCookies { CookieManager.getInstance().flush(); WebStorage.getInstance().deleteAllData(); forgotten = true }
                forget = false
            }, modifier = Modifier.testTag("haConfirmForget")) { Text(stringResource(R.string.remove)) }
        }, dismissButton = { TextButton(onClick = { forget = false }) { Text(stringResource(R.string.cancel)) } })
}

@Composable
private fun dashboardStatus(settings: HaSettings, network: DashboardNetwork?, selectedLocal: Boolean?): Int {
    if (!settings.enabled) return R.string.ha_status_disabled
    if (selectedLocal == null) return R.string.ha_status_checking
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val target = HaUrls.target(settings, network?.ssid) ?: return R.string.ha_status_no_address
    val phase = remember(target, network) { mutableStateOf(HaReachability.CHECKING) }
    LaunchedEffect(target, network, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                phase.value = checkDashboard(target)
                delay(10_000)
            }
        }
    }
    return when (phase.value) {
        HaReachability.CHECKING -> R.string.ha_status_checking
        HaReachability.RESPONDING -> R.string.ha_status_responding
        HaReachability.HTTP_ERROR -> R.string.ha_server_error
        HaReachability.UNREACHABLE -> R.string.ha_status_unreachable
    }
}

@Composable
private fun dashboardStatusColor(status: Int) = when (status) {
    R.string.ha_status_checking -> Color(0xFFDA8B17)
    R.string.ha_status_disabled, R.string.ha_status_inactive -> MaterialTheme.colorScheme.outlineVariant
    R.string.ha_status_responding -> Color(0xFF2EAA65)
    else -> MaterialTheme.colorScheme.error
}

@Composable
private fun DashboardAddressDot(selected: Boolean, status: Int) {
    val indicator = if (selected) status else R.string.ha_status_inactive
    val label = stringResource(indicator)
    Box(Modifier.size(13.dp).background(dashboardStatusColor(indicator), CircleShape)
        .semantics { contentDescription = label })
}

@Composable
private fun StatusDot(color: Color, label: String, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(9.dp).background(color, CircleShape))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}
