package com.automattic.simplenote.utils

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.util.Locale

/**
 * Pins NetworkUtils against a shadowed ConnectivityManager: the null-context path, missing active
 * network or internet capability, per-transport labels and downstream bandwidth formatting,
 * default-locale grouping, and "0.00" without a unit for non-positive speeds.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NetworkUtilsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private lateinit var defaultLocale: Locale

    @Before
    fun setUp() {
        defaultLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
    }

    @After
    fun tearDown() {
        Locale.setDefault(defaultLocale)
    }

    @Test
    fun nullContextReportsUnknownNetwork() {
        assertEquals("Could not get network type (?)", NetworkUtils.getNetworkInfo(null))
        assertFalse(NetworkUtils.isNetworkAvailable(null))
    }

    @Test
    fun noActiveNetworkReportsNoConnection() {
        shadowOf(connectivityManager).setDefaultNetworkActive(false)

        assertEquals("No network connection (?)", NetworkUtils.getNetworkInfo(context))
        assertFalse(NetworkUtils.isNetworkAvailable(context))
    }

    @Test
    fun activeNetworkWithoutCapabilitiesReportsNoConnection() {
        shadowOf(connectivityManager).setNetworkCapabilities(connectivityManager.activeNetwork, null)

        assertEquals("No network connection (?)", NetworkUtils.getNetworkInfo(context))
        assertFalse(NetworkUtils.isNetworkAvailable(context))
    }

    @Test
    fun activeNetworkWithoutInternetCapabilityReportsNoConnection() {
        setActiveCapabilities(
            transport = NetworkCapabilities.TRANSPORT_WIFI,
            downstreamKbps = 55296,
            hasInternet = false
        )

        assertEquals("No network connection (?)", NetworkUtils.getNetworkInfo(context))
        assertFalse(NetworkUtils.isNetworkAvailable(context))
    }

    @Test
    fun connectedWifiReportsDownstreamBandwidth() {
        setActiveCapabilities(transport = NetworkCapabilities.TRANSPORT_WIFI, downstreamKbps = 55296)

        assertEquals("WIFI (54.00 Mbps)", NetworkUtils.getNetworkInfo(context))
        assertTrue(NetworkUtils.isNetworkAvailable(context))
    }

    @Test
    fun connectedMobileReportsDownstreamBandwidth() {
        setActiveCapabilities(transport = NetworkCapabilities.TRANSPORT_CELLULAR, downstreamKbps = 12345)

        assertEquals("MOBILE (12.06 Mbps)", NetworkUtils.getNetworkInfo(context))
        assertTrue(NetworkUtils.isNetworkAvailable(context))
    }

    @Test
    fun connectedOtherTransportIsAvailableButUnnamed() {
        setActiveCapabilities(transport = NetworkCapabilities.TRANSPORT_ETHERNET, downstreamKbps = 100000)

        assertEquals("Could not get network type (?)", NetworkUtils.getNetworkInfo(context))
        assertTrue(NetworkUtils.isNetworkAvailable(context))
    }

    @Test
    fun speedFormattingCoversUnitsAndNonPositiveValues() {
        assertWifiInfo(0, "WIFI (0.00)")
        assertWifiInfo(-5, "WIFI (0.00)")
        assertWifiInfo(500, "WIFI (500.00 Kbps)")
        assertWifiInfo(1023, "WIFI (1,023.00 Kbps)")
        assertWifiInfo(1024, "WIFI (1.00 Mbps)")
        assertWifiInfo(1536, "WIFI (1.50 Mbps)")
        assertWifiInfo(1048576, "WIFI (1.00 Gbps)")
        assertWifiInfo(1073741824, "WIFI (1.00 Tbps)")
    }

    @Test
    fun speedFormattingFollowsDefaultLocale() {
        Locale.setDefault(Locale.GERMANY)

        assertWifiInfo(1536, "WIFI (1,50 Mbps)")
        assertWifiInfo(1023, "WIFI (1.023,00 Kbps)")
    }

    private fun assertWifiInfo(downstreamKbps: Int, expected: String) {
        setActiveCapabilities(transport = NetworkCapabilities.TRANSPORT_WIFI, downstreamKbps = downstreamKbps)
        assertEquals(expected, NetworkUtils.getNetworkInfo(context))
    }

    private fun setActiveCapabilities(transport: Int, downstreamKbps: Int, hasInternet: Boolean = true) {
        val capabilities = ShadowNetworkCapabilities.newInstance()
        val shadow = shadowOf(capabilities)
        shadow.addTransportType(transport)
        if (hasInternet) {
            shadow.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
        shadow.setLinkDownstreamBandwidthKbps(downstreamKbps)
        shadowOf(connectivityManager).setNetworkCapabilities(connectivityManager.activeNetwork, capabilities)
    }
}
