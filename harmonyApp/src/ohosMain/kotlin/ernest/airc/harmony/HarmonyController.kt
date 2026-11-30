package ernest.airc.harmony

import androidx.compose.ui.window.ComposeArkUIViewController
import ernest.airc.AppShortcuts
import ernest.airc.RemoteLayout
import ernest.airc.ThemeMode
import kotlinx.serialization.json.Json
import kotlinx.cinterop.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.initMainHandler
import kotlin.experimental.ExperimentalNativeApi
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_env
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

@OptIn(ExperimentalNativeApi::class, ExperimentalForeignApi::class)
@CName("AircComposeController")
fun createController(env: napi_env): napi_value {
    initMainHandler(env)
    return ComposeArkUIViewController(env) { HarmonyRemoteApp() }
}

@OptIn(ExperimentalForeignApi::class)
typealias NativeDispatch = CPointer<CFunction<(CPointer<ByteVar>?, CPointer<ByteVar>?, CPointer<ByteVar>?) -> Boolean>>

@OptIn(ExperimentalForeignApi::class)
private var nativeDispatch: NativeDispatch? = null

internal class HarmonyIncomingShare(
    val text: String? = null,
    val error: String? = null,
    val fileToken: String? = null,
    val fileName: String? = null,
)
internal val harmonyIncomingShare = MutableStateFlow<HarmonyIncomingShare?>(null)

internal val harmonyPageActive = MutableStateFlow(true)
internal val harmonyPageHideGeneration = MutableStateFlow(0L)
internal val harmonyTheme = MutableStateFlow(ThemeMode.SYSTEM)
internal val harmonyFolderExport = MutableStateFlow(false)
internal val harmonyKeepAwake = MutableStateFlow(false)
internal val harmonyKeyHaptics = MutableStateFlow(true)
internal val harmonyVolumeKeys = MutableStateFlow(true)
internal var onHarmonyVolumeKey: ((String, String) -> Unit)? = null
internal val harmonyAppShortcuts = MutableStateFlow<Map<String, AppShortcuts>>(emptyMap())

internal fun updateHarmonyAppShortcuts(deviceId: String, change: (AppShortcuts) -> AppShortcuts) {
    val current = harmonyAppShortcuts.value
    val previous = current[deviceId] ?: AppShortcuts()
    val updated = change(previous)
    if (previous == updated) return
    harmonyAppShortcuts.value = current + (deviceId to updated)
    dispatch(deviceId, "app-shortcuts-save", Json.encodeToString(updated))
}

internal val harmonyRemoteLayouts = MutableStateFlow<Map<String, RemoteLayout>>(emptyMap())

internal fun saveHarmonyRemoteLayout(deviceId: String, layout: RemoteLayout) {
    if (!layout.valid()) return
    harmonyRemoteLayouts.value += deviceId to layout
    dispatch(deviceId, "remote-layout-save", Json.encodeToString(layout))
}

internal data class HarmonyPhonePasteResult(val id: String, val text: String? = null, val error: String? = null)
internal val harmonyPhonePasteResult = MutableStateFlow<HarmonyPhonePasteResult?>(null)

internal val harmonyTvImeDevices = MutableStateFlow<Set<String>>(emptySet())

internal fun setHarmonyTvInputMode(deviceId: String, useIme: Boolean) {
    val current = harmonyTvImeDevices.value
    val updated = if (useIme) current + deviceId else current - deviceId
    if (updated == current) return
    harmonyTvImeDevices.value = updated
    dispatch("", "tv-input-modes-save", Json.encodeToString(updated))
}

internal val harmonyVersion = MutableStateFlow("未知")

internal fun setHarmonyTheme(mode: ThemeMode) {
    harmonyTheme.value = mode
    dispatch("", "theme-save", mode.name)
}

internal fun setHarmonyKeepAwake(enabled: Boolean) {
    harmonyKeepAwake.value = enabled
    dispatch("", "keep-awake-save", enabled.toString())
}

internal fun setHarmonyKeyHaptics(enabled: Boolean) {
    harmonyKeyHaptics.value = enabled
    dispatch("", "key-haptics-save", enabled.toString())
}

internal fun setHarmonyVolumeKeys(enabled: Boolean) {
    harmonyVolumeKeys.value = enabled
    dispatch("", "volume-keys-save", enabled.toString())
}

internal var onHarmonyBack: (() -> Boolean)? = null

@OptIn(ExperimentalNativeApi::class, ExperimentalForeignApi::class)
@CName("AircSetDispatch")
fun setDispatch(dispatch: NativeDispatch?) {
    nativeDispatch = dispatch
    if (dispatch == null) {
        HarmonyTransport.detach()
        HarmonyAdb.detach()
    }
}

@OptIn(ExperimentalNativeApi::class, ExperimentalForeignApi::class)
@CName("AircReceive")
fun receive(id: CPointer<ByteVar>, kind: CPointer<ByteVar>, data: CPointer<ByteVar>) {
    val operation = kind.toKString()
    val payload = data.toKString()
    when {
        operation == "mouse-gyro-sample" -> HarmonyMouseMotion.sample(id.toKString(), payload)
        operation == "page-active" -> {
            val active = payload == "true"
            if (!active && harmonyPageActive.value) {
                harmonyPageHideGeneration.value++
                HarmonyVoice.controller.cancel()
            }
            harmonyPageActive.value = active
        }
        operation == "app-shortcuts-loaded" -> runCatching {
            Json.decodeFromString<AppShortcuts>(payload)
        }.getOrNull()?.let { saved ->
            harmonyAppShortcuts.value = harmonyAppShortcuts.value + (id.toKString() to saved)
        }
        operation == "remote-layout-loaded" -> runCatching {
            Json.decodeFromString<RemoteLayout>(payload)
        }.getOrNull()?.takeIf(RemoteLayout::valid)?.let { layout ->
            harmonyRemoteLayouts.value += id.toKString() to layout
        }
        operation == "tv-input-paste-text" -> {
            val text = runCatching { Json.decodeFromString<String>(payload) }.getOrNull()
            harmonyPhonePasteResult.value = HarmonyPhonePasteResult(
                id.toKString(), text = text, error = "无法读取手机剪贴板".takeIf { text == null },
            )
        }
        operation == "tv-input-paste-error" ->
            harmonyPhonePasteResult.value = HarmonyPhonePasteResult(id.toKString(), error = payload)
        operation == "tv-input-paste-cancelled" ->
            harmonyPhonePasteResult.value = HarmonyPhonePasteResult(id.toKString())
        operation == "tv-input-modes-loaded" -> runCatching {
            Json.decodeFromString<Set<String>>(payload)
        }.getOrNull()?.let { harmonyTvImeDevices.value = it }
        operation == "share-file-incoming" -> harmonyIncomingShare.value =
            HarmonyIncomingShare(fileToken = id.toKString(), fileName = payload)
        operation == "share-text-incoming" -> harmonyIncomingShare.value = HarmonyIncomingShare(text = payload)
        operation == "share-text-error" -> harmonyIncomingShare.value = HarmonyIncomingShare(error = payload)
        operation == "file-folder-export-capability" -> harmonyFolderExport.value = payload == "true"
        operation == "theme-loaded" -> harmonyTheme.value = ThemeMode.fromStored(payload)
        operation == "volume-keys-loaded" -> harmonyVolumeKeys.value = payload == "true"
        operation == "volume-key-event" -> onHarmonyVolumeKey?.invoke(id.toKString(), payload)
        operation == "key-haptics-loaded" -> harmonyKeyHaptics.value = payload == "true"
        operation == "keep-awake-loaded" -> harmonyKeepAwake.value = payload == "true"
        operation == "prefer-root-loaded" -> HarmonyAdb.loadRootPreference(payload)
        operation == "prefer-root-saved" -> HarmonyAdb.receiveRootPreferenceSave(id.toKString(), payload == "true")
        operation == "app-version" -> harmonyVersion.value = payload
        operation == "device-history-loaded" -> HarmonyDeviceHistory.load(payload)
        operation.startsWith("device-discovery-") -> HarmonyDeviceDiscovery.receive(id.toKString(), operation, payload)
        operation.startsWith("device-diagnostic-") -> HarmonyNetworkDiagnostics.receive(id.toKString(), operation, payload)
        operation.startsWith("adb-") -> HarmonyAdb.receive(id.toKString(), operation, payload)
        operation.startsWith("voice-") -> HarmonyVoice.receive(id.toKString(), operation, payload)
        operation.startsWith("mirror-") -> HarmonyMirror.receive(id.toKString(), operation, payload)
        operation == "file-player-state" -> HarmonyFilePlayback.receive(id.toKString(), payload)
        else -> HarmonyTransport.receive(id.toKString(), operation, payload)
    }
}

@OptIn(ExperimentalNativeApi::class)
@CName("AircBack")
fun handleBack(): Boolean = onHarmonyBack?.invoke() ?: false

@OptIn(ExperimentalForeignApi::class)
internal fun dispatch(id: String, kind: String, data: String): Boolean = memScoped {
    nativeDispatch?.invoke(id.cstr.ptr, kind.cstr.ptr, data.cstr.ptr) ?: false
}
