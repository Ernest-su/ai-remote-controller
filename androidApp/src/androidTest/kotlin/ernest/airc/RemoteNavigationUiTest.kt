package ernest.airc

import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import kotlinx.serialization.json.*
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Navigation uses the real activity; these tests never connect or deploy to an external target. */
@RunWith(AndroidJUnit4::class)
class RemoteNavigationUiTest {
    val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: org.junit.rules.TestRule = org.junit.rules.RuleChain.outerRule(DeviceHistoryIsolation()).around(compose)

    @Test fun dynamicSurfaceRecreatesWithoutStartingOfflineCapture() {
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithTag("feature-screenshot").performScrollTo().performClick()
        compose.onNodeWithTag("screen-mirror-image").assertExists()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("screen-mirror-image").assertExists()
        compose.onNodeWithText("开始屏幕镜像").assertDoesNotExist()
    }

    @Test fun ascrcpyAppParametersSurviveRotationAndReturnWithoutCapture() {
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithTag("feature-screenshot").performScrollTo().performClick()
        compose.onNodeWithText("1920 · 8 Mbps · 60 fps").assertDoesNotExist()
        compose.onNodeWithTag("mirror-toggle-remote").performScrollTo().assertExists()
        compose.onNodeWithText("开始屏幕镜像").assertDoesNotExist()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("1920 · 8 Mbps · 60 fps").assertDoesNotExist()
        compose.onNodeWithTag("mirror-toggle-remote").performScrollTo().assertExists()
        compose.onNodeWithText("停止屏幕镜像").assertDoesNotExist()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("feature-menu").assertIsDisplayed()
    }
    @Test fun gamepadRotationKeepsUnifiedOfflineControlsNeutral() {
        compose.onNodeWithTag("open-remote-types").performClick()
        compose.onNodeWithTag("remote-type-gamepad").performScrollTo().performClick()
        compose.onNodeWithTag("virtual-button-a").assertIsNotEnabled()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("virtual-stick-left").assertExists()
        compose.onNodeWithTag("virtual-stick-right").assertExists()
        compose.onNodeWithTag("virtual-button-a").assertIsNotEnabled()
        compose.onNodeWithContentDescription("开始手柄").assertIsNotEnabled()
        compose.onNodeWithTag("gamepad-advanced").assertDoesNotExist()
        compose.onNodeWithTag("device-status").performClick()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("gamepad-page").assertExists()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("remote-types-page").assertIsDisplayed()
    }
    @Test fun ascrcpyReplacesLegacyPngPreviewAfterRotation() {
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithTag("feature-screenshot").performScrollTo().performClick()
        compose.onNodeWithText("间隔 2 秒").assertDoesNotExist()
        compose.onNodeWithText("开始屏幕预览").assertDoesNotExist()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("1920 · 8 Mbps · 60 fps").assertDoesNotExist()
        compose.onNodeWithTag("mirror-toggle-remote").performScrollTo().assertExists()
        compose.onNodeWithText("停止屏幕预览").assertDoesNotExist()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("feature-menu").assertIsDisplayed()
    }
    @Test fun offlineMediaControlSurvivesRotationAndBackReturnsThroughMenu() {
        compose.onNodeWithTag("open-remote-types").performClick()
        compose.onNodeWithTag("remote-type-media_control").performScrollTo().performClick()
        compose.onNodeWithText("设备未连接").assertIsDisplayed()
        compose.onNodeWithTag("media-precise-toggle").assertDoesNotExist()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("设备未连接").assertIsDisplayed()
        compose.onNodeWithTag("media-precise-toggle").assertDoesNotExist()
        compose.onNodeWithTag("device-status").performClick()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("media-control-page").assertIsDisplayed()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("remote-types-page").assertIsDisplayed()
    }

    @Test fun connectionStatusOpensDeviceManagementAndBackReturnsHome() {
        compose.onNodeWithTag("remote-page").assertIsDisplayed()
        compose.onNodeWithText("应用包名").assertDoesNotExist()
        compose.onNodeWithText("查看应用列表").assertDoesNotExist()
        compose.onNodeWithTag("device-status").performClick()
        compose.onNodeWithTag("devices-page").assertIsDisplayed()
        compose.onNodeWithText("诊断服务连接").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("连接并部署").assertDoesNotExist()
        compose.onNodeWithTag("connection-expand").performScrollTo().performClick()
        compose.onNodeWithText("连接并部署").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("connection-expand").performScrollTo().performClick()
        compose.onNodeWithText("连接并部署").assertDoesNotExist()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("remote-page").assertIsDisplayed()
    }
    @Test fun wirelessPairingQrCanBeCancelledAndBackKeepsDevicePage() {
        compose.onNodeWithTag("device-status").performClick()
        compose.onNodeWithTag("connection-expand").performScrollTo().performClick()
        compose.onNodeWithText("二维码").performScrollTo().performClick()

        compose.onNodeWithText("显示配对二维码").performScrollTo().performClick()
        compose.onNodeWithContentDescription("目标设备扫描此二维码完成配对").assertIsDisplayed()
        compose.onNodeWithText("取消").performScrollTo().performClick()
        compose.onNodeWithTag("wireless-pairing-qr").assertDoesNotExist()

        compose.onNodeWithText("显示配对二维码").performScrollTo().performClick()
        compose.onNodeWithTag("wireless-pairing-qr").assertIsDisplayed()
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithTag("wireless-pairing-qr").assertDoesNotExist()
        compose.onNodeWithTag("devices-page").assertIsDisplayed()
    }

    @Test fun remoteTypePickerRestoresAndKeepsStandardRemoteDraft() {
        configuredOfflineComposer(compose)
        compose.onNodeWithTag("remote-command-input").performTextInput("保留遥控草稿")
        compose.onNodeWithTag("open-remote-types").performClick()
        compose.onNodeWithTag("remote-types-page").assertIsDisplayed()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("remote-type-touchpad").performClick()
        compose.onNodeWithTag("touchpad-page").assertIsDisplayed()
        compose.onNodeWithTag("open-remote-types").performClick()
        compose.onNodeWithTag("remote-type-remote").performClick()
        compose.onNodeWithTag("remote-command-input").assertTextContains("保留遥控草稿")
        compose.onNodeWithTag("open-menu").performClick()
        listOf("touchpad", "keypad", "media_control", "gamepad").forEach {
            compose.onNodeWithTag("feature-$it").assertDoesNotExist()
        }
    }

    @Test fun allFeaturesOpenAndReturnToTheGrid() {
        compose.onNodeWithTag("remote-status").assertIsDisplayed()
        compose.onNodeWithTag("remote-media-controls").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("播放 / 暂停").assertIsNotEnabled()
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithTag("feature-media").assertDoesNotExist()
        val destinations = listOf(
            "apps" to "apps-page", "text" to "text-page",
            "model" to "model-page", "service" to "service-page", "permissions" to "permissions-page",
            "device_info" to "device-info-page", "results" to "results-page", "help" to "help-page",
            "screenshot" to "screenshot-page", "files" to "files-page", "schedules" to "schedule-page",
            "settings" to "settings-page", "about" to "about-page", "app_catalog" to "app-catalog-page",
        )
        for ((feature, page) in destinations) {
            compose.onNodeWithTag("feature-$feature").performScrollTo().performClick()
            compose.onNodeWithTag(page).assertIsDisplayed()
            compose.onNodeWithTag("navigate-back").performClick()
            compose.onNodeWithTag("feature-menu").assertIsDisplayed()
        }
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("remote-page").assertIsDisplayed()
    }
    @Test fun inputPagesStayDisabledOfflineAndDeviceBackRestoresTouchpad() {
        compose.onNodeWithTag("open-remote-types").performClick()
        compose.onNodeWithTag("remote-type-touchpad").performScrollTo().performClick()
        compose.onNodeWithTag("touchpad-area").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("点击屏幕中心").performScrollTo().assertIsNotEnabled()
        val directionMode = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        directionMode.performScrollTo().performClick().assertIsOn()
        compose.onNodeWithTag("device-status").performClick()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("touchpad-page").assertIsDisplayed()
        directionMode.assertIsOn()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("remote-type-keypad").performScrollTo().performClick()
        compose.onNodeWithTag("keypad-1").assertIsNotEnabled()
        compose.onNodeWithTag("keypad-channel_up").performScrollTo().assertIsNotEnabled()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("keypad-page").assertIsDisplayed()
    }

    @Test fun appSearchSurvivesRecreationAndOfflineRefreshIsDisabled() {
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithTag("feature-apps").performScrollTo().performClick()
        compose.onNodeWithTag("apps-refresh").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("apps-search").performScrollTo().performTextInput("com.example")
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("apps-search").performScrollTo().assertTextContains("com.example")
        compose.onNodeWithTag("apps-refresh").performScrollTo().assertIsNotEnabled()
    }

    @Test fun offlineDeviceInfoRemainsBrowsableAndRefreshIsDisabledAfterRecreation() {
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithTag("feature-device_info").performScrollTo().performClick()
        compose.onNodeWithText("刷新设备信息").performScrollTo().assertIsNotEnabled()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("device-info-page").assertIsDisplayed()
        compose.onNodeWithText("刷新设备信息").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("feature-menu").assertIsDisplayed()
    }

    @Test fun systemBackAndDeviceManagementPreserveFeatureOriginAcrossRecreation() {
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithTag("feature-model").performClick()
        compose.onNodeWithTag("device-status").performClick()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("devices-page").assertIsDisplayed()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("model-page").assertIsDisplayed()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("feature-menu").assertIsDisplayed()
    }
    @Test fun screenshotPageRestoresAfterRotationAndDevicePageReturnsToIt() {
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithTag("feature-screenshot").performScrollTo().performClick()
        compose.onNodeWithText("获取 / 刷新截图").assertIsNotEnabled()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("screenshot-page").assertIsDisplayed()
        compose.onNodeWithTag("device-status").performClick()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("screenshot-page").assertIsDisplayed()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("feature-menu").assertIsDisplayed()
    }

    @Test fun capturedScreenshotKeepsItsScrollPositionAfterDevicePage() {
        val bitmap = Bitmap.createBitmap(240, 960, Bitmap.Config.ARGB_8888)
        val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        bitmap.recycle()
        val artifactId = "aafef275-6419-43b2-afd4-b2f08911755a"
        val artifact = BinaryArtifact(artifactId, "/artifacts/$artifactId", "image/png", png.size.toLong(), 240, 960, 60)
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                    "/status" -> MockResponse().setBody(alignedRuntimeStatusFixture(
                        """{"version":"fixture","protocol":1,"deviceId":"screenshot-scroll-fixture","tools":["device.screenshot"]}""",
                    ))
                    "/ws" -> MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                        override fun onMessage(webSocket: WebSocket, text: String) {
                            val message = Json.parseToJsonElement(text).jsonObject
                            val screenshot = message["tool"]?.jsonPrimitive?.content == "device.screenshot"
                            webSocket.send(buildJsonObject {
                                put("id", message.getValue("id"))
                                put("protocol", 1)
                                put("ok", screenshot)
                                if (screenshot) put("result", Json.encodeToString(artifact))
                            }.toString())
                        }
                    })
                    artifact.path -> MockResponse().setHeader("Content-Type", artifact.mimeType).setBody(Buffer().write(png))
                    else -> MockResponse().setResponseCode(404)
                }
            }
            server.start()
            lateinit var model: RemoteViewModel
            try {
                compose.runOnUiThread {
                    model = ViewModelProvider(compose.activity)[RemoteViewModel::class.java]
                    model.connectLan("127.0.0.1", server.port)
                }
                compose.waitUntil(10_000) { model.state.value.connected && !model.state.value.busy }
                compose.onNodeWithTag("open-menu").performClick()
                compose.onNodeWithTag("feature-screenshot").performScrollTo().performClick()
                compose.onNodeWithText("获取 / 刷新截图").performScrollTo().performClick()
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("screenshot-preview").fetchSemanticsNodes().isNotEmpty() }
                val page = compose.onNodeWithTag("screenshot-page")
                page.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 1000f) }
                fun position() = page.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
                val previous = position()
                assertTrue(previous > 0)
                compose.onNodeWithTag("device-status").performClick()
                compose.onNodeWithTag("navigate-back").performClick()
                compose.waitUntil(10_000) { position() == previous }
                assertEquals(previous, position(), 0f)
                compose.onNodeWithTag("device-status").performClick()
                compose.runOnUiThread { model.disconnect() }
                compose.waitUntil(10_000) { model.runtimeSession.value == null && model.screenshots.state.value.png == null }
                compose.onNodeWithTag("navigate-back").performClick()
                assertEquals(0f, position(), 0f)
                compose.onNodeWithTag("screenshot-preview").assertDoesNotExist()
            } finally {
                compose.runOnUiThread { model.disconnect() }
            }
        }
    }

    @Test fun fileBrowserRestoresAfterRotationAndDisablesOfflineRequests() {
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithTag("feature-files").performScrollTo().performClick()
        compose.onNodeWithTag("files-refresh").assertIsNotEnabled()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("files-page").assertIsDisplayed()
        compose.onNodeWithTag("device-status").performClick()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("files-page").assertIsDisplayed()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("feature-menu").assertIsDisplayed()
    }

    @Test fun textDraftSurvivesFeatureSwitchAndOfflineRemoteActionsStayDisabled() {
        compose.onNodeWithTag("remote-send-command").assertIsNotEnabled()
        compose.onNodeWithTag("remote-model-required").assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithTag("feature-text").performClick()
        compose.onNodeWithTag("text-command-input").performTextInput("打开设置")
        compose.onNodeWithTag("device-status").performClick()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithText("打开设置").assertIsDisplayed()
        compose.onNodeWithText("发送指令").assertIsNotEnabled()
    }
}
