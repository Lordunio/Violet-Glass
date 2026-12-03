package pl.violetglass.launcher.ha

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest

internal data class DashboardNetwork(val ssid: String?, val network: Network? = null, val wifi: Boolean = false)

@OptIn(ExperimentalCoroutinesApi::class)
internal fun Context.dashboardNetworks() = callbackFlow {
    val manager = getSystemService(ConnectivityManager::class.java)
    val callback = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            val name = if (wifi)
                (caps.transportInfo as? WifiInfo)?.ssid?.removeSurrounding("\"") else null
            trySend(DashboardNetwork(name.knownSsid(), network, wifi))
        }
        override fun onLost(network: Network) { trySend(DashboardNetwork(null)) }
    }
    manager.registerDefaultNetworkCallback(callback)
    if (manager.activeNetwork == null) trySend(DashboardNetwork(null))
    awaitClose { manager.unregisterNetworkCallback(callback) }
}.distinctUntilChanged().transformLatest { state ->
    if (!state.wifi || state.ssid != null) {
        emit(state)
        return@transformLatest
    }
    // The default-network callback can return redacted Wi-Fi details as the
    // activity comes forward. Re-read the current connection while they are missing.
    while (true) {
        val ssid = readConnectedWifiSsid()
        emit(state.copy(ssid = ssid))
        if (ssid != null) break
        delay(2_000)
    }
}.distinctUntilChanged()

private fun String?.knownSsid() = this?.takeUnless { it.isBlank() || it == WifiManager.UNKNOWN_SSID }

@Suppress("DEPRECATION")
private fun Context.readConnectedWifiSsid(): String? = try {
    applicationContext.getSystemService(WifiManager::class.java)
        ?.connectionInfo?.ssid?.removeSurrounding("\"").knownSsid()
} catch (_: SecurityException) {
    null
}
