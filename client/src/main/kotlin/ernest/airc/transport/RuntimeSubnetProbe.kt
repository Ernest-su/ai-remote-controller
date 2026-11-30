package ernest.airc

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** Discover AIRC services using their read-only status endpoint on the selected local network. */
object RuntimeSubnetProbe {
    private val json = Json { ignoreUnknownKeys = true }
    private const val MaxStatusBytes = 65_536L

    suspend fun scan(
        hosts: List<String>,
        saved: List<RememberedDevice>,
        socketFactory: SocketFactory,
        defaultPort: Int = 9876,
        onFound: (DiscoveredService) -> Unit,
    ) {
        val savedPorts = savedRuntimePorts(saved)
        val client = OkHttpClient.Builder()
            .socketFactory(socketFactory)
            .proxy(Proxy.NO_PROXY)
            .followRedirects(false)
            .callTimeout(800, TimeUnit.MILLISECONDS)
            .build()
        val permits = Semaphore(24)
        try {
            coroutineScope {
                hosts.sortedByDescending { it in savedPorts }.forEach { host ->
                    launch {
                        permits.withPermit {
                            (savedPorts[host].orEmpty() + defaultPort).distinct().forEach { port ->
                                probe(client, host, port)?.let(onFound)
                            }
                        }
                    }
                }
            }
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    private suspend fun probe(client: OkHttpClient, host: String, port: Int): DiscoveredService? {
        val request = Request.Builder().url(RuntimeConnection.url(host, port, "/status")).build()
        return try {
            execute(client.newCall(request)) { response ->
                if (!response.isSuccessful) return@execute null
                val source = response.body?.source() ?: return@execute null
                if (source.request(MaxStatusBytes + 1)) return@execute null
                val status = json.decodeFromString<RuntimeStatus>(source.readUtf8())
                if (status.protocol != PROTOCOL_VERSION || status.deviceId.isBlank()) return@execute null
                val name = status.name?.trim()?.take(128)?.takeIf(String::isNotBlank) ?: host
                DiscoveredService(name, host, port, mapOf("id" to status.deviceId, "name" to name, "protocol" to status.protocol.toString()))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
