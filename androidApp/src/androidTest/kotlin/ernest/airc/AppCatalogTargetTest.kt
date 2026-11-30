package ernest.airc

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Requires an explicitly supplied owned runtime and a previously absent input fixture package. */
class AppCatalogTargetTest {
    private lateinit var model: RemoteViewModel
    private val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: org.junit.rules.TestRule = org.junit.rules.RuleChain.outerRule(DeviceHistoryIsolation()).around(compose)
    @Test fun catalogDownloadsPushesInstallsAndLaunchesOnTv() {
        val args = InstrumentationRegistry.getArguments()
        val host = args.getString("catalogTargetHost")
        val port = args.getString("catalogTargetPort")?.toIntOrNull()
        val url = args.getString("catalogSourceUrl")
        assumeTrue("Explicit isolated runtime and fixture source required", host != null && port != null && url != null)
        val observer = RuntimeConnection()
        try {
            runBlocking { observer.connect(host!!, port!!) }
            compose.runOnUiThread {
                model = ViewModelProvider(compose.activity)[RemoteViewModel::class.java]
                model.discovered(DiscoveredService("应用库验证电视", host!!, port!!, emptyMap()))
            }
            compose.waitUntil(30000) { model.state.value.connected }
            compose.onNodeWithTag("open-menu").performClick()
            compose.onNodeWithTag("feature-app_catalog").performScrollTo().performClick()
            compose.onNodeWithTag("catalog-address").performTextReplacement(url!!)
            compose.onNodeWithTag("catalog-load").performClick()
            compose.waitUntil(15000) { model.appCatalog.state.value.catalog != null || model.appCatalog.state.value.error != null }
            assertNull(model.appCatalog.state.value.error)
            compose.onNodeWithTag("app-catalog-page").performScrollToIndex(2)
            compose.onNodeWithText("下载 AIRC 安装运行验证").performScrollTo().assertIsDisplayed().performClick()
            compose.waitUntil(15000) { model.appCatalog.state.value.apk != null || model.appCatalog.state.value.error != null }
            assertNull(model.appCatalog.state.value.error)
            assertEquals("ernest.airc.inputfixture", model.appCatalog.state.value.apk!!.packageName)
            compose.onNodeWithTag("app-catalog-page").performScrollToIndex(1)
            compose.onNodeWithTag("catalog-install").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
            compose.waitUntil(30000) { model.appInstallation.state.value.proposal != null || model.catalogDelivery.state.value.error != null || model.appInstallation.state.value.error != null }
            assertNull(model.catalogDelivery.state.value.error)
            assertNull(model.appInstallation.state.value.error)
            compose.onNodeWithText("确认安装", substring = false).performClick()
            compose.waitUntil(30000) { !model.appInstallation.state.value.busy }
            val result = model.appInstallation.state.value
            assertEquals("completed", result.phase)
            assertNull(result.error)
            assertTrue(result.message!!.contains("已发送启动请求"))
            val installed = runBlocking { observer.request("tool", "apps.info", buildJsonObject { put("package", "ernest.airc.inputfixture") }) }
            assertEquals(1L, Json.parseToJsonElement(installed).jsonObject["versionCode"]!!.jsonPrimitive.long)
        } finally {
            if (::model.isInitialized) compose.runOnUiThread { model.appCatalog.state.value.selectedUrl?.let(model.appCatalog::removeRecent); model.disconnect() }
            observer.close()
        }
    }
}
