package ernest.airc

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test
import javax.net.SocketFactory

class RuntimeSubnetProbeTest {
    @Test
    fun discoversSavedCustomPortAndRejectsIncompatibleService() = runBlocking {
        MockWebServer().use { valid ->
            MockWebServer().use { incompatible ->
                valid.enqueue(MockResponse().setBody(
                    """{"deviceId":"tv","name":"TV","version":"1.0","protocol":$PROTOCOL_VERSION,"tools":[]}""",
                ))
                incompatible.enqueue(MockResponse().setBody(
                    """{"deviceId":"other","version":"1.0","protocol":999,"tools":[]}""",
                ))
                val host = "127.0.0.1"
                val saved = listOf(valid.port, incompatible.port).map {
                    RememberedDevice(it.toString(), "Fixture", ConnectionMethod.TCP,
                        host = host, runtimePort = it, lastConnectedAt = 0)
                }
                val found = mutableListOf<DiscoveredService>()
                RuntimeSubnetProbe.scan(listOf(host), saved, SocketFactory.getDefault(), onFound = found::add)
                assertEquals(listOf(valid.port), found.map { it.port })
                assertEquals("tv", found.single().attributes["id"])
                assertEquals("/status", valid.takeRequest().path)
                assertEquals("/status", incompatible.takeRequest().path)
            }
        }
    }

    @Test
    fun scansTheConfiguredPortWithoutASavedRecord() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(
                """{"deviceId":"tv","name":"TV","version":"1.0","protocol":$PROTOCOL_VERSION,"tools":[]}""",
            ))
            val host = "127.0.0.1"
            val found = mutableListOf<DiscoveredService>()
            RuntimeSubnetProbe.scan(listOf(host), emptyList(), SocketFactory.getDefault(), server.port, found::add)
            assertEquals(server.port, found.single().port)
            assertEquals("/status", server.takeRequest().path)
        }
    }
}
