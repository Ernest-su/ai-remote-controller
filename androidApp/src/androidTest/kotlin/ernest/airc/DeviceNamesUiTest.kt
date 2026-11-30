package ernest.airc

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Read-only row fixtures; never scan or connect to external devices. */
class DeviceNamesUiTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val rules: org.junit.rules.TestRule = org.junit.rules.RuleChain.outerRule(DeviceHistoryIsolation()).around(compose)

    @Test fun offlineSavedPortsHaveSeparateRowsAndConnectionActions() {
        val first = RememberedDevice("offline-first", "TV A", ConnectionMethod.TCP,
            host = "192.0.2.7", runtimePort = 19883, lastConnectedAt = 1)
        val second = first.copy(id = "offline-second", name = "TV B", runtimePort = 19884)
        val state = RemoteUiState(history = listOf(first, second), selected = first.id)
        val selected = mutableListOf<Int?>()
        compose.setContent {
            RemoteTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    deviceListEntries(state).forEach { entry ->
                        UnifiedDeviceRow(entry, state, onConnect = { selected += entry.history.single().runtimePort },
                            onRename = { _, _ -> error("Unexpected rename") }, onForget = { error("Unexpected forget") })
                    }
                }
            }
        }
        compose.onNodeWithText("已保存服务 · 19883").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("连接").onFirst().performClick()
        compose.onNodeWithText("已保存服务 · 19884").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("连接").onLast().performClick()
        compose.runOnIdle { assertEquals(listOf(19883, 19884), selected) }
    }

    @Test fun wirelessDiscoveryOpensPairingWithAdvertisedConnectionPort() {
        val state = RemoteUiState(
            history = listOf(RememberedDevice("lan-fixture", "Saved LAN fixture", ConnectionMethod.TCP,
                host = "192.0.2.7", runtimePort = 19883, lastConnectedAt = 1)),
            adbDevices = listOf(DiscoveredAdbDevice("192.0.2.7", port = 44321, wireless = true)),
        )
        val model = compose.activityRule.scenario.let { scenario ->
            lateinit var result: RemoteViewModel
            scenario.onActivity { result = androidx.lifecycle.ViewModelProvider(it)[RemoteViewModel::class.java] }
            result
        }
        compose.setContent {
            val modelState by model.state.collectAsState()
            RemoteTheme { Devices(state.copy(busy = modelState.status != "已取消"), model) }
        }

        compose.onNodeWithText("无线调试 · 44321").performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("连接") and hasAnyAncestor(hasTestTag("device-row-192.0.2.7"))).assertIsDisplayed()
        compose.onNodeWithText("无线配对").performScrollTo().assertIsEnabled().performClick()
        compose.waitUntil(5_000) { model.state.value.status == "已取消" }
        compose.onNodeWithTag("runtime-host").performScrollTo().assertTextContains("192.0.2.7")
        compose.onNodeWithText("44321").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("runtime-port").performScrollTo().assertTextContains("19883")
        compose.onNodeWithText("连接并部署").performScrollTo().assertIsNotEnabled()
    }

    @Test fun anonymousDiscoveryMergedWithSavedRowChecksTheSavedIdentity() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(alignedRuntimeStatusFixture(
                """{"version":"fixture","protocol":1,"deviceId":"replacement","tools":[]}""",
            )))
            server.start()
            val saved = RememberedDevice("saved", "Saved fixture", ConnectionMethod.TCP,
                host = "127.0.0.1", runtimePort = server.port, lastConnectedAt = 1)
            val service = DiscoveredService("Anonymous fixture", "127.0.0.1", server.port, emptyMap())
            lateinit var model: RemoteViewModel
            compose.activityRule.scenario.onActivity { activity ->
                model = ViewModelProvider(activity)[RemoteViewModel::class.java]
            }
            compose.setContent {
                RemoteTheme { Devices(RemoteUiState(history = listOf(saved), discovered = listOf(service)), model) }
            }
            compose.onNodeWithText("Saved fixture").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("连接").performScrollTo().performClick()
            compose.waitUntil(10_000) {
                !model.state.value.busy && model.state.value.status.contains("设备标识已改变")
            }
            assertFalse(model.state.value.connected)
            assertFalse(model.state.value.reconnecting)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun modelsAddressFallbacksAndSavedNamesFitNarrowLargeTextInBothThemes() {
        val state = RemoteUiState(
            history = listOf(RememberedDevice("saved", "Original model", ConnectionMethod.TCP,
                host = "192.0.2.3", lastConnectedAt = 1, displayName = "客厅电视")),
            adbDevices = listOf(DiscoveredAdbDevice("192.0.2.1", model = "Living Room Android TV"),
                DiscoveredAdbDevice("192.0.2.2", port = 65533), DiscoveredAdbDevice("192.0.2.3", model = "Hardware model")),
        )
        var dark by mutableStateOf(false)
        val connections = mutableListOf<String>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.5f)) {
                RemoteTheme(darkTheme = dark) {
                    Column(Modifier.width(320.dp).height(640.dp).background(RemoteColors.Surface)
                        .verticalScroll(rememberScrollState())) {
                        deviceListEntries(state).forEach { entry ->
                            UnifiedDeviceRow(entry, state, onConnect = { connections += entry.host },
                                onRename = { _, _ -> error("Unexpected rename") }, onForget = { error("Unexpected forget") })
                        }
                    }
                }
            }
        }
        for (mode in listOf(false, true)) {
            compose.runOnIdle { dark = mode }
            for ((host, name) in listOf("192.0.2.1" to "Living Room Android TV",
                "192.0.2.2" to "Android 设备 · 192.0.2.2", "192.0.2.3" to "客厅电视")) {
                compose.onNodeWithText(name).performScrollTo().assertIsDisplayed()
                val action = if (host == "192.0.2.3") "连接" else "连接并部署"
                val connect = compose.onNode(hasText(action) and hasAnyAncestor(hasTestTag("device-row-$host")))
                connect.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
            }
            compose.onNodeWithText("ADB · 65533").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Hardware model").assertDoesNotExist()
            compose.onNodeWithContentDescription("管理 客厅电视").performScrollTo().performClick()
            val rename = compose.onNodeWithText("修改显示名")
            val remove = compose.onNodeWithText("从已保存记录移除")
            rename.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            remove.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            val renameBounds = rename.fetchSemanticsNode().boundsInRoot
            val removeBounds = remove.fetchSemanticsNode().boundsInRoot
            assertEquals(renameBounds.top, removeBounds.top, 1f)
            assertEquals(renameBounds.bottom, removeBounds.bottom, 1f)
            org.junit.Assert.assertTrue(renameBounds.right <= removeBounds.left)
            compose.onNodeWithText("忘记已保存记录").assertDoesNotExist()
            val output = File(requireNotNull(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null)),
                "device-names-${if (mode) "dark" else "light"}.png")
            output.outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
            compose.onNodeWithContentDescription("管理 客厅电视").performScrollTo().performClick()
        }
        compose.runOnIdle { assertEquals(List(2) { listOf("192.0.2.1", "192.0.2.2", "192.0.2.3") }.flatten(), connections) }
    }
}
