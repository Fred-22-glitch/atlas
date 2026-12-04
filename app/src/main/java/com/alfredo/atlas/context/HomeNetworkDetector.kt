package com.alfredo.atlas.context

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

data class NetworkFingerprint(
    val ipv4Subnets: List<String>,
    val gateways: List<String>,
    val dnsServers: List<String>,
    val ipv6Prefixes: List<String>
) {
    val isValid: Boolean
        get() = ipv4Subnets.isNotEmpty() || gateways.isNotEmpty() || ipv6Prefixes.isNotEmpty()

    fun serialize(): String {
        val parts = listOf(
            "v4=${ipv4Subnets.sorted().distinct().joinToString(",")}",
            "gw=${gateways.sorted().distinct().joinToString(",")}",
            "dns=${dnsServers.sorted().distinct().joinToString(",")}",
            "v6=${ipv6Prefixes.sorted().distinct().joinToString(",")}"
        )
        return parts.joinToString(";")
    }

    fun summary(): String {
        val parts = mutableListOf<String>()
        if (ipv4Subnets.isNotEmpty()) parts.add("IPv4 ${ipv4Subnets.first()}")
        if (gateways.isNotEmpty()) parts.add("GW ${gateways.first()}")
        if (dnsServers.isNotEmpty()) parts.add("DNS ${dnsServers.first()}")
        if (ipv6Prefixes.isNotEmpty()) parts.add("IPv6 ${ipv6Prefixes.first()}")
        return parts.joinToString(" • ")
    }

    companion object {
        fun deserialize(serialized: String?): NetworkFingerprint? {
            if (serialized.isNullOrBlank()) return null
            val map = serialized.split(";").mapNotNull { entry ->
                val idx = entry.indexOf('=')
                if (idx <= 0) null else entry.substring(0, idx) to entry.substring(idx + 1)
            }.toMap()

            fun parseList(key: String): List<String> =
                map[key].orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }.sorted().distinct()

            val fp = NetworkFingerprint(
                ipv4Subnets = parseList("v4"),
                gateways = parseList("gw"),
                dnsServers = parseList("dns"),
                ipv6Prefixes = parseList("v6")
            )
            return if (fp.isValid) fp else null
        }
    }
}

object NetworkSignatureMatcher {

    fun matches(saved: NetworkFingerprint?, current: NetworkFingerprint?): Boolean {
        if (saved == null || current == null || !saved.isValid || !current.isValid) {
            return false
        }

        // 1. Se ambos possuem prefixo IPv6 global/ULA, exigir interseção IPv6 + compatibilidade IPv4/GW (quando disponível).
        val ipv6Match = saved.ipv6Prefixes.isNotEmpty() &&
            current.ipv6Prefixes.isNotEmpty() &&
            saved.ipv6Prefixes.any { it in current.ipv6Prefixes }

        val ipv4Match = saved.ipv4Subnets.isNotEmpty() &&
            current.ipv4Subnets.isNotEmpty() &&
            saved.ipv4Subnets.any { it in current.ipv4Subnets }

        val gatewayMatch = saved.gateways.isNotEmpty() &&
            current.gateways.isNotEmpty() &&
            saved.gateways.any { it in current.gateways }

        val dnsMatch = saved.dnsServers.isNotEmpty() &&
            current.dnsServers.isNotEmpty() &&
            saved.dnsServers.any { it in current.dnsServers }

        if (ipv6Match) {
            if (saved.ipv4Subnets.isEmpty() || current.ipv4Subnets.isEmpty()) return true
            return ipv4Match && (gatewayMatch || saved.gateways.isEmpty() || current.gateways.isEmpty())
        }

        // 2. Sem IPv6 em ambos, combinar sub-rede IPv4 + gateway + DNS para evitar falso positivo em 192.168.0.x/1.x.
        if (!ipv4Match || !gatewayMatch) return false

        return if (saved.dnsServers.isNotEmpty() && current.dnsServers.isNotEmpty()) {
            dnsMatch
        } else {
            true
        }
    }

    fun formatIpv4Subnet(addressBytes: ByteArray, prefixLength: Int): String? {
        if (addressBytes.size != 4 || prefixLength !in 0..32) return null
        val mask = if (prefixLength == 0) 0 else (-1 shl (32 - prefixLength))
        val ipInt = ((addressBytes[0].toInt() and 0xFF) shl 24) or
            ((addressBytes[1].toInt() and 0xFF) shl 16) or
            ((addressBytes[2].toInt() and 0xFF) shl 8) or
            (addressBytes[3].toInt() and 0xFF)
        val networkInt = ipInt and mask
        val b0 = (networkInt ushr 24) and 0xFF
        val b1 = (networkInt ushr 16) and 0xFF
        val b2 = (networkInt ushr 8) and 0xFF
        val b3 = networkInt and 0xFF
        return "$b0.$b1.$b2.$b3/$prefixLength"
    }

    fun formatIpv6Prefix64(addressBytes: ByteArray): String? {
        if (addressBytes.size != 16) return null
        // Ignora endereços link-local (fe80::/10) e loopback (::1)
        val firstByte = addressBytes[0].toInt() and 0xFF
        val secondByte = addressBytes[1].toInt() and 0xFF
        if (firstByte == 0xFE && (secondByte and 0xC0) == 0x80) return null
        if (addressBytes.all { it.toInt() == 0 }) return null

        val groups = (0 until 4).map { i ->
            val hi = addressBytes[i * 2].toInt() and 0xFF
            val lo = addressBytes[i * 2 + 1].toInt() and 0xFF
            ((hi shl 8) or lo).toString(16)
        }
        return "${groups.joinToString(":")}::/64"
    }
}

class HomeNetworkDetector(context: Context) {

    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Volatile
    private var currentHomeWifiState: Boolean = false

    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var stateListener: ((Boolean) -> Unit)? = null

    fun hasSavedHomeSignature(): Boolean = getSavedHomeFingerprint() != null

    fun getSavedHomeFingerprint(): NetworkFingerprint? =
        NetworkFingerprint.deserialize(prefs.getString(KEY_HOME_SIGNATURE, null))

    fun clearHomeSignature() {
        prefs.edit().remove(KEY_HOME_SIGNATURE).apply()
        updateState(false)
    }

    fun getCurrentWifiFingerprint(): NetworkFingerprint? {
        val activeNetwork = connectivityManager.activeNetwork ?: return null
        val caps = connectivityManager.getNetworkCapabilities(activeNetwork) ?: return null
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null
        val linkProperties = connectivityManager.getLinkProperties(activeNetwork) ?: return null
        return extractFingerprint(linkProperties)
    }

    fun saveCurrentWifiAsHome(): NetworkFingerprint? {
        val current = getCurrentWifiFingerprint() ?: return null
        if (!current.isValid) return null
        prefs.edit().putString(KEY_HOME_SIGNATURE, current.serialize()).apply()
        updateState(true)
        return current
    }

    fun isOnHomeWifi(): Boolean {
        val saved = getSavedHomeFingerprint() ?: return false
        val current = getCurrentWifiFingerprint() ?: return false
        val matched = NetworkSignatureMatcher.matches(saved, current)
        currentHomeWifiState = matched
        return matched
    }

    fun startMonitoring(onHomeStateChanged: (Boolean) -> Unit) {
        stopMonitoring()
        stateListener = onHomeStateChanged
        currentHomeWifiState = isOnHomeWifi()

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                val matched = NetworkSignatureMatcher.matches(
                    getSavedHomeFingerprint(),
                    extractFingerprint(linkProperties)
                )
                updateState(matched)
            }

            override fun onAvailable(network: Network) {
                val linkProperties = connectivityManager.getLinkProperties(network)
                val matched = if (linkProperties != null) {
                    NetworkSignatureMatcher.matches(
                        getSavedHomeFingerprint(),
                        extractFingerprint(linkProperties)
                    )
                } else {
                    false
                }
                updateState(matched)
            }

            override fun onLost(network: Network) {
                updateState(isOnHomeWifi())
            }
        }

        networkCallback = callback
        connectivityManager.registerNetworkCallback(request, callback)
    }

    fun stopMonitoring() {
        networkCallback?.let { cb ->
            runCatching { connectivityManager.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
        stateListener = null
    }

    private fun updateState(isHomeNow: Boolean) {
        val previous = currentHomeWifiState
        currentHomeWifiState = isHomeNow
        if (previous != isHomeNow) {
            stateListener?.invoke(isHomeNow)
        }
    }

    private fun extractFingerprint(linkProperties: LinkProperties): NetworkFingerprint {
        val ipv4Subnets = mutableListOf<String>()
        val ipv6Prefixes = mutableListOf<String>()

        for (linkAddress in linkProperties.linkAddresses) {
            val addr = linkAddress.address
            when (addr) {
                is Inet4Address -> {
                    NetworkSignatureMatcher.formatIpv4Subnet(addr.address, linkAddress.prefixLength)
                        ?.let(ipv4Subnets::add)
                }
                is Inet6Address -> {
                    if (!addr.isLinkLocalAddress && !addr.isLoopbackAddress) {
                        NetworkSignatureMatcher.formatIpv6Prefix64(addr.address)
                            ?.let(ipv6Prefixes::add)
                    }
                }
            }
        }

        val gateways = linkProperties.routes
            .mapNotNull { route ->
                val gw = route.gateway
                if (gw != null && !gw.isAnyLocalAddress && !gw.isLoopbackAddress) {
                    cleanHostAddress(gw)
                } else {
                    null
                }
            }
            .sorted()
            .distinct()

        val dnsServers = linkProperties.dnsServers
            .mapNotNull { dns ->
                if (!dns.isAnyLocalAddress && !dns.isLoopbackAddress) {
                    cleanHostAddress(dns)
                } else {
                    null
                }
            }
            .sorted()
            .distinct()

        return NetworkFingerprint(
            ipv4Subnets = ipv4Subnets.sorted().distinct(),
            gateways = gateways,
            dnsServers = dnsServers,
            ipv6Prefixes = ipv6Prefixes.sorted().distinct()
        )
    }

    private fun cleanHostAddress(address: InetAddress): String? {
        val raw = address.hostAddress ?: return null
        val scopeIndex = raw.indexOf('%')
        return if (scopeIndex >= 0) raw.substring(0, scopeIndex) else raw
    }

    companion object {
        private const val PREFS_NAME = "atlas_home_network"
        private const val KEY_HOME_SIGNATURE = "home_signature_v1"
    }
}
