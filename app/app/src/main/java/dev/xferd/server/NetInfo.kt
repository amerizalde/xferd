package dev.xferd.server

import java.net.Inet4Address
import java.net.NetworkInterface

object NetInfo {
    /** First site-local IPv4 (Wi-Fi / hotspot interfaces), null when offline. */
    fun localIpv4(): String? {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (nif in ifaces) {
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                for (addr in nif.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address && addr.isSiteLocalAddress) {
                        return addr.hostAddress
                    }
                }
            }
            null
        } catch (t: Throwable) {
            null
        }
    }

    fun baseUrl(port: Int): String = "http://${localIpv4() ?: "localhost"}:$port"
}
