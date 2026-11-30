package ernest.airc

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.Test
import org.junit.Assert.*

/** Uses loopback HTTP and the bundled IME APK; never accesses an external server or TV. */
class AppCatalogSourceTest {
    @Test fun successfulCatalogPersistsOnlyValidListAddresses() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("application-catalogs", 0)
        val original = prefs.getString("recent", null)
        prefs.edit().remove("recent").commit()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val controller = AppCatalogController(context, scope)
        MockWebServer().use { server ->
            try {
                server.enqueue(MockResponse().setBody("""{"name":"本地电视库","categories":[{"name":"视频","apps":[]}]}"""))
                val url = server.url("/arbitrary-route?catalog=1").toString()
                controller.load(url)
                val loaded = withTimeout(5000) { controller.state.first { !it.busy } }
                assertNull(loaded.error)
                assertEquals("本地电视库", loaded.catalog!!.name)
                assertEquals(listOf(url), loaded.recent)
                val reopened = AppCatalogController(context, scope)
                assertEquals(listOf(url), reopened.state.value.recent)
                reopened.close()
                server.enqueue(MockResponse().setBody("<html>not a catalog</html>"))
                controller.load(server.url("/bad.apk").toString())
                val failed = withTimeout(5000) { controller.state.first { !it.busy } }
                assertNotNull(failed.error)
                assertEquals(listOf(url), failed.recent)
                controller.removeRecent(url)
                assertTrue(controller.state.value.recent.isEmpty())
            } finally {
                controller.close(); scope.cancel()
                if (original == null) prefs.edit().remove("recent").commit() else prefs.edit().putString("recent", original).commit()
            }
        }
    }
    @Test fun parsesActualApkWithoutAddingItsAddressToRecentLists() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val controller = AppCatalogController(context, scope)
        val previous = controller.state.value.recent
        val apk = context.assets.open("airc-input-method.apk").use { it.readBytes() }
        MockWebServer().use { server ->
            try {
                server.enqueue(MockResponse().setHeader("Content-Type", "text/plain").setBody(Buffer().write(apk)))
                controller.load(server.url("/download?id=42").toString())
                val loaded = withTimeout(10000) { controller.state.first { !it.busy } }
                assertNull(loaded.error)
                assertEquals("ernest.airc.ime", loaded.apk!!.packageName)
                assertEquals(apk.size.toLong(), loaded.apk.file.length())
                assertEquals(listOf("universal"), loaded.apk.abis)
                assertEquals(previous, loaded.recent)
            } finally { controller.close(); scope.cancel() }
        }
    }
}
