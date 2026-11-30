package ernest.airc

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import java.io.File
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

/** Local navigation fixture; never connects to a TV or downloads external applications. */
class AppCatalogUiTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: org.junit.rules.TestRule = org.junit.rules.RuleChain.outerRule(DeviceHistoryIsolation()).around(compose)

    @Test fun downloadedApkShowsDigestBeforeInstallation() {
        val apk = compose.activity.assets.open("airc-input-method.apk").use { it.readBytes() }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(apk).joinToString("") { "%02x".format(it) }
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(okio.Buffer().write(apk)))
            compose.onNodeWithTag("open-menu").performClick()
            compose.onNodeWithTag("feature-app_catalog").performScrollTo().performClick()
            compose.onNodeWithTag("catalog-address").performTextReplacement(server.url("/apk").toString())
            compose.onNodeWithTag("catalog-load").performClick()
            val model = ViewModelProvider(compose.activity)[RemoteViewModel::class.java]
            compose.waitUntil(10_000) { model.appCatalog.state.value.apk != null }
            compose.onNodeWithTag("app-catalog-page").performScrollToIndex(1)
            compose.onNodeWithText("ernest.airc.ime").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(digest).performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("catalog-install").performScrollTo().assertIsNotEnabled()
        }
    }

    @Test fun readingAddressShowsItsOwnCancelAction() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            compose.onNodeWithTag("open-menu").performClick()
            compose.onNodeWithTag("feature-app_catalog").performScrollTo().performClick()
            compose.onNodeWithTag("catalog-address").performTextReplacement(server.url("/catalog").toString())
            compose.onNodeWithTag("catalog-load").performClick()
            assertEquals("/catalog", server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)?.path)
            compose.onNodeWithText("正在读取地址").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("取消读取").performScrollTo().performClick()
            compose.onNodeWithText("正在读取地址").assertDoesNotExist()
            compose.onNodeWithTag("catalog-load").assertIsEnabled()
        }
    }

    @Test fun catalogDraftSurvivesRotationAndReturnsThroughMenu() {
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithTag("feature-app_catalog").performScrollTo().performClick()
        compose.onNodeWithTag("catalog-address").performTextClearance()
        compose.onNodeWithTag("catalog-load").assertIsNotEnabled()
        compose.onNodeWithTag("catalog-address").performTextReplacement("https://example.test/tv-list")
        compose.onNodeWithTag("catalog-load").assertIsEnabled()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("catalog-address").assertTextContains("https://example.test/tv-list")
        compose.onNodeWithTag("device-status").performClick()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("app-catalog-page").assertExists()
        compose.onNodeWithTag("catalog-address").assertTextContains("https://example.test/tv-list")
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("feature-menu").assertExists()
    }
    @Test fun categorizedCatalogRemainsUsableAt320DpWithLargeTextInBothThemes() {
        val model = ViewModelProvider(compose.activity)[RemoteViewModel::class.java]
        MockWebServer().use { server ->
            val app = """{"name":"视频应用","packageName":"tv.example.video","versionName":"1.0","versionCode":1,"sizeBytes":123,"icon":"/missing-icon","description":"电视视频播放应用简介","minSdk":24,"abis":["armv7","arm64"],"url":"/apk"}"""
            val catalog = """{"name":"电视应用库展示","categories":[{"name":"视频","apps":[$app]},{"name":"工具","apps":[${app.replace("视频应用", "工具应用").replace("tv.example.video", "tv.example.tools")}]}]}"""
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    if (request.path == "/catalog") MockResponse().setBody(catalog) else MockResponse().setResponseCode(404)
            }
            val url = server.url("/catalog").toString()
            try {
                compose.runOnUiThread { model.appCatalog.load(url) }
                compose.waitUntil(10000) { !model.appCatalog.state.value.busy }
                assertNull(model.appCatalog.state.value.error)
                for (dark in listOf(false, true)) {
                    compose.runOnUiThread {
                        compose.activity.setContent {
                            key(dark) {
                                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                                    Box(Modifier.width(320.dp).fillMaxHeight()) { RemoteTheme(darkTheme = dark) { RemoteApp(model) } }
                                }
                            }
                        }
                    }
                    compose.onNodeWithTag("open-menu").performClick()
                    compose.onNodeWithTag("feature-app_catalog").performScrollTo().performClick()
                    compose.onNodeWithText("工具", substring = false).performScrollTo().performClick().assertIsSelected()
                    val search = compose.onNode(hasText("搜索名称或包名") and hasSetTextAction())
                    search.performScrollTo().performTextReplacement("example.tools")
                    compose.onNodeWithTag("app-catalog-page").performScrollToIndex(2)
                    compose.onNodeWithText("下载 工具应用").performScrollTo().assertIsDisplayed().assertIsEnabled()
                    compose.onNodeWithTag("device-status").performClick()
                    compose.onNodeWithTag("navigate-back").performClick()
                    compose.onNodeWithText("下载 工具应用").assertIsDisplayed()
                    search.performScrollTo().assertTextContains("example.tools")
                    compose.onNodeWithText("工具", substring = false).performScrollTo().assertIsSelected()
                    val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
                    val directory = File(compose.activity.getExternalFilesDir(null), "ui-review").apply { mkdirs() }
                    File(directory, "app-catalog-$dark.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    bitmap.recycle()
                    compose.onNodeWithText("下载 视频应用").assertDoesNotExist()
                }
            } finally { compose.runOnUiThread { model.appCatalog.removeRecent(url) } }
        }
    }

}
