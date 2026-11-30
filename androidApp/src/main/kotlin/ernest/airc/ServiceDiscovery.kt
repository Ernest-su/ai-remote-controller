package ernest.airc

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import java.util.ArrayDeque

/** DNS-SD discovery is scoped to a screen/session and releases its multicast lock. */
class ServiceDiscovery(
    context: Context,
    private val type: String,
    private val onFound: (DiscoveredService) -> Unit,
    private val onLost: (String) -> Unit = {},
    private val onError: (String) -> Unit = {},
) : AutoCloseable {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val lock = context.applicationContext.getSystemService(WifiManager::class.java)
        .createMulticastLock("airc-$type").apply { setReferenceCounted(false) }
    private var active = false
    private var generation = 0
    private var resolving = false
    private class Candidate(val info: NsdServiceInfo)
    private val pending = ArrayDeque<Candidate>()
    private val seen = mutableMapOf<String, Candidate>()
    private var listener: NsdManager.DiscoveryListener? = null

    private fun discoveryListener(attempt: Int) = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) = Unit
        override fun onDiscoveryStopped(serviceType: String) = Unit
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            main.post {
                if (active && generation == attempt) {
                    close()
                    onError("发现失败 ($errorCode)")
                }
            }
        }
        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        override fun onServiceFound(info: NsdServiceInfo) {
            main.post {
                if (active && generation == attempt && info.serviceName !in seen) {
                    val candidate = Candidate(info)
                    seen[info.serviceName] = candidate
                    pending.add(candidate)
                    resolveNext()
                }
            }
        }
        override fun onServiceLost(info: NsdServiceInfo) {
            main.post {
                if (active && generation == attempt) {
                    seen.remove(info.serviceName)?.let(pending::remove)
                    onLost(info.serviceName)
                }
            }
        }
    }
    fun start() {
        if (active) return
        active = true
        val current = discoveryListener(++generation)
        listener = current
        try {
            lock.acquire()
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, current)
        } catch (e: Exception) {
            close()
            onError(e.message ?: "无法发现服务")
        }
    }
    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (!active || resolving || pending.isEmpty()) return
        val candidate = pending.removeFirst()
        val info = candidate.info
        val attempt = generation
        resolving = true
        fun finished(error: String? = null) {
            if (attempt != generation) return
            resolving = false
            if (error != null && seen[info.serviceName] === candidate) seen.remove(info.serviceName)
            resolveNext()
        }
        try {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    main.post { finished("解析失败 $errorCode") }
                }
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    main.post {
                        val address = serviceInfo.host?.hostAddress
                        if (active && attempt == generation && seen[info.serviceName] === candidate &&
                            address != null && serviceInfo.port in 1..65535) {
                            onFound(DiscoveredService(info.serviceName, address,
                                serviceInfo.port, serviceInfo.attributes.mapValues { it.value.toString(Charsets.UTF_8) }))
                        }
                        finished()
                    }
                }
            })
        } catch (e: Exception) { finished(e.message ?: "解析失败") }
    }
    override fun close() {
        if (!active) return
        active = false
        generation++
        pending.clear(); seen.clear(); resolving = false
        listener?.let { current -> runCatching { nsd.stopServiceDiscovery(current) } }
        listener = null
        if (lock.isHeld) lock.release()
    }
}
