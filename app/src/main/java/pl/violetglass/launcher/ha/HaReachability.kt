package pl.violetglass.launcher.ha

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal enum class HaReachability { CHECKING, RESPONDING, HTTP_ERROR, UNREACHABLE }

internal suspend fun checkDashboard(target: String): HaReachability = withContext(Dispatchers.IO) {
    val connection = URL(target).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 3000
        connection.readTimeout = 3000
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        when (connection.responseCode) {
            in 200..399, 401, 403 -> HaReachability.RESPONDING
            else -> HaReachability.HTTP_ERROR
        }
    } catch (_: IOException) {
        HaReachability.UNREACHABLE
    } finally {
        connection.disconnect()
    }
}
