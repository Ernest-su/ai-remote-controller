package ernest.airc

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.mockwebserver.*
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class CatalogDeliveryControllerTest {
    @Test fun verifiedUploadPreparesInstallationOnTheSameConnection() = checkDelivery(false)
    @Test fun mismatchedRemoteApkNeverPreparesInstallation() = checkDelivery(true)

    private fun checkDelivery(mismatch: Boolean) = runBlocking {
        val file = Files.createTempFile("catalog-delivery", ".apk").toFile().apply { writeText("fixture") }
        val hash = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).hex()
        val id = "11111111-1111-4111-8111-111111111111"
        var path = ""
        val prepared = AtomicInteger()
        val uploaded = AtomicInteger()
        val server = MockWebServer()
        fun task(direction: String, name: String, phase: String, result: JsonObject? = null) = TransferProgress(id, direction, name, 7, if (phase == "completed") 7 else 0, phase,
            dataPath = "/transfers/$id/data", root = "inbox", sha256 = hash, result = result)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/status" -> MockResponse().setBody("""{"version":"fixture","protocol":1,"deviceId":"fixture","tools":[]}""")
                request.path == "/transfers/$id/data" -> {
                    assertEquals("PUT", request.method)
                    assertEquals("fixture", request.body.readUtf8())
                    uploaded.incrementAndGet()
                    MockResponse().setBody(Json.encodeToString(task("upload", path, "completed")))
                }
                else -> MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val message = Json.parseToJsonElement(text).jsonObject
                        val tool = message["tool"]?.jsonPrimitive?.content
                        val apk = TargetApkInfo("inbox", path, if (mismatch) "wrong.package" else "fixture.app", 1, sizeBytes = 7, sha256 = hash, signatures = emptyList(), signatureVerified = false)
                        val proposal = AppInstallProposal("proposal", "app_install", apk, userId = 0, update = false, approvalRequired = true, codeMayAffectAllUsers = false)
                        val result = when (tool) {
                            "task.start" -> {
                                path = message["arguments"]!!.jsonObject["path"]!!.jsonPrimitive.content
                                Json.encodeToString(task("upload", path, "awaiting_upload"))
                            }
                            "apps.apk_info" -> Json.encodeToString(task("apk_inspect", path, "completed", Json.encodeToJsonElement(apk).jsonObject))
                            "apps.install" -> { prepared.incrementAndGet(); Json.encodeToString(task("apk_prepare", path, "completed", Json.encodeToJsonElement(proposal).jsonObject)) }
                            else -> "{}"
                        }
                        webSocket.send(buildJsonObject { put("id", message.getValue("id")); put("protocol", 1); put("ok", true); put("result", result) }.toString())
                    }
                })
            }
        }
        val runtime = RuntimeConnection()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val installation = AppInstallationController(scope, runtime)
        val delivery = CatalogDeliveryController(scope, runtime, installation)
        try {
            runtime.connect(server.hostName, server.port)
            delivery.push(file, hash, "fixture.app", 1, false, true)
            val result = withTimeout(5000) { delivery.state.first { !it.busy } }
            assertEquals(1, uploaded.get())
            if (mismatch) {
                assertNotNull(result.error)
                assertEquals(0, prepared.get())
                assertEquals("idle", installation.state.value.phase)
            } else {
                assertNull(result.error)
                withTimeout(5000) { installation.state.first { it.proposal != null } }
                assertEquals(1, prepared.get())
                delivery.dismissPending()
                assertEquals("cancelled", withTimeout(5000) { installation.state.first { !it.busy } }.phase)
            }
        } finally { delivery.close(); installation.clear(); runtime.close(); scope.cancel(); server.shutdown(); file.delete() }
    }
}
