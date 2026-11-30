package ernest.airc.harmony

import androidx.compose.ui.unit.IntSize
import ernest.airc.ScrcpyControlMessage
import ernest.airc.ScrcpySession
import ernest.airc.PreviewQuality
import ernest.airc.RemoteDimensions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

internal data class HarmonyMirrorState(
    val id: String? = null,
    val session: String? = null,
    val hasFrame: Boolean = false,
    val closing: Boolean = false,
    val restarting: Boolean = false,
    val failed: Boolean = false,
    val frameSize: IntSize? = null,
    val message: String? = null,
)

internal object HarmonyMirror {
    private val mutable = MutableStateFlow(HarmonyMirrorState())
    val state = mutable.asStateFlow()
    private val mutableQuality = MutableStateFlow(PreviewQuality.default)
    val quality = mutableQuality.asStateFlow()
    private val mutableTransparency = MutableStateFlow(RemoteDimensions.FloatingRemoteDefaultTransparency)
    val transparency = mutableTransparency.asStateFlow()
    private data class Target(val session: String, val host: String, val port: Int?, val wireless: Boolean, val guid: String?)
    private var target: Target? = null

    fun setTransparency(value: Int) {
        val bounded = value.coerceIn(RemoteDimensions.FloatingRemoteMinTransparency, RemoteDimensions.FloatingRemoteMaxTransparency)
        if (bounded == mutableTransparency.value) return
        mutableTransparency.value = bounded
        dispatch("", "mirror-transparency-save", bounded.toString())
    }

    fun selectQuality(value: PreviewQuality) {
        if (mutableQuality.value == value || mutable.value.closing) return
        mutableQuality.value = value
        dispatch("", "mirror-quality-save", value.name)
        if (mutable.value.id != null) close(restart = true)
    }

    fun start(port: Int?, wireless: Boolean, wirelessGuid: String?) {
        if (mutable.value.id != null || (port?.let { it in 1..65535 } != true && (!wireless || wirelessGuid.isNullOrBlank()))) return
        val host = HarmonyTransport.connectedHost() ?: return
        val session = HarmonyTransport.sessions.value ?: return
        open(Target(session, host, port, wireless, wirelessGuid))
    }

    @OptIn(ExperimentalUuidApi::class)
    private fun open(destination: Target) {
        target = destination
        val id = HarmonyTransport.nextId()
        val path = "/data/local/tmp/airc-scrcpy-${Uuid.random()}.jar"
        val session = ScrcpySession(Random.nextInt(1, Int.MAX_VALUE), path)
        val config = mutableQuality.value.config
        val request = buildJsonObject {
            put("host", destination.host)
            destination.port?.takeIf { it in 1..65535 }?.let { put("port", it) }
            put("wireless", destination.wireless)
            destination.guid?.let { put("guid", it) }
            put("serverPath", path)
            put("launchCommand", session.launchCommand(config.maxSize, config.videoBitRate, config.maxFps) + " clipboard_autosync=false")
            put("adbService", session.adbService)
        }
        mutable.value = HarmonyMirrorState(id = id, session = destination.session, message = "正在连接电视镜像")
        if (!dispatch(id, "mirror-surface-open", request.toString())) {
            target = null
            mutable.value = HarmonyMirrorState(session = destination.session, failed = true, message = "无法打开镜像显示面")
        }
    }

    fun touch(id: String, action: Int, pointerId: Long, x: Float, y: Float, pressure: Float) {
        val state = mutable.value
        if (id != state.id || !state.hasFrame || state.session != HarmonyTransport.sessionKey) return
        val (width, height) = state.frameSize ?: return
        val packet = ScrcpyControlMessage.touch(action, pointerId, (x * width).toInt(), (y * height).toInt(),
            width, height, pressure)
        dispatch(id, "mirror-touch", Base64.encode(packet))
    }

    fun stop(message: String? = null) {
        close(message)
    }

    private fun close(message: String? = null, restart: Boolean = false) {
        val current = mutable.value
        val id = current.id ?: return
        if (current.closing) {
            if (!restart && current.restarting) mutable.value = current.copy(restarting = false, message = message)
            return
        }
        mutable.value = current.copy(closing = true, restarting = restart, hasFrame = false,
            failed = message != null, message = if (restart) "正在切换镜像画质…" else message)
        if (!dispatch(id, "mirror-surface-close", "")) {
            target = null
            mutable.value = HarmonyMirrorState(session = current.session, failed = true, message = message ?: "无法关闭旧镜像")
        }
    }

    private fun parseFrameSize(payload: String): IntSize? {
        val dimensions = payload.split(" × ", limit = 2)
        val width = dimensions.getOrNull(0)?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val height = dimensions.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        return IntSize(width, height)
    }

    fun receive(id: String, kind: String, payload: String) {
        if (kind == "mirror-transparency-loaded") {
            mutableTransparency.value = payload.toIntOrNull()
                ?.coerceIn(RemoteDimensions.FloatingRemoteMinTransparency, RemoteDimensions.FloatingRemoteMaxTransparency)
                ?: RemoteDimensions.FloatingRemoteDefaultTransparency
            return
        }
        if (kind == "mirror-quality-loaded") {
            mutableQuality.value = PreviewQuality.fromSavedName(payload)
            return
        }
        val value = mutable.value
        if (id != value.id || (value.closing && kind != "mirror-surface-closed")) return
        if (kind == "mirror-surface-closed") {
            val destination = target
            target = null
            if (value.restarting && destination != null && harmonyPageActive.value &&
                HarmonyTransport.sessions.value == destination.session) {
                open(destination)
            } else {
                mutable.value = HarmonyMirrorState(session = value.session, failed = value.failed,
                    message = value.message.takeUnless { value.restarting || it == "正在连接电视镜像" })
            }
            return
        }
        if (value.session != HarmonyTransport.sessionKey) return
        if (kind == "mirror-inline-touch") {
            val parts = payload.split(',', limit = 4)
            val action = parts.getOrNull(0)?.toIntOrNull()?.takeIf { it in 0..3 } ?: return
            val pointer = parts.getOrNull(1)?.toLongOrNull() ?: return
            val x = parts.getOrNull(2)?.toFloatOrNull()?.takeIf { it.isFinite() } ?: return
            val y = parts.getOrNull(3)?.toFloatOrNull()?.takeIf { it.isFinite() } ?: return
            touch(id, action, pointer, x, y, if (action == 0 || action == 2) 1f else 0f)
            return
        }
        mutable.value = when (kind) {
            "mirror-first-frame" -> value.copy(hasFrame = true, frameSize = parseFrameSize(payload) ?: value.frameSize, message = null)
            "mirror-frame-size" -> value.copy(frameSize = parseFrameSize(payload) ?: value.frameSize)
            "mirror-progress" -> value.copy(message = payload)
            "mirror-error" -> value.copy(failed = true, message = payload.ifBlank { "电视镜像失败" })
            else -> value
        }
    }
}
