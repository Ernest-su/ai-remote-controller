package ernest.airc

import android.graphics.Bitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Local WS fixture verifies text submission and feedback/navigation and captures review images. */
@RunWith(AndroidJUnit4::class)
class RemoteExecutionUiTest {
    val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: org.junit.rules.TestRule = org.junit.rules.RuleChain.outerRule(DeviceHistoryIsolation()).around(compose)
    private fun withPreview(adbPort: Int? = null, modelConfigured: Boolean = true, holdDeviceInfo: Boolean = false,
        rejectText: Boolean = false, lowPreview: Boolean = false, textReply: CountDownLatch? = null, action: (RemoteViewModel, List<RuntimeRequest>) -> Unit) {
        val types = CopyOnWriteArrayList<RuntimeRequest>()
        val languages = CopyOnWriteArrayList<String?>()
        val server = MockWebServer()
        val tools = if (lowPreview) """["screen.preview_start","screen.preview_stop"]""" else "[]"
        val previewId = "e80d30bd-c846-4c48-ae32-5d605b0601bd"
        val previewPath = "/preview/$previewId"
        val frameBytes = if (lowPreview) {
            val png = java.io.ByteArrayOutputStream().also { bytes ->
                Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).also {
                    it.compress(Bitmap.CompressFormat.PNG, 100, bytes)
                    it.recycle()
                }
            }.toByteArray()
            okio.Buffer().writeUtf8("AIRCPRV1")
                .writeInt(1).writeInt(2).writeInt(2).writeInt(png.size).writeLong(0).write(png)
        } else null
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                languages.add(request.getHeader("Accept-Language"))
                return when (request.path) {
                    "/status" -> MockResponse().setBody(alignedRuntimeStatusFixture("""{"version":"0.1.0","protocol":1,"deviceId":"ui-preview-fixture","name":"客厅电视","tools":$tools,"modelConfigured":$modelConfigured,"uid":2000}"""))
                    previewPath -> if (frameBytes != null) {
                        MockResponse().setHeader("Content-Type", "application/x-airc-preview")
                            .setBody(frameBytes.clone().writeInt(1).writeInt(0).writeInt(0).writeInt(0).writeLong(0))
                            .throttleBody(frameBytes.size, 4, java.util.concurrent.TimeUnit.SECONDS)
                    } else MockResponse().setResponseCode(404)
                    "/ws" -> MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                        override fun onMessage(webSocket: WebSocket, text: String) {
                            val message = Json.parseToJsonElement(text).jsonObject
                            val request = Json.decodeFromString<RuntimeRequest>(text)
                            types.add(request)
                            if (holdDeviceInfo && request.tool == "device.info") return
                            if (rejectText && request.type == "text") {
                                webSocket.send("""{"id":${message.getValue("id")},"protocol":1,"ok":false,"error":"目标拒绝文字任务"}""")
                                return
                            }
                            if (request.type == "text" && textReply?.await(15, TimeUnit.SECONDS) == false) return
                            val result = when {
                                request.tool == "screen.preview_start" -> Json.encodeToString(
                                    ScreenPreviewDescriptor(previewId, previewPath, "application/x-airc-preview", "airc-png-v1", 1000, 60, 30, MAX_PREVIEW_FRAME_BYTES),
                                )
                                message.getValue("type").jsonPrimitive.content == "text" -> "文字指令已执行"
                                else -> ""
                            }
                            webSocket.send("""{"id":${message.getValue("id")},"protocol":1,"ok":true,"result":${Json.encodeToString(result)}}""")
                        }
                    })
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        lateinit var model: RemoteViewModel
        compose.runOnUiThread {
            model = ViewModelProvider(compose.activity)[RemoteViewModel::class.java]
            model.discovered(DiscoveredService("UI preview", "127.0.0.1", server.port, emptyMap()), adbPort)
        }
        try {
            compose.waitUntil(10_000) { model.state.value.connected && !model.state.value.busy }
            val tag = compose.activity.resources.configuration.locales[0].language
            assertEquals(listOf(if (tag == "zh") "zh" else "en", if (tag == "zh") "zh" else "en"), languages.take(2))
            action(model, types)
        } finally {
            compose.runOnUiThread { model.disconnect() }
            compose.waitUntil(10_000) { !model.state.value.connected }
            server.shutdown()
            DeviceStore(InstrumentationRegistry.getInstrumentation().targetContext).remove("ui-preview-fixture")
        }
    }
    @Test fun lowFramePreviewWorksWhenAdbMirrorCannotStart() = withPreview(lowPreview = true) { _, requests ->
        exerciseLowFramePreview()
        compose.waitUntil(5_000) { requests.any { it.tool == "screen.preview_stop" } }
    }

    @Test fun disconnectClosesFullscreenLowPreviewAndRemovesTheLastFrame() = withPreview(lowPreview = true) { model, _ ->
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithTag("feature-screenshot").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("开始屏幕预览").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("开始屏幕预览").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("screen-preview-image").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("全屏预览").performScrollTo().performClick()
        compose.onNodeWithTag("fullscreen-screen-preview").assertIsDisplayed()
        compose.runOnUiThread { model.disconnect() }
        compose.waitUntil(10_000) { !model.state.value.connected && model.screenPreview.state.value.frame == null }
        compose.onNodeWithTag("fullscreen-screen-preview").assertDoesNotExist()
        compose.onNodeWithTag("screen-preview-image").assertDoesNotExist()
    }

    @Test fun changingMirrorQualityAfterFailureKeepsManualRetryAvailable() = withPreview(lowPreview = true) { model, _ ->
        val original = model.ascrcpyPreview.quality.value
        val next = PreviewQuality.entries.first { it != original }
        try {
            compose.onNodeWithTag("open-menu").performClick()
            compose.onNodeWithTag("feature-screenshot").performScrollTo().performClick()
            compose.waitUntil(10_000) {
                model.ascrcpyPreview.state.value is ernest.ascrcpy.scrcpy.ScrcpyState.Failed
            }
            val failed = model.ascrcpyPreview.state.value
            val surfaceEpoch = model.ascrcpyPreview.surfaceEpoch.value
            compose.onNodeWithText(next.title).performScrollTo().performClick()
            compose.waitForIdle()
            assertEquals(next, model.ascrcpyPreview.quality.value)
            assertSame(failed, model.ascrcpyPreview.state.value)
            assertEquals(surfaceEpoch, model.ascrcpyPreview.surfaceEpoch.value)
            compose.onNodeWithTag("mirror-retry").performScrollTo().assertIsEnabled()
            compose.onNodeWithText("开始屏幕预览").performScrollTo().assertIsEnabled()
        } finally {
            compose.runOnUiThread { model.ascrcpyPreview.selectQuality(original) }
        }
    }

    @Test fun lowFramePreviewFromAnExplicitLanTarget() {
        val args = InstrumentationRegistry.getArguments()
        val host = args.getString("previewTargetHost")
        val port = args.getString("previewTargetPort")?.toIntOrNull()
        org.junit.Assume.assumeTrue("Explicit LAN test target required", !host.isNullOrBlank() && port != null && port in 1..65535)
        lateinit var model: RemoteViewModel
        compose.runOnUiThread {
            model = ViewModelProvider(compose.activity)[RemoteViewModel::class.java]
            model.connectLan(checkNotNull(host), checkNotNull(port))
        }
        try {
            compose.waitUntil(15_000) { model.state.value.connected && !model.state.value.busy }
            exerciseLowFramePreview(checkRemoteControls = true)
            compose.waitUntil(7_000) { !model.screenPreview.state.value.running && !model.screenPreview.state.value.stopping }
            assertNotNull(model.screenPreview.state.value.frame)
        } finally {
            compose.runOnUiThread { model.disconnect() }
        }
    }

    private fun exerciseLowFramePreview(checkRemoteControls: Boolean = false) {
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithTag("feature-screenshot").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("开始屏幕预览").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("开始屏幕预览").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("screen-preview-image").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("全屏预览").performScrollTo().performClick()
        compose.onNodeWithTag("fullscreen-screen-preview").assertIsDisplayed()
        compose.onNodeWithTag("screen-preview-tv-input").assertIsEnabled()
        val remote = compose.onNodeWithTag("screen-preview-toggle-remote").assertTextEquals("悬浮遥控")
        if (checkRemoteControls) {
            compose.onNodeWithTag("screen-preview-tv-input").performClick()
            compose.onNodeWithTag("low-preview-tv-input").assertIsDisplayed()
            compose.onNodeWithTag("low-preview-tv-input-close").performClick()
            remote.performClick().assertTextEquals("收起遥控")
            remote.performClick().assertTextEquals("悬浮遥控")
        }
        compose.onNodeWithText("退出全屏").performClick()
        compose.onNodeWithTag("fullscreen-screen-preview").assertDoesNotExist()
        compose.onNodeWithText("停止屏幕预览").performScrollTo().performClick()
    }

    @Test fun screenOnFlagFollowsRemotePageAndActivityLifecycle() = withPreview { model, _ ->
        val activity = compose.activity
        val preferences = activity.getSharedPreferences("remote-controls", 0)
        val original = model.state.value.keepAwake
        val hadPreference = preferences.contains("keep-awake")
        fun hasScreenOn(view: android.view.View): Boolean =
            view.keepScreenOn || (view is android.view.ViewGroup && (0 until view.childCount).any {
                hasScreenOn(view.getChildAt(it))
            })
        fun assertScreenOn(expected: Boolean) {
            compose.runOnUiThread { assertEquals(expected, hasScreenOn(activity.window.decorView)) }
        }
        try {
            compose.runOnUiThread { model.setKeepAwake(true) }
            compose.waitForIdle()
            assertScreenOn(true)
            compose.onNodeWithTag("device-status").performClick()
            compose.onNodeWithTag("devices-page").assertIsDisplayed()
            assertScreenOn(false)
            compose.onNodeWithTag("navigate-back").performClick()
            compose.onNodeWithTag("remote-page").assertIsDisplayed()
            assertScreenOn(true)
            compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            assertScreenOn(false)
            compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            compose.waitForIdle()
            assertScreenOn(true)
        } finally {
            compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            compose.runOnUiThread { model.setKeepAwake(original) }
            if (!hadPreference) preferences.edit().remove("keep-awake").commit()
        }
    }

    @Test fun homeVolumeRequiresTargetCapabilitiesEvenWhenConnected() = withPreview { model, requests ->
        assertTrue(model.state.value.connected)
        compose.onNodeWithContentDescription("静音").assertIsNotEnabled()
        compose.onNodeWithTag("remote-volume-slider").assertIsNotEnabled()
        assertFalse(requests.any { it.tool == "media.volume" || it.tool == "remote.key" })
    }

    @Test fun unconfiguredStatusPreservesComposerButDisablesSubmitUntilConfigured() = withPreview(modelConfigured = false) { model, requests ->
        compose.onNodeWithTag("remote-command-input").assertIsDisplayed()
        compose.onNodeWithTag("remote-send-command").assertIsNotEnabled()
        compose.onNodeWithTag("remote-model-required").assertIsDisplayed().assertHasNoClickAction()
        compose.runOnUiThread { model.configure("https://fixture.invalid/v1", "fixture-key", "fixture-model") }
        compose.waitUntil(10_000) { model.state.value.modelConfigured && !model.state.value.busy }
        compose.onNodeWithTag("remote-model-required").assertDoesNotExist()
        compose.onNodeWithTag("remote-command-input").assertIsDisplayed()
        compose.onNodeWithTag("remote-send-command").assertIsDisplayed().assertIsNotEnabled()
        assertFalse(requests.any { it.type == "text" })
    }

    @Test fun everyPreviewVisitAutomaticallyStartsButLeavingStopsCapture() = withPreview { model, _ ->
        repeat(2) {
            compose.onNodeWithTag("open-menu").let { menu -> if(it==0) menu.performClick() }
            compose.onNodeWithTag("feature-screenshot").performScrollTo().performClick()
            // This runtime-only fixture has no saved ADB port: attempting preview must fail once.
            try {
                compose.waitUntil(10000) { model.ascrcpyPreview.state.value is ernest.ascrcpy.scrcpy.ScrcpyState.Failed }
            } catch(error: Exception) {
                throw AssertionError("Visit $it: preview=${model.ascrcpyPreview.state.value}, connected=${model.state.value.connected}, busy=${model.state.value.busy}",error)
            }
            compose.onNodeWithTag("navigate-back").performClick()
            compose.waitForIdle()
            assertEquals(ernest.ascrcpy.scrcpy.ScrcpyState.Idle,model.ascrcpyPreview.state.value)
        }
    }

    @Test fun mediaPollingResumesAfterReplacingAnUnansweredQuery()=withPreview { model, _ ->
        val oldStarted=CompletableDeferred<Unit>()
        val nextStarted=CompletableDeferred<Unit>()
        val servers=listOf(MockWebServer(),MockWebServer())
        for ((index,server) in servers.withIndex()) {
            server.dispatcher=object:Dispatcher(){override fun dispatch(request:RecordedRequest):MockResponse=when(request.path){
                "/status"->MockResponse().setBody(alignedRuntimeStatusFixture("""{"version":"fixture","protocol":1,"deviceId":"ui-preview-fixture","tools":["media.status"],"modelConfigured":true}"""))
                "/ws"->MockResponse().withWebSocketUpgrade(object:WebSocketListener(){override fun onMessage(socket:WebSocket,text:String){
                    val request=Json.parseToJsonElement(text).jsonObject
                    if(index==0){oldStarted.complete(Unit);return}
                    nextStarted.complete(Unit)
                    socket.send(Json.encodeToString(RuntimeResponse(request.getValue("id").jsonPrimitive.content, true,
                        result = """{"sessions":[{"packageName":"fixture","active":true,"state":3}]}""")))
                }})
                else->MockResponse().setResponseCode(404)
            }};server.start()
        }
        try {
            compose.runOnUiThread{model.discovered(DiscoveredService("held media","127.0.0.1",servers[0].port,emptyMap()))}
            compose.waitUntil(10000){oldStarted.isCompleted&&!model.state.value.busy}
            compose.runOnUiThread{model.discovered(DiscoveredService("new media","127.0.0.1",servers[1].port,emptyMap()))}
            compose.waitUntil(10000){nextStarted.isCompleted&&model.mediaControl.state.value.loaded&&!model.state.value.busy}
            compose.onNodeWithText("正在播放").assertIsDisplayed()
            assertTrue(model.state.value.connected)
        }finally{
            compose.runOnUiThread{model.disconnect()}
            compose.waitUntil(10000){!model.state.value.connected}
            servers.forEach{it.shutdown()}
        }
    }

    @Test fun staleSuccessAndErrorCannotOverwriteFeedbackAfterDisconnect() {
        for (fails in listOf(false,true)) withPreview { model, _ ->
            val pending=CompletableDeferred<Unit>()
            val finished=CompletableDeferred<Unit>()
            val action:suspend()->String={
                withContext(NonCancellable){pending.await()}
                finished.complete(Unit)
                if(fails)error("stale failure") else "stale success"
            }
            val execute=RemoteViewModel::class.java.declaredMethods.single{it.name=="execute"}.apply{isAccessible=true}
            compose.runOnUiThread {execute.invoke(model,null,action)}
            compose.runOnUiThread {model.disconnect()}
            compose.waitUntil(10000){!model.state.value.connected}
            compose.runOnUiThread {model.showMessage("current feedback");pending.complete(Unit)}
            compose.waitUntil(10000){finished.isCompleted}
            compose.waitForIdle()
            assertEquals("current feedback",model.state.value.output)
        }
    }

    @Test fun executionResultsReturnToHomeAfterRecreationAndDeviceVisit() = withPreview { model, _ ->
        compose.runOnUiThread { model.showMessage("完整结果测试") }
        compose.onNodeWithText("查看执行结果").performScrollTo().performClick()
        compose.onNodeWithTag("results-page").assertIsDisplayed()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("device-status").performClick()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("results-page").assertIsDisplayed()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("remote-page").assertIsDisplayed()
    }

    @Test fun feedbackRestartsFiveSecondTimerAndPlaybackReturnsWithoutMovingKeys() = withPreview { model, _ ->
        compose.onNodeWithTag("remote-playback").assertIsDisplayed()
        val inputBounds = compose.onNodeWithTag("remote-text-controls").fetchSemanticsNode().boundsInRoot
        compose.runOnUiThread { model.showMessage("第一次状态") }
        compose.mainClock.advanceTimeBy(32)
        compose.onNodeWithText("第一次状态").assertIsDisplayed()
        compose.onNodeWithTag("remote-media-controls").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(4_000)
        compose.runOnUiThread { model.showMessage("第二次状态") }
        compose.mainClock.advanceTimeBy(32)
        compose.mainClock.advanceTimeBy(2_000)
        compose.onNodeWithText("第二次状态").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(3_100)
        compose.onNodeWithTag("remote-playback").assertIsDisplayed()
        compose.onNodeWithTag("remote-media-controls").performScrollTo().assertIsDisplayed()
        assertEquals(inputBounds, compose.onNodeWithTag("remote-text-controls").fetchSemanticsNode().boundsInRoot)
    }

    @Test fun rejectedTextPreservesTheDraftAcrossBothCommandSurfaces() = withPreview(rejectText = true) { model, _ ->
        compose.onNodeWithTag("remote-command-input").performTextInput("保留这条草稿")
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithTag("feature-text").performClick()
        compose.onNodeWithTag("text-command-input").assertTextContains("保留这条草稿")
        compose.onNodeWithText("发送指令").performScrollTo().performClick()
        compose.waitUntil(10_000) { model.state.value.feedback.phase == FeedbackPhase.ERROR && !model.state.value.submitting }
        compose.onNodeWithTag("text-command-input").assertTextContains("保留这条草稿")
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("remote-command-input").assertTextContains("保留这条草稿")
    }

    @Test fun acceptedTextDoesNotClearANewDraftWithTheSameText() {
        val reply = CountDownLatch(1)
        withPreview(textReply = reply) { model, requests ->
            try {
                compose.onNodeWithTag("open-menu").performClick()
                compose.onNodeWithTag("feature-text").performClick()
                val field = compose.onNodeWithTag("text-command-input")
                field.performTextInput("再次打开设置")
                compose.onNodeWithText("发送指令").performScrollTo().performClick()
                compose.waitUntil(5_000) { requests.any { it.type == "text" } && model.state.value.submitting }
                field.performScrollTo().performTextReplacement("另一条草稿")
                field.performTextReplacement("再次打开设置")
                reply.countDown()
                compose.waitUntil(5_000) { !model.state.value.submitting }
                field.assertTextContains("再次打开设置")
                assertEquals(1, requests.count { it.type == "text" })
            } finally {
                reply.countDown()
            }
        }
    }

    @Test fun remoteInputSendsOnlyTextAndPreservesDraftAcrossNavigationAndRotation() = withPreview { model, requests ->
        compose.onNodeWithTag("remote-send-command").assertIsNotEnabled()
        compose.onNodeWithTag("remote-command-input").performTextInput("打开设置")
        compose.onNodeWithTag("device-status").performClick()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("remote-command-input").assertTextContains("打开设置")
        // Recreating the activity keeps the same ViewModel and active fixture connection.
        compose.onNodeWithTag("remote-send-command").performClick()
        compose.waitUntil(10_000) { requests.any { it.type == "text" && it.text == "打开设置" } && !model.state.value.submitting }
        compose.onNodeWithTag("remote-command-input").assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        compose.onNodeWithTag("remote-command-input").performTextInput("返回主页")
        compose.onNodeWithTag("remote-command-input").performImeAction()
        compose.waitUntil(10_000) { requests.any { it.type == "text" && it.text == "返回主页" } && !model.state.value.submitting }
        compose.onNodeWithTag("remote-send-command").assertIsNotEnabled()
        assertEquals(2, requests.count { it.type == "text" })
        assertTrue(requests.filter { it.type == "text" }.all { it.progress })
        assertTrue(requests.none { it.type.startsWith("audio") })
        compose.onNodeWithContentDescription("按住说话").assertDoesNotExist()
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithTag("feature-model").performClick()
        compose.onNodeWithText("语音识别模型").assertDoesNotExist()
    }
    @Test fun expiredFeedbackDoesNotReappearAfterNavigationAndRecreation() = withPreview { model, _ ->
        compose.runOnUiThread { model.text("fixture task") }
        compose.waitUntil(10_000) { model.state.value.feedback.phase == FeedbackPhase.COMPLETE && model.state.value.feedback.text.isNotBlank() }
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithText("已收到操作反馈").assertDoesNotExist()
        Thread.sleep(5200)
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithText("已收到操作反馈").assertDoesNotExist()
        compose.onNodeWithTag("remote-feedback").assertDoesNotExist()
        compose.onNodeWithTag("remote-playback").assertExists()
    }

    @Test fun leavingDeviceDetailsCancelsPendingHardwareQuery() = withPreview(holdDeviceInfo = true) { model, requests ->
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithTag("feature-device_info").performScrollTo().performClick()
        compose.onNodeWithText("刷新设备信息").performScrollTo().performClick()
        compose.waitUntil(5_000) { requests.any { it.tool == "device.info" } }
        compose.onNodeWithText("正在查询…").assertExists()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.waitUntil(5_000) { !model.state.value.deviceInfoLoading }
        compose.onNodeWithTag("feature-device_info").performScrollTo().performClick()
        compose.onNodeWithText("刷新设备信息").performScrollTo().assertIsEnabled()
    }

    @Test fun modelPageHidesPreviousTargetsConfigurationAfterDisconnect() = withPreview { model, _ ->
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithTag("feature-model").performScrollTo().performClick()
        compose.onNodeWithTag("clear-target-model").performScrollTo().assertIsEnabled()
        compose.runOnUiThread { model.disconnect() }
        compose.waitUntil(5_000) { !model.state.value.connected }
        compose.onNodeWithTag("clear-target-model").assertDoesNotExist()
        compose.onNodeWithText("更新到目标设备").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("model-name").performScrollTo().assertIsEnabled()
    }

    @Test fun disconnectClearsLiveDeviceIdentityAndVersionFromDeviceDetails() = withPreview { model, _ ->
        val version = requireNotNull(model.state.value.version)
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithTag("feature-device_info").performScrollTo().performClick()
        compose.onNodeWithText(version).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("ui-preview-fixture").performScrollTo().assertIsDisplayed()

        compose.runOnUiThread { model.disconnect() }
        compose.waitUntil(5_000) { !model.state.value.connected }
        compose.onNodeWithText("尚未选择设备").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(version).assertDoesNotExist()
        compose.onNodeWithText("ui-preview-fixture").assertDoesNotExist()
        compose.onNodeWithText("刷新设备信息").performScrollTo().assertIsNotEnabled()
    }

    @Test fun lanOnlyServiceManagementExplainsAdbRequirement() = withPreview { _, _ ->
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithTag("feature-service").performClick()
        compose.onNodeWithText("请先在设备页通过 ADB 连接目标设备，服务管理需要已授权的 ADB 连接。").assertExists()
        compose.onNodeWithText("安装 / 更新服务").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("检查在线版本").performScrollTo().assertIsEnabled()
        compose.onNodeWithText("安装在线版本").assertDoesNotExist()
        compose.onNodeWithText("停止目标服务").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("service-open-devices").performScrollTo().performClick()
        compose.onNodeWithTag("devices-page").assertIsDisplayed()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("service-page").assertIsDisplayed()
    }

    @Test fun lanOnlyPermissionPreferenceIsSavedWithoutRestartingCurrentService() = withPreview { model, _ ->
        val preferences = compose.activity.getSharedPreferences("runtime-release", 0)
        val original = model.state.value.preferRoot
        val hadPreference = preferences.contains("prefer-root")
        try {
            compose.onNodeWithTag("open-menu").performClick()
            compose.onNodeWithTag("feature-permissions").performScrollTo().performClick()
            compose.onNodeWithTag("prefer-root").performScrollTo().performClick()
            compose.waitUntil(10_000) {
                !model.state.value.savingRootPreference &&
                    model.state.value.rootPreferenceFeedback.startsWith("已保存")
            }
            compose.onNodeWithText("已保存，将在下次通过 ADB 部署时应用").performScrollTo().assertIsDisplayed()
            assertEquals(!original, preferences.getBoolean("prefer-root", original))
            assertTrue(model.state.value.connected)
            compose.onNodeWithText("ADB shell").assertExists()
        } finally {
            preferences.edit().apply {
                if (hadPreference) putBoolean("prefer-root", original) else remove("prefer-root")
            }.commit()
        }
    }

    @Test fun servicePageShowsVersionRepositoryActionAndCancellableStop() = withPreview(adbPort = 5555) { model, _ ->
        compose.onNodeWithTag("open-menu").performClick()
        compose.onNodeWithTag("feature-service").performClick()
        compose.onNodeWithTag("manage-service-card").assertExists()
        compose.onNodeWithText("服务端版本").assertIsDisplayed()
        compose.onNodeWithText(requireNotNull(model.state.value.version)).assertIsDisplayed()
        compose.onNode(hasText("客厅电视") and hasAnyAncestor(hasTestTag("manage-service-card")))
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("GitHub 在线版本").performScrollTo().assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("发布清单 HTTPS 地址").assertDoesNotExist()
        compose.onNodeWithText("设备端服务").assertDoesNotExist()
        compose.onNodeWithText("执行结果").assertDoesNotExist()
        compose.onNodeWithText("停止目标服务").performScrollTo().performClick()
        compose.onNodeWithText("停止目标服务？").assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("停止目标服务？").assertDoesNotExist()
    }

    @Test fun connectedStatusStillOpensDevicesAndCaptureReferenceScreens() = withPreview { _, _ ->
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun screenshot(name: String) {
            compose.waitForIdle()
            val file = File(instrumentation.targetContext.getExternalFilesDir(null), "$name.png")
            // Let native press ripples and the window compositor settle before PixelCopy.
            instrumentation.waitForIdleSync()
            Thread.sleep(300)
            val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        compose.onNodeWithTag("remote-page").assertIsDisplayed()
        compose.onNodeWithText("已连接").assertIsDisplayed()
        screenshot("ui-preview-remote")
        compose.onNodeWithTag("device-status").performClick()
        compose.onNodeWithTag("devices-page").assertIsDisplayed()
        screenshot("ui-preview-devices")
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("open-menu").performClick()
        screenshot("ui-preview-menu")
        compose.onNodeWithTag("feature-permissions").performClick()
        compose.onNodeWithText("ADB shell").assertIsDisplayed()
    }
}
