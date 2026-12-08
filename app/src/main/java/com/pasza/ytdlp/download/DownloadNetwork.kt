package com.pasza.ytdlp.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.pasza.ytdlp.log.AppLog
import java.io.FileDescriptor
import java.util.concurrent.atomic.AtomicInteger

/**
 * Which network video downloads are allowed to use.  This only affects the
 * sockets created by the yt-dlp worker; update checks, the REST server and
 * every other connection keep using the system default network.
 */
enum class DownloadNetworkMode(val key: String, val label: String) {
    WIFI_ONLY("wifi", "Only Wi-Fi"),
    CELLULAR_ONLY("cellular", "Only cellular"),
    ANY_PREFER_WIFI("any", "Any network (prefer Wi-Fi)");

    companion object {
        fun fromKey(key: String?): DownloadNetworkMode =
            entries.firstOrNull { it.key == key } ?: ANY_PREFER_WIFI
    }
}

object DownloadNetworkSettings {
    private const val PREFS = "app_state"
    private const val KEY = "download_network_mode"

    fun mode(context: Context): DownloadNetworkMode =
        DownloadNetworkMode.fromKey(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY, null),
        )

    fun setMode(context: Context, mode: DownloadNetworkMode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, mode.key)
            .apply()
    }
}

/**
 * Pins yt-dlp sockets to the network chosen in Settings.
 *
 * Android can only bind a whole [Network] to a file descriptor, not to a
 * process, so the Python worker binds every socket it opens right before
 * connecting.  [activate] is called by [DownloadEngine] only for the duration
 * of a download; a null network means "use the default route".
 */
object DownloadNetworkBinder {

    @Volatile
    private var active: Network? = null

    private val boundSockets = AtomicInteger(0)

    @JvmStatic
    fun hasBinding(): Boolean = active != null

    fun activate(network: Network?) {
        active = network
        boundSockets.set(0)
    }

    /**
     * Returns the network matching [mode], or null when the default route
     * should be used.  Null is also returned when a required network is not
     * currently available; the caller reports that to the user.
     */
    @Suppress("DEPRECATION")
    fun select(context: Context, mode: DownloadNetworkMode): Network? {
        val transport = when (mode) {
            DownloadNetworkMode.ANY_PREFER_WIFI -> return null
            DownloadNetworkMode.WIFI_ONLY -> NetworkCapabilities.TRANSPORT_WIFI
            DownloadNetworkMode.CELLULAR_ONLY -> NetworkCapabilities.TRANSPORT_CELLULAR
        }
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
        return manager.allNetworks.firstOrNull { network ->
            val caps = manager.getNetworkCapabilities(network) ?: return@firstOrNull false
            caps.hasTransport(transport) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }

    /**
     * Called from Python for every socket before it connects.  When no network
     * is active this is a no-op, so normal app connections are unaffected.
     */
    @JvmStatic
    fun bindSocket(fd: FileDescriptor): Boolean {
        val network = active ?: return true
        return try {
            network.bindSocket(fd)
            if (boundSockets.incrementAndGet() == 1) {
                AppLog.d("NET", "Download socket bound to the selected network")
            }
            true
        } catch (t: Throwable) {
            AppLog.e("NET", "Could not bind download socket to the selected network", t)
            false
        }
    }
}
