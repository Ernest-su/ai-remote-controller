package ernest.airc

import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancelAndJoin
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class AppCatalogTest {
    private fun document(extra: String = "") = """{"name":"电视应用","categories":[{"name":"视频","apps":[{"name":"播放器","packageName":"tv.example.player","versionName":"1.0","versionCode":1,"sizeBytes":123,"icon":"icons/player.png","description":"播放视频","minSdk":24,"abis":["armv7","arm64"],"url":"../player$extra"}]}]}"""
    @Test fun parsesCategoriesAndAllMetadataWithoutHostOrSuffixRestrictions() {
        val catalog = parseAppCatalog(document(), "http://localhost:3456/api/catalog?id=7")
        assertEquals("电视应用", catalog.name)
        assertEquals("视频", catalog.categories.single().name)
        val app = catalog.categories.single().apps.single()
        assertEquals("http://localhost:3456/player", app.url)
        assertEquals("http://localhost:3456/api/icons/player.png", app.icon)
        assertEquals(24, app.minSdk)
        assertEquals(listOf("armv7", "arm64"), app.abis)
        assertEquals(123, app.sizeBytes)
    }
    @Test fun acceptsUnknownFieldsButRejectsMissingOrInvalidRequiredMetadata() {
        assertEquals("电视应用", parseAppCatalog(document().replace("\"name\":\"电视应用\"", "\"future\":true,\"name\":\"电视应用\""), "https://example.test/feed").name)
        listOf(
            document().replace("\"minSdk\":24,", ""),
            document().replace("\"sizeBytes\":123", "\"sizeBytes\":-1"),
            document().replace("tv.example.player", "bad;reboot"),
            document().replace("\"armv7\",\"arm64\"", "\"unknown\""),
            document().replace("../player", "file:///tmp/app.apk"),
            document().replace("../player", "https://user:secret@example.test/app.apk")
        ).forEach { assertFails { parseAppCatalog(it, "https://example.test/feed") } }
    }
    @Test fun embeddedQrCatalogRequiresAbsoluteAssetAddresses() {
        val content = document().replace("icons/player.png", "https://example.test/icon.png").replace("../player", "https://other.test/app")
        assertEquals("https://other.test/app", parseAppCatalog(content, null).categories.single().apps.single().url)
        assertFails { parseAppCatalog(document(), null) }
    }
    @Test fun recentListsNormalizeDeduplicateAndStayBounded() {
        assertEquals(listOf("https://example.test/feed", "https://other.test/"), recentCatalogUrls(listOf("https://example.test/feed", "https://other.test/"), " https://example.test/feed "))
        assertEquals(20, recentCatalogUrls((0..25).map { "https://example.test/$it" }, "https://new.test/").size)
    }
    @Test fun readsExtensionlessCatalogAfterRedirectAndUsesFinalBaseUrl() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/catalog/current"))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/octet-stream").setBody(document()))
            val dir = Files.createTempDirectory("catalog-test").toFile()
            CatalogSourceClient().use { client ->
                try {
                    val source = client.download(server.url("/start").toString(), dir)
                    assertFalse(source.apk)
                    assertEquals(server.url("/catalog/current").toString(), source.finalUrl)
                    assertEquals(server.url("/player").toString(), parseAppCatalog(source.file.readText(), source.finalUrl).categories.single().apps.single().url)
                } finally { dir.deleteRecursively() }
            }
        }
    }
    @Test fun identifiesApkByBytesAndCleansUpNonApkOrOversizeFailures() = runBlocking {
        MockWebServer().use { server ->
            val bytes = byteArrayOf(0x50, 0x4b, 3, 4, 1, 2, 3)
            server.enqueue(MockResponse().setHeader("Content-Type", "text/plain").setBody(Buffer().write(bytes)))
            server.enqueue(MockResponse().setBody("<html>not an apk</html>"))
            server.enqueue(MockResponse().setBody(" ".repeat(2*1024*1024+1)))
            val dir = Files.createTempDirectory("catalog-test").toFile()
            CatalogSourceClient().use { client ->
                try {
                    val source = client.download(server.url("/no-extension").toString(), dir)
                    assertTrue(source.apk)
                    assertContentEquals(bytes, source.file.readBytes())
                    assertEquals(64, source.sha256.length)
                    source.file.delete()
                    assertFails { client.download(server.url("/wrong.apk").toString(), dir, apkOnly = true) }
                    assertFails { client.download(server.url("/large").toString(), dir) }
                    assertTrue(dir.listFiles()!!.isEmpty())
                } finally { dir.deleteRecursively() }
            }
        }
    }
    @Test fun cancellationRemovesPartialDownload() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("x".repeat(65536)).throttleBody(1024, 1, TimeUnit.SECONDS))
            val dir = Files.createTempDirectory("catalog-test").toFile()
            CatalogSourceClient().use { client ->
                try {
                    val download = async { client.download(server.url("/slow").toString(), dir) }
                    delay(150)
                    download.cancelAndJoin()
                    assertTrue(dir.listFiles()!!.isEmpty())
                } finally { dir.deleteRecursively() }
            }
        }
    }
}
