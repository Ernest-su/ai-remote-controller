package ernest.airc.harmony

import ernest.airc.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64

internal object HarmonyVoice : VoicePlatform {
    private val receiverState = MutableStateFlow(VoiceReceiver())
    val receiver = receiverState.asStateFlow()

    fun saveReceiver(value: VoiceReceiver) {
        if (value.valid()) {
            receiverState.value = value
            dispatch("", "voice-receiver-save", Json.encodeToString(value))
        }
    }

    val controller = VoiceSessionController(CoroutineScope(SupervisorJob() + Dispatchers.Main), this) {
        it.session == HarmonyTransport.sessionKey && HarmonyTransport.status.value != null
    }

    override fun requestPermission(id: String) = dispatch(id, "voice-permission", "")
    override fun startCapture(id: String) = dispatch(id, "voice-capture", buildJsonObject {
        put("sampleRate", VoicePcm.SAMPLE_RATE)
        put("channels", VoicePcm.CHANNELS)
        put("sampleBytes", VoicePcm.SAMPLE_BYTES)
    }.toString())
    override fun stopCapture(id: String) = dispatch(id, "voice-stop-capture", "")
    override fun open(id: String, destination: VoiceDestination) =
        dispatch(id, "voice-open", "ws://${destination.address}${VoicePcm.PATH}")
    override fun sendText(id: String, text: String) = dispatch(id, "voice-text", text)
    override fun sendPcm(id: String, bytes: ByteArray) = dispatch(id, "voice-pcm", Base64.encode(bytes))
    override fun close(id: String) = dispatch(id, "voice-close", "")
    override fun delivered(bytes: Int) { dispatch("", "voice-delivered", bytes.toString()) }
    override fun failed(failure: VoiceFailure) { dispatch("", "voice-failed", failure.name) }

    fun receive(id: String, kind: String, payload: String) {
        if (kind == "voice-receiver-loaded") {
            runCatching { Json.decodeFromString<VoiceReceiver>(payload) }.getOrNull()
                ?.takeIf(VoiceReceiver::valid)?.let { receiverState.value = it }
            return
        }
        val event = when (kind) {
            "voice-permission-result" -> when (payload) {
                "granted" -> VoiceEvent.Permission(true)
                "prompted" -> VoiceEvent.Permission(true, prompted = true)
                else -> VoiceEvent.Permission(false, failure(payload, VoiceFailure.PERMISSION_REQUEST))
            }
            "voice-pcm" -> if (payload.length <= 43_692) {
                runCatching { VoiceEvent.Pcm(Base64.decode(payload)) }
                    .getOrElse { VoiceEvent.Failed(VoiceFailure.CAPTURE) }
            } else VoiceEvent.Failed(VoiceFailure.CAPTURE)
            "voice-reply" -> VoiceEvent.Reply(payload)
            "voice-error" -> VoiceEvent.Failed(failure(payload, VoiceFailure.NETWORK))
            "voice-capture-stopped" -> VoiceEvent.CaptureStopped
            "voice-opened" -> VoiceEvent.Opened
            "voice-closed" -> VoiceEvent.Closed
            else -> return
        }
        controller.receive(id, event)
    }

    private fun failure(code: String, fallback: VoiceFailure) =
        VoiceFailure.entries.firstOrNull { it.name == code } ?: fallback
}
