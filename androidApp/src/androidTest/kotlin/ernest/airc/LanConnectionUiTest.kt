package ernest.airc

import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Uses only the controller's loopback address, never an external ADB target. */
class LanConnectionUiTest {
    val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: org.junit.rules.TestRule = org.junit.rules.RuleChain.outerRule(DeviceHistoryIsolation()).around(compose)

    @Test fun manualLanFormConnectsToAnExistingService() {
        okhttp3.mockwebserver.MockWebServer().use { server ->
            server.enqueue(okhttp3.mockwebserver.MockResponse().setBody(alignedRuntimeStatusFixture(
                """{"version":"fixture","protocol":1,"deviceId":"manual-lan-fixture","name":"LAN Fixture","tools":[]}""",
            )))
            server.enqueue(okhttp3.mockwebserver.MockResponse().withWebSocketUpgrade(object : okhttp3.WebSocketListener() {}))
            server.start()

            compose.onNodeWithTag("device-status").performClick()
            compose.onNodeWithTag("connection-expand").performScrollTo().performClick()
            compose.onNode(hasText("局域网服务") and hasClickAction()).performScrollTo().performClick()
            compose.onNodeWithText("连接服务").performScrollTo().assertIsNotEnabled()
            compose.onNodeWithTag("runtime-host").performScrollTo().performTextInput("127.0.0.1")
            val servicePort = compose.onNodeWithTag("runtime-port").performScrollTo()
            servicePort.performClick().performTextReplacement(server.port.toString())
            servicePort.assertIsFocused()
            compose.onNodeWithText("连接服务").performScrollTo().performClick()
            servicePort.assertIsNotFocused()

            compose.waitUntil(10_000) { compose.onAllNodesWithText("已连接 LAN Fixture").fetchSemanticsNodes().isNotEmpty() }
            assertEquals("/status", server.takeRequest().path)
            assertEquals("/ws", server.takeRequest().path)
            java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { adb ->
                adb.soTimeout = 5_000
                compose.onNode(hasText("TCP") and hasClickAction()).performScrollTo().performClick()
                val check = compose.onNodeWithText("检查 ADB")
                val port = compose.onNode(hasText("ADB 端口") and hasSetTextAction())
                port.performScrollTo().performTextReplacement("")
                check.performScrollTo().assertIsNotEnabled()
                port.performScrollTo().performClick().performTextReplacement(adb.localPort.toString())
                port.assertIsFocused()
                check.performScrollTo().performClick()
                compose.onNode(hasText("ADB 端口") and isFocused()).assertDoesNotExist()
                adb.accept().use { pending ->
                    pending.soTimeout = 5_000
                    val input = java.io.DataInputStream(pending.getInputStream())
                    val header = ByteArray(4)
                    input.readFully(header)
                    assertEquals("CNXN", String(header, Charsets.US_ASCII))
                    compose.onNodeWithContentDescription("ADB，正在检查").assertExists()
                    compose.onNodeWithContentDescription("已连接，LAN Fixture，管理设备").assertIsDisplayed()
                    compose.onNodeWithTag("device-connection-progress").performScrollTo().assertIsDisplayed()
                    compose.onNode(hasText("局域网服务") and hasClickAction()).performScrollTo().assertIsEnabled().performClick()
                    compose.onNodeWithText("连接服务").performScrollTo().assertIsNotEnabled()
                    compose.onNodeWithTag("device-connection-progress").performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText("断开当前连接").assertDoesNotExist()
                    compose.onNodeWithText("取消连接").performScrollTo().performClick()
                    val buffer = ByteArray(1024)
                    while (input.read(buffer) != -1) Unit
                }
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("device-connection-progress").fetchSemanticsNodes().isEmpty()
                }
                compose.onNodeWithContentDescription("ADB，正在检查").assertDoesNotExist()
                assertEquals(2, server.requestCount)
            }
            val disconnect = compose.onNode(hasText("断开当前连接") and hasAnyAncestor(hasTestTag("connection-summary")))
            disconnect.performScrollTo().performClick()
            disconnect.assertDoesNotExist()
        }
    }

    @Test fun manualHostValidationRejectsUrlsAndKeepsIpv6AvailableOnAndroid() {
        compose.onNodeWithTag("device-status").performClick()
        compose.onNodeWithText("连接目标设备 · 展开").performScrollTo().performClick()
        val host = compose.onNodeWithTag("runtime-host").performScrollTo()
        host.performTextReplacement("192.0.2.256")
        compose.onNodeWithText("请输入有效的 IP 地址或主机名").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("检查 ADB").performScrollTo().assertIsNotEnabled()
        host.performScrollTo().performTextReplacement("localhost")
        compose.onNodeWithText("检查 ADB").performScrollTo().assertIsEnabled()
        host.performScrollTo().performTextReplacement("[::1]")
        compose.onNodeWithText("检查 ADB").performScrollTo().assertIsEnabled()
        compose.onNodeWithText("局域网服务", substring = false).performScrollTo().performClick()
        host.performScrollTo().performTextReplacement("https://tv.local")
        compose.onNodeWithText("连接服务").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("诊断服务连接").performScrollTo().assertIsNotEnabled()
        host.performScrollTo().performTextReplacement("tv.local")
        compose.onNodeWithText("诊断服务连接").performScrollTo().assertIsEnabled()
    }

    @Test fun adbCheckDoesNotReportAnOfflineRemoteServiceAsConnecting() {
        java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { adb ->
            adb.soTimeout = 5_000
            compose.onNodeWithTag("device-status").performClick()
            lateinit var model: RemoteViewModel
            compose.runOnUiThread {
                model = ViewModelProvider(compose.activity)[RemoteViewModel::class.java]
                model.checkAdb("127.0.0.1", adb.localPort)
            }
            adb.accept().use { pending ->
                pending.soTimeout = 5_000
                val header = ByteArray(4)
                java.io.DataInputStream(pending.getInputStream()).readFully(header)
                assertEquals("CNXN", String(header, Charsets.US_ASCII))
                compose.onNodeWithContentDescription("遥控服务，未连接").assertIsDisplayed()
                compose.onNodeWithContentDescription("未连接，管理设备").assertIsDisplayed()
                compose.onNodeWithTag("device-connection-status").assertTextContains("ADB", substring = true)
                compose.onNodeWithText("取消连接").performClick()
            }
        }
    }

    @Test fun changingConnectionMethodKeepsBothPortsAndClearsPairingCode() {
        compose.onNodeWithTag("device-status").performClick()
        compose.onNodeWithTag("connection-expand").performScrollTo().performClick()
        compose.onNodeWithTag("runtime-host").performScrollTo().performTextInput("192.0.2.7")
        val tcp = compose.onNode(hasText("TCP") and hasClickAction())
        val pairing = compose.onNode(hasText("配对码") and hasClickAction())
        val adbPort = compose.onNode(hasText("ADB 端口") and hasSetTextAction())
        val pairingPort = compose.onNode(hasText("目标设备配对端口") and hasSetTextAction())
        val pairingCode = compose.onNode(hasText("六位配对码") and hasSetTextAction())
        adbPort.performScrollTo().performTextReplacement("15555")
        pairing.performScrollTo().performClick()
        pairingPort.performScrollTo().performTextInput("42001")
        pairingCode.performScrollTo().performTextInput("123456")
        assertTrue(pairingCode.fetchSemanticsNode().config[SemanticsProperties.EditableText].isNotEmpty())
        tcp.performScrollTo().performClick()
        adbPort.performScrollTo().assertTextContains("15555")
        pairing.performScrollTo().performClick()
        pairingPort.performScrollTo().assertTextContains("42001")
        assertTrue(pairingCode.performScrollTo().fetchSemanticsNode().config[SemanticsProperties.EditableText].isEmpty())
        pairingCode.performTextInput("654321")
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("device-status").performClick()
        pairingPort.performScrollTo().assertTextContains("42001")
        assertTrue(pairingCode.performScrollTo().fetchSemanticsNode().config[SemanticsProperties.EditableText].isEmpty())
        val connectionPort = compose.onNode(hasText("连接端口（可选）") and hasSetTextAction())
        pairingCode.performScrollTo().performTextInput("654321")
        connectionPort.performScrollTo().performTextReplacement("42001")
        compose.onNodeWithText("连接端口必须与配对端口不同").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("连接并部署").performScrollTo().assertIsNotEnabled()
        connectionPort.performScrollTo().performTextReplacement("65536")
        compose.onNodeWithText("请输入 1–65535 范围内的端口").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("连接并部署").performScrollTo().assertIsNotEnabled()
        connectionPort.performScrollTo().performTextReplacement("42002")
        compose.onNodeWithText("连接并部署").performScrollTo().assertIsEnabled()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("devices-page").assertIsDisplayed()
        compose.onNodeWithTag("runtime-host").performScrollTo().assertTextContains("192.0.2.7")
        pairingPort.performScrollTo().assertTextContains("42001")
        connectionPort.performScrollTo().assertTextContains("42002")
        assertTrue(pairingCode.performScrollTo().fetchSemanticsNode().config[SemanticsProperties.EditableText].isEmpty())
    }

    @Test fun diagnosticsUsesActiveEndpointAndStopsOnLeavingDevicePage() {
        MockWebServer().use { server ->
            val activeSocket = java.util.concurrent.CompletableFuture<okhttp3.WebSocket>()
            server.enqueue(MockResponse().setBody(alignedRuntimeStatusFixture(
                """{"version":"fixture","protocol":1,"deviceId":"diagnostic-fixture","name":"Diagnostic Fixture","tools":[]}""",
            )))
            server.enqueue(MockResponse().withWebSocketUpgrade(object : okhttp3.WebSocketListener() {
                override fun onOpen(socket: okhttp3.WebSocket, response: okhttp3.Response) {
                    activeSocket.complete(socket)
                }
            }))
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            server.start()
            val model = ViewModelProvider(compose.activity)[RemoteViewModel::class.java]
            compose.runOnUiThread { model.connectLan("127.0.0.1", server.port) }
            compose.waitUntil(10_000) { model.state.value.connected }
            compose.runOnUiThread { model.forget("diagnostic-fixture") }
            compose.waitUntil(10_000) { model.state.value.history.none { it.id == "diagnostic-fixture" } }
            compose.onNodeWithTag("device-status").performClick()
            compose.onNodeWithText("127.0.0.1:${server.port}").performScrollTo().assertIsDisplayed()
            val expand = compose.onNodeWithTag("connection-expand")
            val activeTarget = compose.onNodeWithText("127.0.0.1:${server.port}")
            val draftTarget = compose.onNodeWithText("192.0.2.7:9876")
            expand.performScrollTo().performClick()
            compose.onNodeWithTag("runtime-host").performScrollTo().performTextReplacement("192.0.2.7")
            draftTarget.performScrollTo().assertIsDisplayed()
            expand.performScrollTo().performClick()
            activeTarget.performScrollTo().assertIsDisplayed()
            draftTarget.assertDoesNotExist()
            expand.performScrollTo().performClick()
            compose.onNode(hasText("二维码") and hasClickAction()).performScrollTo().performClick()
            activeTarget.performScrollTo().assertIsDisplayed()
            draftTarget.assertDoesNotExist()
            compose.onNode(hasText("TCP") and hasClickAction()).performScrollTo().performClick()
            draftTarget.performScrollTo().assertIsDisplayed()
            expand.performScrollTo().performClick()
            compose.onNodeWithText("诊断服务连接").performScrollTo().assertIsEnabled().performClick()
            compose.waitUntil(5_000) { model.diagnostics.state.value.running && server.requestCount == 3 }
            compose.onNodeWithTag("navigate-back").performClick()
            compose.waitUntil(5_000) { !model.diagnostics.state.value.running }
            assertTrue(model.diagnostics.state.value.stages.any { it.detail.startsWith("诊断已取消") })
            assertTrue(model.state.value.connected)
            compose.onNodeWithTag("open-menu").performClick()
            compose.onNodeWithTag("feature-device_info").performScrollTo().performClick()
            compose.onNodeWithText("Diagnostic Fixture").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("diagnostic-fixture").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("127.0.0.1").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(server.port.toString()).performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("navigate-back").performClick()
            compose.onNodeWithTag("feature-service").performScrollTo().performClick()
            compose.onNodeWithText("Diagnostic Fixture").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("停止目标服务").performScrollTo().assertIsNotEnabled()
            assertTrue(activeSocket.get(5, java.util.concurrent.TimeUnit.SECONDS).close(1012, "fixture service restart"))
            compose.waitUntil(5_000) { !model.state.value.connected }
            assertFalse(model.state.value.reconnecting)
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun diagnosticsOffersMostRecentSavedServiceBeforeAnyConnection() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        DeviceStore(context).apply {
            remember(RememberedDevice("older-diagnostic", "Older", ConnectionMethod.TCP,
                host = "192.0.2.7", runtimePort = 9876, lastConnectedAt = 1))
            remember(RememberedDevice("recent-diagnostic", "Recent", ConnectionMethod.TCP,
                host = "192.0.2.8", runtimePort = 19912, lastConnectedAt = 2))
        }
        compose.activityRule.scenario.close()
        androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithTag("device-status").performClick()
            compose.onNodeWithText("取消连接").performScrollTo().performClick()
            compose.onNodeWithContentDescription("遥控服务，未连接").assertExists()
            compose.onNodeWithText("192.0.2.8:19912").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("诊断服务连接").performScrollTo().assertIsEnabled()
        }
    }

    @Test fun savedAddressOccupiedByDifferentDeviceDoesNotReconnect() {
        okhttp3.mockwebserver.MockWebServer().use { server ->
            server.enqueue(okhttp3.mockwebserver.MockResponse().setBody(alignedRuntimeStatusFixture(
                """{"version":"fixture","protocol":1,"deviceId":"replacement","tools":[]}""",
            )))
            server.start()
            lateinit var model: RemoteViewModel
            compose.runOnUiThread {
                model = ViewModelProvider(compose.activity)[RemoteViewModel::class.java]
                model.reconnect(RememberedDevice("saved", "Saved fixture", ConnectionMethod.TCP,
                    host = "127.0.0.1", runtimePort = server.port, lastConnectedAt = 1))
            }
            compose.waitUntil(10_000) {
                !model.state.value.busy && model.state.value.status.contains("设备标识已改变")
            }
            assertFalse(model.state.value.connected)
            assertFalse(model.state.value.reconnecting)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun startupRestoresDeviceAndDisconnectOrRemovalStopsRecovery() {
        val context=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val history=context.getSharedPreferences("devices",0)
        val preferences=context.getSharedPreferences("runtime-release",0)
        val originalHistory=history.getString("history",null)
        val originalLast=preferences.getString("last-connected-device",null)
        val originalRoot = preferences.all["prefer-root"] as? Boolean
        val sockets=java.util.concurrent.CopyOnWriteArrayList<okhttp3.WebSocket>()
        val connections=java.util.concurrent.atomic.AtomicInteger()
        val server=okhttp3.mockwebserver.MockWebServer()
        server.dispatcher=object:okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request:okhttp3.mockwebserver.RecordedRequest)=when(request.path) {
                "/status" -> {
                    if (connections.incrementAndGet() == 4) {
                        MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                    } else {
                        MockResponse().setBody(alignedRuntimeStatusFixture(
                            """{"version":"fixture","protocol":1,"deviceId":"automatic-connection-fixture","tools":[]}"""))
                    }
                }
                "/ws" -> okhttp3.mockwebserver.MockResponse().withWebSocketUpgrade(object:okhttp3.WebSocketListener() {
                    override fun onOpen(socket:okhttp3.WebSocket,response:okhttp3.Response) { sockets.add(socket) }
                    override fun onMessage(socket:okhttp3.WebSocket,text:String) {
                        val request=kotlinx.serialization.json.Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
                        socket.send("""{"id":${request["id"]},"protocol":1,"ok":true,"result":""}""")
                    }
                })
                else -> okhttp3.mockwebserver.MockResponse().setResponseCode(404)
            }
        }
        val owner=androidx.lifecycle.ViewModelStore()
        lateinit var model:RemoteViewModel
        try {
            server.start()
            val record=RememberedDevice("automatic-connection-fixture","fixture",ConnectionMethod.TCP,
                "127.0.0.1",adbPort=1,runtimePort=server.port,lastConnectedAt=System.currentTimeMillis())
            DeviceStore(context).remember(record)
            preferences.edit().putString("last-connected-device",record.id).commit()
            compose.runOnUiThread {
                model=androidx.lifecycle.ViewModelProvider(owner,androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory(
                    compose.activity.application))[RemoteViewModel::class.java]
            }
            compose.waitUntil(10000) { model.state.value.connected && !model.state.value.busy && sockets.size==1 }
            assertEquals(record.id,model.state.value.selected)
            assertTrue(sockets[0].close(1012,"fixture service restart"))
            compose.waitUntil(10000) { connections.get()==2 && sockets.size==2 && model.state.value.connected && !model.state.value.busy }
            compose.runOnUiThread { model.disconnect() }
            compose.waitUntil(10000) { !model.state.value.connected }
            Thread.sleep(3500)
            assertEquals(2,connections.get())
            val preferRoot = !model.state.value.preferRoot
            compose.runOnUiThread { model.setPreferRoot(preferRoot) }
            compose.waitUntil(5_000) {
                !model.state.value.savingRootPreference && model.state.value.rootPreferenceFeedback.startsWith("已保存")
            }
            assertEquals(preferRoot, preferences.getBoolean("prefer-root", !preferRoot))
            assertEquals(2, connections.get())
            compose.runOnUiThread { model.reconnect(record) }
            compose.waitUntil(10_000) { model.state.value.connected && !model.state.value.busy && sockets.size == 3 }
            assertTrue(sockets[2].close(1012, "fixture service restart"))
            compose.waitUntil(10_000) { connections.get() == 4 && model.state.value.reconnecting }
            compose.runOnUiThread { model.setPreferRoot(!preferRoot) }
            compose.waitUntil(5_000) { model.state.value.preferRoot == !preferRoot && !model.state.value.savingRootPreference }
            assertTrue(model.state.value.reconnecting)
            assertEquals(4, connections.get())
            compose.runOnUiThread { model.forget(record.id) }
            compose.waitUntil(5_000) { model.state.value.history.none { it.id == record.id } }
            val stopped = model.state.value
            assertFalse(stopped.reconnecting)
            assertFalse(stopped.connected)
            assertNull(stopped.connectingDevice)
            assertEquals("已停止自动重连", stopped.status)
            assertEquals(4, connections.get())
        } finally {
            compose.runOnUiThread { owner.clear() }
            server.shutdown()
            history.edit().apply { if(originalHistory==null)remove("history")else putString("history",originalHistory) }.commit()
            preferences.edit().apply { if(originalLast==null)remove("last-connected-device")else putString("last-connected-device",originalLast) }.commit()
            preferences.edit().apply {
                if (originalRoot == null) remove("prefer-root") else putBoolean("prefer-root", originalRoot)
            }.commit()
        }
    }

    @Test fun failedLanDeploymentPrefillsFormAndPreservesEditedDraftAfterRecreation() = withUnavailableAdbPort { adbPort ->
        lateinit var model: RemoteViewModel
        compose.runOnUiThread { model = ViewModelProvider(compose.activity)[RemoteViewModel::class.java] }
        compose.onNodeWithTag("device-status").performClick()
        compose.runOnUiThread {
            model.discovered(DiscoveredService("unavailable fixture", "127.0.0.2", 1, emptyMap()), adbPort)
        }
        compose.waitUntil(60_000) { !model.state.value.busy && model.state.value.status.contains("自动部署失败") }
        assertFalse(model.state.value.connected)
        compose.onAllNodesWithText(model.state.value.status).assertCountEquals(1)
        compose.onNodeWithText("已收到操作反馈").assertDoesNotExist()
        compose.onNodeWithText("ADB 端口").assertIsDisplayed().assertTextContains(adbPort.toString())
        compose.onNodeWithText("目标设备 IP / 主机名").performScrollTo().assertTextContains("127.0.0.2")
        compose.onNodeWithText("遥控服务端口").performScrollTo().assertTextContains("1")
        compose.onNodeWithText("目标设备 IP / 主机名").performScrollTo().performTextReplacement("192.0.2.25")
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("目标设备 IP / 主机名").performScrollTo().assertTextContains("192.0.2.25")
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("remote-page").assertIsDisplayed()
    }

    @Test fun savedLanDeviceWithoutAdbPortAlsoAttemptsDefaultPort() {
        val owner = androidx.lifecycle.ViewModelStore()
        lateinit var model: RemoteViewModel
        val expected = ManualConnectionTarget("127.0.0.2", 5555, 1)
        val attempts = java.util.concurrent.CopyOnWriteArrayList<ManualConnectionTarget>()
        try {
            compose.runOnUiThread {
                model = RemoteViewModel(compose.activity.application, adbConnectionFactory = { target ->
                    attempts += ManualConnectionTarget(requireNotNull(target.host), requireNotNull(target.adbPort), requireNotNull(target.runtimePort))
                    throw java.io.IOException("ADB fixture is offline")
                })
                owner.put("fallback", model)
                model.reconnect(RememberedDevice("lan-fixture", "fixture", ConnectionMethod.TCP,
                    host = expected.host, adbPort = null, runtimePort = expected.runtimePort, lastConnectedAt = 0))
            }
            compose.waitUntil(10_000) { !model.state.value.busy && model.state.value.manualConnectionTarget != null }
            assertEquals(listOf(expected), attempts)
            assertEquals(expected, model.state.value.manualConnectionTarget)
        } finally {
            compose.runOnUiThread { owner.clear() }
        }
    }

    @Test fun movedServiceDoesNotReuseTheOldAddressesAdbPort() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(alignedRuntimeStatusFixture(
                """{"version":"fixture","protocol":1,"deviceId":"moved-device","tools":[]}""",
            )))
            server.enqueue(MockResponse().withWebSocketUpgrade(object : okhttp3.WebSocketListener() {}))
            server.start()
            val owner = androidx.lifecycle.ViewModelStore()
            val attempts = java.util.concurrent.CopyOnWriteArrayList<Int>()
            lateinit var model: RemoteViewModel
            try {
                compose.runOnUiThread {
                    model = RemoteViewModel(compose.activity.application, adbConnectionFactory = { target ->
                        attempts += checkNotNull(target.adbPort)
                        throw java.io.IOException("ADB fixture is offline")
                    })
                    owner.put("moved-device", model)
                    model.discovered(DiscoveredService("Moved", "127.0.0.1", server.port, mapOf("id" to "moved-device")), 19977)
                }
                compose.waitUntil(10_000) { model.state.value.connected && !model.state.value.busy }
                assertEquals(19977, model.state.value.history.single { it.id == "moved-device" }.adbPort)
                compose.runOnUiThread {
                    model.discovered(DiscoveredService("Moved", "127.0.0.2", 1, mapOf("id" to "moved-device")))
                }
                compose.waitUntil(5_000) { model.state.value.manualConnectionTarget != null }
                assertEquals(listOf(5555), attempts)
            } finally {
                compose.runOnUiThread { owner.clear() }
            }
        }
    }
    @Test fun reachableButMismatchedServiceAttemptsUpgradeAndNeverEnablesRemoteActions() = withUnavailableAdbPort { adbPort ->
        val server = okhttp3.mockwebserver.MockWebServer()
        val aligned = kotlinx.serialization.json.Json.parseToJsonElement(alignedRuntimeStatusFixture(
            """{"version":"0.1.0","protocol":1,"deviceId":"mismatched-fixture","tools":[]}"""
        )) as kotlinx.serialization.json.JsonObject
        val mismatch = kotlinx.serialization.json.JsonObject(aligned + ("binarySha256" to kotlinx.serialization.json.JsonPrimitive("0".repeat(64))))
        server.enqueue(okhttp3.mockwebserver.MockResponse().setBody(mismatch.toString()))
        server.start(java.net.InetAddress.getByName("127.0.0.2"), 0)
        lateinit var model: RemoteViewModel
        try {
            compose.runOnUiThread { model = ViewModelProvider(compose.activity)[RemoteViewModel::class.java] }
            compose.onNodeWithTag("device-status").performClick()
            compose.runOnUiThread { model.discovered(DiscoveredService("mismatch fixture", "127.0.0.2", server.port, emptyMap()), adbPort) }
            compose.waitUntil(60_000) { !model.state.value.busy && model.state.value.status.contains("自动部署失败") }
            assertFalse(model.state.value.connected)
            assertEquals(1, server.requestCount)
            assertEquals("/status", server.takeRequest().path)
            compose.onNodeWithText("ADB 端口").performScrollTo().assertTextContains(adbPort.toString())
        } finally { server.shutdown() }
    }

    private fun withUnavailableAdbPort(test: (Int) -> Unit) {
        // Reserve a port without listening. The emulator may run adbd on 5555.
        java.net.Socket().use { socket ->
            socket.bind(java.net.InetSocketAddress("127.0.0.2", 0))
            test(socket.localPort)
        }
    }
}
