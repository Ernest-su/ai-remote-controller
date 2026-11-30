package ernest.airc.harmony

import ernest.airc.TvImeStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

internal data class HarmonyTvTextState(
    val draft: String = "",
    val busy: Boolean = false,
    val message: String? = null,
    val error: String? = null,
    val useIme: Boolean = false,
    val ime: TvImeStatus? = null,
) {
    val invalid: String? get() = when {
        useIme -> if (draft.encodeToByteArray().size > 65536) "电视文字输入最多支持 64 KB UTF-8。" else null
        draft.length > 2048 -> "电视文字输入最多支持 2048 个字符。"
        draft.any { it !in ' '..'~' } -> "当前输入方式仅支持可打印 ASCII 字符。"
        draft.windowed(2).count { it == "%s" } > 8 -> "请减少连续输入中的 %s 序列。"
        else -> null
    }
}

internal class HarmonyTvText(private val scope: CoroutineScope) {
    private val mutable = MutableStateFlow(HarmonyTvTextState())
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private var targetSession: String? = null
    private var targetId: String? = null

    fun syncTarget() {
        val session = HarmonyTransport.sessionKey
        val id = session?.let { HarmonyTransport.status.value?.deviceId }
        if (targetSession == session && targetId == id) return
        targetSession = session
        targetId = id
        job?.cancel()
        job = null
        mutable.update { HarmonyTvTextState(draft = it.draft, useIme = id in harmonyTvImeDevices.value) }
    }

    private fun updateForSession(session: String, change: (HarmonyTvTextState) -> HarmonyTvTextState) {
        if (session == targetSession && session == HarmonyTransport.sessionKey) mutable.update(change)
    }

    fun edit(draft: String) {
        mutable.update { if (it.busy) it else it.copy(draft = draft, message = null, error = null) }
    }

    fun pasteError(message: String) {
        mutable.update { if (it.busy) it else it.copy(message = null, error = message) }
    }

    fun selectIme(useIme: Boolean) {
        syncTarget()
        if (state.value.busy) return
        targetId?.let { setHarmonyTvInputMode(it, useIme) }
        mutable.update { it.copy(useIme = useIme, error = null, message = null) }
    }

    enum class ImeAction { STATUS, ENABLE, RESTORE, COMMIT }

    fun useIme(port: Int?, wireless: Boolean, wirelessGuid: String?, action: ImeAction) {
        syncTarget()
        val session = targetSession ?: return
        val prior = state.value
        if (prior.busy) return
        if (action == ImeAction.COMMIT &&
            (!prior.useIme || prior.draft.isBlank() || prior.invalid != null || prior.ime?.selected != true || !prior.ime.aligned)) return
        val host = HarmonyTransport.connectedHost()
        if (host == null || (port?.let { it in 1..65535 } != true && (!wireless || wirelessGuid.isNullOrBlank()))) {
            mutable.update { it.copy(error = "请先连接电视，并在设备页填写可用的 ADB 端口") }
            return
        }
        val target = runCatching { HarmonyTransport.fileBrowserTarget() }.getOrNull() ?: return
        mutable.update { it.copy(busy = true, message = null, error = null) }
        job = scope.launch {
            try {
                val result = HarmonyAdb.withTvIme(host, port, wireless, wirelessGuid, target::checkCurrent) { ime ->
                    when (action) {
                        ImeAction.STATUS -> ime.status()
                        ImeAction.ENABLE -> ime.enable()
                        ImeAction.RESTORE -> ime.restore()
                        ImeAction.COMMIT -> ime.commit(prior.draft)
                    }
                }
                target.checkCurrent()
                updateForSession(session) {
                    if (action == ImeAction.COMMIT) it.copy(ime = result, draft = "", message = "输入法已确认提交文字")
                    else it.copy(ime = result)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                updateForSession(session) { it.copy(error = error.message ?: "电视输入法操作失败") }
            } finally {
                updateForSession(session) { it.copy(busy = false) }
            }
        }
    }

    fun send(available: Boolean) {
        syncTarget()
        val session = targetSession ?: return
        val value = state.value
        if (!available || value.useIme || value.busy || value.draft.isBlank() || value.invalid != null) return
        val target = runCatching { HarmonyTransport.fileBrowserTarget() }.getOrNull() ?: return
        mutable.update { it.copy(busy = true, message = null, error = null) }
        job = scope.launch {
            try {
                val response = target.request("remote.text", buildJsonObject { put("text", value.draft) })
                target.checkCurrent()
                val receipt = Json.parseToJsonElement(response).jsonObject
                check(receipt["submitted"]?.jsonPrimitive?.booleanOrNull == true &&
                    receipt["characters"]?.jsonPrimitive?.intOrNull == value.draft.length) { "目标未确认提交，草稿已保留" }
                updateForSession(session) { it.copy(draft = "", message = "已提交，请在电视上核对输入结果") }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                updateForSession(session) { it.copy(error = error.message ?: "无法提交文字，草稿已保留") }
            } finally {
                updateForSession(session) { it.copy(busy = false) }
            }
        }
    }

    fun cancel() { job?.cancel() }

}
