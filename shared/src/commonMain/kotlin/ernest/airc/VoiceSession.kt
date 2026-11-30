package ernest.airc

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import kotlin.time.TimeSource

object VoicePcm {
    const val SAMPLE_RATE = 16000
    const val CHANNELS = 1
    const val SAMPLE_BYTES = 2
    const val FRAME_BYTES = 640
    const val WINDOW_BYTES = 128000
    const val MAX_SECONDS = 60
    const val MAX_BYTES = SAMPLE_RATE * CHANNELS * SAMPLE_BYTES * MAX_SECONDS
    const val PATH = "/voice"
}

enum class VoiceFailure(val message: String) {
    PERMISSION_DENIED("麦克风权限已拒绝，已切回文字输入"),
    PERMISSION_SETTINGS("请在系统设置中允许麦克风权限后重试，已切回文字输入"),
    PERMISSION_REQUEST("无法申请麦克风权限，已切回文字输入"),
    TARGET_VERSION("需要被控端为 Android 14 或更新版本"),
    TARGET_CHECKING("正在读取被控端 Android 版本，请稍后重试"),
    TARGET_UNKNOWN("无法确认被控端 Android 版本，请重新连接后重试"),
    SETTINGS("请填写有效的接收应用包名，附加键值须留空或为 1–65535"),
    CAPTURE("无法采集麦克风音频"),
    CAPTURE_TIMEOUT("麦克风没有返回音频"),
    BUFFER_FULL("语音缓存已满，请检查网络后重试"),
    NETWORK("语音连接失败，请检查设备连接后重试"),
    TARGET_REJECTED("被控端无法开启虚拟麦克风，请检查接收应用、权限或占用状态"),
    PROTOCOL("被控端语音协议响应无效"),
    PREPARE_TIMEOUT("等待被控端录音就绪超时"),
    SEND_TIMEOUT("等待被控端消费语音超时"),
    DRAIN_TIMEOUT("等待被控端确认语音送达超时"),
    INCOMPLETE("语音未完整送达被控端"),
    CLEANUP("语音会话清理未确认，请稍后重试"),
}

internal class VoiceSessionException(val failure: VoiceFailure) : IllegalStateException(failure.message)

internal fun voiceRequire(condition: Boolean, failure: VoiceFailure) {
    if (!condition) throw VoiceSessionException(failure)
}

/** Keeps at most eight seconds of unsent input, including the partial tail. */
internal class VoicePcmBuffer {
    private val frames = ArrayDeque<ByteArray>()
    private var tail = ByteArray(VoicePcm.FRAME_BYTES)
    private var tailSize = 0
    private var queued = 0
    var captured = 0
        private set

    fun append(bytes: ByteArray) {
        voiceRequire(bytes.size % VoicePcm.SAMPLE_BYTES == 0, VoiceFailure.CAPTURE)
        val count = minOf(bytes.size, VoicePcm.MAX_BYTES - captured)
        voiceRequire(queued + count <= VoicePcm.WINDOW_BYTES * 2, VoiceFailure.BUFFER_FULL)
        var offset = 0
        while (offset < count) {
            val size = minOf(count - offset, VoicePcm.FRAME_BYTES - tailSize)
            bytes.copyInto(tail, tailSize, offset, offset + size)
            tailSize += size
            offset += size
            if (tailSize == VoicePcm.FRAME_BYTES) {
                frames.addLast(tail)
                tail = ByteArray(VoicePcm.FRAME_BYTES)
                tailSize = 0
            }
        }
        captured += count
        queued += count
    }

    fun finish() {
        if (tailSize > 0) frames.addLast(tail.copyOf(tailSize))
        tailSize = 0
    }

    fun peek(): ByteArray? = frames.firstOrNull()
    fun take(): ByteArray = frames.removeFirst().also { queued -= it.size }
}

internal enum class VoiceReply { PREPARED, READY, CREDIT, STOPPED }

internal class VoicePeer {
    var window = 0
        private set
    var ready = false
        private set
    var sent = 0
        private set
    private var consumed = 0
    var ending = false
    var cancelling = false

    fun canSend(size: Int): Boolean = ready && !ending && !cancelling && sent + size - consumed <= window

    fun sent(size: Int) {
        voiceRequire(canSend(size) && sent + size <= VoicePcm.MAX_BYTES, VoiceFailure.PROTOCOL)
        sent += size
    }

    fun reply(text: String): VoiceReply {
        try {
            val message = Json.parseToJsonElement(text).jsonObject
            fun flag(name: String) = message[name]?.jsonPrimitive?.booleanOrNull
            fun number(name: String) = message[name]?.jsonPrimitive?.intOrNull
            if ("error" in message) throw VoiceSessionException(VoiceFailure.TARGET_REJECTED)
            return when {
                flag("prepared") == true -> VoiceReply.PREPARED.also {
                    val advertised = number("windowBytes")
                    voiceRequire(window == 0 && advertised == VoicePcm.WINDOW_BYTES, VoiceFailure.PROTOCOL)
                    window = VoicePcm.WINDOW_BYTES
                }
                flag("ready") == true -> VoiceReply.READY.also {
                    voiceRequire(!ready && window > 0 && number("sampleRate") == VoicePcm.SAMPLE_RATE &&
                        number("channels") == VoicePcm.CHANNELS, VoiceFailure.PROTOCOL)
                    ready = true
                }
                "consumedBytes" in message -> VoiceReply.CREDIT.also {
                    val next = number("consumedBytes")
                    voiceRequire(ready && next != null && next in consumed..sent, VoiceFailure.PROTOCOL)
                    consumed = checkNotNull(next)
                }
                flag("stopped") == true -> VoiceReply.STOPPED.also {
                    if (cancelling && flag("cancelled") == true) return VoiceReply.STOPPED
                    voiceRequire(ending && flag("cancelled") == false &&
                        number("receivedBytes") == sent && number("injectedBytes") == sent, VoiceFailure.INCOMPLETE)
                }
                else -> throw VoiceSessionException(VoiceFailure.PROTOCOL)
            }
        } catch (error: VoiceSessionException) {
            throw error
        } catch (_: Exception) {
            throw VoiceSessionException(VoiceFailure.PROTOCOL)
        }
    }
}

enum class VoicePhase { IDLE, PERMISSION, PREPARING, RECORDING, DRAINING, CLEANING }

data class VoiceSessionState(
    val phase: VoicePhase = VoicePhase.IDLE,
    val seconds: Int = 0,
    val notice: String? = null,
    val fallbackToText: Boolean = false,
)

@kotlinx.serialization.Serializable
data class VoiceReceiver(
    val packageName: String = "com.konka.bestlauncher",
    val key: String = "1017",
) {
    internal fun keyCode(): Int = if (key.isBlank()) 0 else key.toIntOrNull()?.takeIf { it in 1..65535 } ?: -1

    fun valid(): Boolean = packageName.length <= 255 &&
        packageName.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")) && keyCode() >= 0
}

data class VoiceDestination(
    val session: String,
    val address: String,
    val receiver: VoiceReceiver = VoiceReceiver(),
) {
    fun settings(): String = buildJsonObject {
        put("packageName", receiver.packageName)
        put("keyCode", receiver.keyCode())
    }.toString()
}

interface VoicePlatform {
    fun requestPermission(id: String): Boolean
    fun startCapture(id: String): Boolean
    fun stopCapture(id: String): Boolean
    fun open(id: String, destination: VoiceDestination): Boolean
    fun sendText(id: String, text: String): Boolean
    fun sendPcm(id: String, bytes: ByteArray): Boolean
    fun close(id: String): Boolean
    fun delivered(bytes: Int)
    fun failed(failure: VoiceFailure)
}

sealed interface VoiceEvent {
    data class Permission(val granted: Boolean, val failure: VoiceFailure? = null, val prompted: Boolean = false) : VoiceEvent
    data class Pcm(val bytes: ByteArray) : VoiceEvent
    data class Reply(val text: String) : VoiceEvent
    data class Failed(val failure: VoiceFailure) : VoiceEvent
    data object CaptureStopped : VoiceEvent
    data object Opened : VoiceEvent
    data object Closed : VoiceEvent
}

/** Main-thread session owner. Platform callbacks carry the gesture generation. */
class VoiceSessionController(
    private val scope: CoroutineScope,
    private val platform: VoicePlatform,
    private val isCurrent: (VoiceDestination) -> Boolean,
) {
    private class Run(val token: Long, val target: VoiceDestination) {
        val id = "voice-$token"
        val events = Channel<VoiceEvent>(128)
        var job: Job? = null
        var released = false
        var overflow = false
        var capture = false
        var captureStopped = false
        var opened = false
        var socket = false
        var socketClosed = false
        var stopped = false
        val peer = VoicePeer()
    }

    private val mutable = MutableStateFlow(VoiceSessionState())
    val state = mutable.asStateFlow()
    private var sequence = 0L
    private var active: Run? = null

    fun hint(failure: VoiceFailure) {
        if (active == null) mutable.value = VoiceSessionState(notice = failure.message)
    }

    fun start(target: VoiceDestination): Long? {
        if (active != null || !isCurrent(target)) return null
        if (!target.receiver.valid()) { hint(VoiceFailure.SETTINGS); return null }
        val run = Run(++sequence, target)
        active = run
        mutable.value = VoiceSessionState(VoicePhase.PERMISSION)
        run.job = scope.launch(start = CoroutineStart.UNDISPATCHED) { execute(run) }
        return run.token
    }

    fun release(token: Long) {
        active?.takeIf { it.token == token }?.released = true
    }

    fun cancel(token: Long? = null, includePermission: Boolean = true) {
        val run = active ?: return
        if (token != null && token != run.token) return
        if (!includePermission && state.value.phase == VoicePhase.PERMISSION) {
            if (token != null) run.released = true
            return
        }
        run.job?.cancel()
    }

    fun receive(id: String, event: VoiceEvent) {
        val run = active?.takeIf { it.id == id } ?: return
        if (event == VoiceEvent.Closed) run.socketClosed = true
        if (!run.events.trySend(event).isSuccess) run.overflow = true
    }

    private suspend fun execute(run: Run) {
        var result = VoiceSessionState()
        try {
            voiceRequire(platform.requestPermission(run.id), VoiceFailure.PERMISSION_REQUEST)
            val permission = withTimeoutOrNull(120_000) { run.events.receive() } as? VoiceEvent.Permission
                ?: throw VoiceSessionException(VoiceFailure.PERMISSION_REQUEST)
            if (!permission.granted) {
                val failure = permission.failure ?: VoiceFailure.PERMISSION_DENIED
                platform.failed(failure)
                result = VoiceSessionState(notice = failure.message, fallbackToText = true)
            } else if (permission.prompted) {
                result = VoiceSessionState(notice = "麦克风已授权，请重新按住说话")
            } else if (!run.released && isCurrent(run.target)) {
                record(run)
            }
        } catch (cancelled: CancellationException) {
            result = VoiceSessionState(notice = "已取消语音")
            throw cancelled
        } catch (error: VoiceSessionException) {
            platform.failed(error.failure)
            result = VoiceSessionState(notice = error.failure.message, fallbackToText = error.failure == VoiceFailure.PERMISSION_REQUEST)
        } catch (_: Exception) {
            platform.failed(VoiceFailure.NETWORK)
            result = VoiceSessionState(notice = VoiceFailure.NETWORK.message)
        } finally {
            if (run.capture || run.socket) {
                mutable.value = state.value.copy(phase = VoicePhase.CLEANING)
                if (!withContext(NonCancellable) { cleanup(run) }) {
                    platform.failed(VoiceFailure.CLEANUP)
                    if (result.notice == null) result = VoiceSessionState(notice = VoiceFailure.CLEANUP.message)
                }
            }
            run.events.close()
            active = null
            mutable.value = result
        }
    }

    private suspend fun record(run: Run) {
        val clock = TimeSource.Monotonic.markNow()
        fun now() = clock.elapsedNow().inWholeMilliseconds
        var lastAudio = 0L
        var openedAt = 0L
        var drainAt = 0L
        var stopCaptureAt = 0L
        var creditSince: Long? = null
        var finishing = false
        var captureEnded = false
        val buffer = VoicePcmBuffer()
        val peer = run.peer

        mutable.value = VoiceSessionState(VoicePhase.PREPARING)
        run.capture = platform.startCapture(run.id)
        voiceRequire(run.capture, VoiceFailure.CAPTURE)
        while (!run.stopped) {
            val time = now()
            if (!isCurrent(run.target)) throw CancellationException("Voice target changed")
            voiceRequire(!run.overflow, VoiceFailure.BUFFER_FULL)
            if (!finishing && (run.released || time >= VoicePcm.MAX_SECONDS * 1000 || buffer.captured == VoicePcm.MAX_BYTES)) {
                finishing = true
                stopCaptureAt = time
                voiceRequire(platform.stopCapture(run.id), VoiceFailure.CAPTURE)
            }
            if (finishing && run.captureStopped && !captureEnded) {
                captureEnded = true
                buffer.finish()
                // An utterance shorter than a standard block should not trigger the target key.
                if (!run.socket && buffer.captured < VoicePcm.FRAME_BYTES) return
            }
            if (!run.socket && buffer.captured >= VoicePcm.FRAME_BYTES) {
                run.socket = platform.open(run.id, run.target)
                voiceRequire(run.socket, VoiceFailure.NETWORK)
                openedAt = time
            }
            if (peer.ready && !peer.ending) {
                while (true) {
                    val next = buffer.peek() ?: break
                    if (!peer.canSend(next.size)) break
                    val pcm = buffer.take()
                    peer.sent(pcm.size)
                    voiceRequire(platform.sendPcm(run.id, pcm), VoiceFailure.NETWORK)
                }
                if (captureEnded && buffer.peek() == null) {
                    peer.ending = true
                    drainAt = time
                    voiceRequire(platform.sendText(run.id, "end"), VoiceFailure.NETWORK)
                }
            }
            val blocked = peer.ready && buffer.peek() != null
            creditSince = if (blocked) creditSince ?: time else null
            voiceRequire(creditSince?.let { time - it < 6000 } ?: true, VoiceFailure.SEND_TIMEOUT)
            voiceRequire(!run.socket || peer.ready || time - openedAt < 15_000, VoiceFailure.PREPARE_TIMEOUT)
            voiceRequire(!peer.ending || time - drainAt < 8000, VoiceFailure.DRAIN_TIMEOUT)
            voiceRequire(if (finishing) run.captureStopped || time - stopCaptureAt < 3000
                else time - lastAudio < if (buffer.captured == 0) 3000 else 1000, VoiceFailure.CAPTURE_TIMEOUT)

            val phase = when {
                finishing -> VoicePhase.DRAINING
                buffer.captured != 0 -> VoicePhase.RECORDING
                else -> VoicePhase.PREPARING
            }
            mutable.value = VoiceSessionState(phase, (buffer.captured / (VoicePcm.SAMPLE_RATE * VoicePcm.SAMPLE_BYTES)))
            when (val event = withTimeoutOrNull(40) { run.events.receive() }) {
                is VoiceEvent.Pcm -> if (!captureEnded) { buffer.append(event.bytes); lastAudio = now() }
                VoiceEvent.CaptureStopped -> run.captureStopped = true
                VoiceEvent.Opened -> {
                    run.opened = true
                    voiceRequire(platform.sendText(run.id, run.target.settings()), VoiceFailure.NETWORK)
                }
                is VoiceEvent.Reply -> when (peer.reply(event.text)) {
                    VoiceReply.PREPARED -> voiceRequire(platform.sendText(run.id, "start"), VoiceFailure.NETWORK)
                    VoiceReply.STOPPED -> {
                        run.stopped = true
                        platform.delivered(peer.sent)
                    }
                    VoiceReply.CREDIT -> creditSince = null
                    VoiceReply.READY -> Unit
                }
                VoiceEvent.Closed -> throw VoiceSessionException(VoiceFailure.NETWORK)
                is VoiceEvent.Failed -> throw VoiceSessionException(event.failure)
                else -> Unit
            }
        }
    }

    private suspend fun cleanup(run: Run): Boolean {
        var confirmed = true
        if (run.capture && !run.captureStopped) platform.stopCapture(run.id)
        if (run.opened && !run.stopped && !run.socketClosed) {
            run.peer.cancelling = true
            if (platform.sendText(run.id, "cancel")) {
                confirmed = withTimeoutOrNull(4000) {
                    while (true) {
                        when (val event = run.events.receive()) {
                            is VoiceEvent.Reply -> if (runCatching { run.peer.reply(event.text) }.getOrNull() == VoiceReply.STOPPED) return@withTimeoutOrNull true
                            VoiceEvent.Closed -> return@withTimeoutOrNull false
                            VoiceEvent.CaptureStopped -> run.captureStopped = true
                            else -> Unit
                        }
                    }
                    @Suppress("UNREACHABLE_CODE")
                    false
                } ?: false
            } else confirmed = false
        }
        if (run.socket && !run.socketClosed) platform.close(run.id)
        val released = withTimeoutOrNull(4000) {
            while ((run.capture && !run.captureStopped) || (run.socket && !run.socketClosed)) {
                if (run.events.receive() == VoiceEvent.CaptureStopped) run.captureStopped = true
            }
            true
        } ?: false
        return confirmed && released
    }
}
