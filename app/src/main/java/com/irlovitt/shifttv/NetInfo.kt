package com.irlovitt.shifttv

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.provider.Settings
import java.io.File
import java.net.Inet4Address

/** What Shift can read about the TV's current network connection. */
data class NetInfo(
    val type: String,
    val validated: Boolean,
    val addresses: List<String>,
    val gateway: String?,
    val dns: List<String>,
    val ssid: String?,
    val rssi: Int?,
    val band: String?,
    val wifiLinkMbps: Int?,
    val ethernetPlugged: Boolean?,
    val ethernetMbps: Int?,
    val privateDnsMode: String?,
    val privateDnsHost: String?,
    val privateDnsActive: Boolean,
) {
    /** 0 to 4 bars from the Wi-Fi signal strength. */
    val signalBars: Int?
        get() = rssi?.let { WifiManager.calculateSignalLevel(it, 5) }
}

object NetInfoReader {

    @Suppress("DEPRECATION")
    fun read(context: Context): NetInfo {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork
        val caps = network?.let { cm.getNetworkCapabilities(it) }
        val link = network?.let { cm.getLinkProperties(it) }

        val type = when {
            caps == null -> "Not connected"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Wired"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            else -> "Other"
        }
        val addresses = link?.linkAddresses
            ?.map { it.address }
            ?.sortedByDescending { it is Inet4Address }
            ?.mapNotNull { it.hostAddress }
            ?: emptyList()
        val gateway = link?.routes
            ?.firstOrNull { it.destination.prefixLength == 0 && it.gateway != null && it.gateway is Inet4Address }
            ?.gateway?.hostAddress
        val dns = link?.dnsServers?.mapNotNull { it.hostAddress } ?: emptyList()

        var ssid: String? = null
        var rssi: Int? = null
        var band: String? = null
        var linkMbps: Int? = null
        if (type == "Wi-Fi") {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val info = runCatching { wifi?.connectionInfo }.getOrNull()
            if (info != null) {
                ssid = info.ssid?.trim('"')?.takeUnless { it.isBlank() || it == "<unknown ssid>" }
                rssi = info.rssi.takeIf { it in -127..0 }
                band = when (info.frequency) {
                    in 2400..2500 -> "2.4 GHz"
                    in 4900..5900 -> "5 GHz"
                    in 5925..7125 -> "6 GHz"
                    else -> null
                }
                linkMbps = info.linkSpeed.takeIf { it > 0 }
            }
        }

        val eth = File("/sys/class/net/eth0")
        val plugged = if (eth.exists()) readText(File(eth, "carrier"))?.let { it == "1" } else null
        val ethSpeed = if (plugged == true) readText(File(eth, "speed"))?.toIntOrNull()?.takeIf { it > 0 } else null

        val resolver = context.contentResolver
        return NetInfo(
            type = type,
            validated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
            addresses = addresses,
            gateway = gateway,
            dns = dns,
            ssid = ssid,
            rssi = rssi,
            band = band,
            wifiLinkMbps = linkMbps,
            ethernetPlugged = plugged,
            ethernetMbps = ethSpeed,
            privateDnsMode = runCatching { Settings.Global.getString(resolver, "private_dns_mode") }.getOrNull(),
            privateDnsHost = link?.privateDnsServerName
                ?: runCatching { Settings.Global.getString(resolver, "private_dns_specifier") }.getOrNull(),
            privateDnsActive = link?.isPrivateDnsActive == true,
        )
    }

    private fun readText(file: File): String? = runCatching { file.readText().trim() }.getOrNull()
}
