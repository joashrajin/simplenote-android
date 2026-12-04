package com.automattic.simplenote.utils

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.text.DecimalFormat
import kotlin.math.log10
import kotlin.math.pow

object NetworkUtils {
    private val SPEED_UNITS = arrayOf("Kbps", "Mbps", "Gbps", "Tbps")

    /**
     * @return [String] formatting speed of network in bps (e.g. 12.34 Kbps)
     */
    private fun formatSpeedFromKbps(speed: Int): String {
        if (speed <= 0) {
            return "0.00"
        }

        val index = (log10(speed.toDouble()) / log10(1024.0)).toInt().coerceIn(0, SPEED_UNITS.lastIndex)
        return DecimalFormat("#,##0.00").format(speed / 1024.0.pow(index)) + " " + SPEED_UNITS[index]
    }

    private fun getActiveNetworkCapabilities(context: Context?): NetworkCapabilities? {
        val cm = context?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        val network = cm.activeNetwork ?: return null
        return cm.getNetworkCapabilities(network)
    }

    /**
     * @return [String] type and speed of network (e.g. WIFI (123.45 Mbps))
     */
    @JvmStatic
    fun getNetworkInfo(context: Context?): String {
        val cm = context?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return "Could not get network type (?)"
        val capabilities = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        if (capabilities == null || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return "No network connection (?)"
        }

        val speed = formatSpeedFromKbps(capabilities.linkDownstreamBandwidthKbps)
        return when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI ($speed)"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "MOBILE ($speed)"
            else -> "Could not get network type (?)"
        }
    }

    /**
     * @return true if a network connection is available; false otherwise
     */
    @JvmStatic
    fun isNetworkAvailable(context: Context?): Boolean {
        val capabilities = getActiveNetworkCapabilities(context) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
