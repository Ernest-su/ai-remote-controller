package ernest.airc

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import java.net.Inet4Address

internal data class LanScanRange(val hosts: List<String>, val label: String, val network: Network)

private fun scanRange(network: Network, capabilities: NetworkCapabilities?, properties: LinkProperties?): LanScanRange? {
    if (capabilities == null || properties == null) return null
    val localTransport = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    if (!localTransport || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
        !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) return null
    return properties.linkAddresses.firstNotNullOfOrNull { link ->
        val address = link.address as? Inet4Address ?: return@firstNotNullOfOrNull null
        if (address.isLoopbackAddress || address.isLinkLocalAddress || address.isAnyLocalAddress ||
            address.isMulticastAddress || link.prefixLength !in 1..30) return@firstNotNullOfOrNull null
        val ip = address.hostAddress ?: return@firstNotNullOfOrNull null
        val hosts = AdbSubnetProbe.hosts(ip, link.prefixLength)
        val label = if (link.prefixLength < 22) "$ip/24（大网段仅扫描当前 /24）" else "$ip/${link.prefixLength}"
        LanScanRange(hosts, label, network)
    }
}

internal fun lanScanRange(context: Context): LanScanRange? {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val preferred = manager.activeNetwork
    return manager.allNetworks.asSequence().sortedByDescending { it == preferred }.firstNotNullOfOrNull { network ->
        scanRange(network, manager.getNetworkCapabilities(network), manager.getLinkProperties(network))
    }
}

/** Observe physical LAN links even when VPN or cellular is the default network. */
internal fun lanScanRanges(context: Context) = callbackFlow {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    var preferred = manager.activeNetwork
    val capabilities = mutableMapOf<Network, NetworkCapabilities>()
    val properties = mutableMapOf<Network, LinkProperties>()
    fun publish() {
        val candidates = capabilities.keys.asSequence().sortedByDescending { it == preferred }
        trySend(candidates.firstNotNullOfOrNull { scanRange(it, capabilities[it], properties[it]) })
    }

    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            properties[network] = linkProperties
            publish()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            capabilities[network] = networkCapabilities
            publish()
        }

        override fun onLost(network: Network) {
            capabilities.remove(network)
            properties.remove(network)
            publish()
        }
    }
    val defaultCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            preferred = network
            publish()
        }

        override fun onLost(network: Network) {
            if (preferred == network) {
                preferred = null
                publish()
            }
        }
    }
    val handler = Handler(Looper.getMainLooper())
    manager.registerNetworkCallback(NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), callback, handler)
    try {
        manager.registerDefaultNetworkCallback(defaultCallback, handler)
    } catch (error: RuntimeException) {
        manager.unregisterNetworkCallback(callback)
        throw error
    }
    publish()
    awaitClose {
        manager.unregisterNetworkCallback(defaultCallback)
        manager.unregisterNetworkCallback(callback)
    }
}.flowOn(Dispatchers.Main.immediate).distinctUntilChanged()
