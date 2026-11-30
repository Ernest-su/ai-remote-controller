package ernest.airc

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import kotlin.math.roundToInt

/** Binds polling and writes to one runtime session; never infers volume from key presses. */
class RemoteVolumeController(private val scope: CoroutineScope, targets: Flow<MediaControlTarget?>,
    private val onError: (String) -> Unit) {
    private val mutable = MutableStateFlow<RemoteVolume?>(null)
    val state = mutable.asStateFlow()
    private val mutableSetting = MutableStateFlow(false)
    val setting = mutableSetting.asStateFlow()
    private val mutex = Mutex()
    private var snapshotTarget: MediaControlTarget? = null
    init {
        scope.launch {
            targets.collectLatest { target ->
                mutable.value = null
                snapshotTarget = null
                mutableSetting.value = false
                if (target != null) {
                    while (true) {
                        mutex.withLock {
                            try {
                                val output = target.request("media.volume", buildJsonObject {})
                                target.checkCurrent()
                                snapshotTarget = target
                                mutable.value = parseRemoteVolume(output)
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { mutable.value = null }
                        }
                        delay(1_000)
                    }
                }
            }
        }
    }
    fun setFraction(fraction: Float) {
        if (state.value == null) return
        if (!fraction.isFinite() || setting.value) return
        val target = snapshotTarget ?: return
        val percent = (fraction.coerceIn(0f, 1f) * 100).roundToInt()
        mutableSetting.value = true
        scope.launch {
            mutex.withLock {
                try {
                    target.checkCurrent()
                    val output = target.request("media.volume", buildJsonObject {
                        put("percent", percent)
                    })
                    target.checkCurrent()
                    mutable.value = checkNotNull(parseRemoteVolume(output)) { "目标未报告有效媒体音量" }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (runCatching { target.checkCurrent() }.isSuccess) onError(e.message ?: "音量调节失败")
                } finally {
                    if (runCatching { target.checkCurrent() }.isSuccess) mutableSetting.value = false
                }
            }
        }
    }
}
