package ernest.airc.harmony

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import ernest.airc.*
import kotlin.io.encoding.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.skia.Image as SkiaImage

@Serializable
private data class CatalogLoadResult(val address: String, val document: String? = null)

internal class HarmonyCatalog(private val scope: CoroutineScope) {
    private val mutable = MutableStateFlow(CatalogBrowserState())
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private var historyLoaded = false

    suspend fun restoreHistory() {
        if (historyLoaded) return
        val value = HarmonyFileDownloads.call(HarmonyTransport.nextId(), "file-catalog-history-read", "")
        val history = runCatching { Json.decodeFromString<List<String>>(value) }.getOrDefault(emptyList())
        mutable.update { current ->
            val recent = (current.recent + history).distinct().take(20)
            current.copy(recent = recent, address = current.address.ifBlank { recent.firstOrNull().orEmpty() })
        }
        historyLoaded = true
    }

    private fun persistHistory() {
        dispatch("", "file-catalog-history-save", Json.encodeToString(state.value.recent))
    }

    fun address(value: String) { mutable.update { it.copy(address = value, error = null) } }

    fun load(address: String, onApk: (String) -> Unit) {
        if (address.isBlank() || state.value.busy) return
        val id = HarmonyTransport.nextId()
        mutable.update { it.copy(address = address, busy = true, error = null) }
        job = scope.launch {
            try {
                val response = Json.decodeFromString<CatalogLoadResult>(
                    HarmonyFileDownloads.call(id, "file-catalog-load", address.trim()),
                )
                if (response.document == null) {
                    mutable.update { it.copy(address = response.address) }
                    onApk(response.address)
                } else {
                    accept(response)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutable.update { it.copy(error = error.message ?: "无法读取应用列表") }
            } finally {
                dispatch(id, "file-catalog-cancel", "")
                mutable.update { it.copy(busy = false) }
            }
        }
    }

    fun scan(onApk: (String) -> Unit) {
        if (state.value.busy) return
        val id = HarmonyTransport.nextId()
        mutable.update { it.copy(busy = true, error = null) }
        job = scope.launch {
            var addressToLoad: String? = null
            try {
                val payload = HarmonyFileDownloads.call(id, "file-catalog-scan", "")
                val scanned = if (payload.isEmpty()) "" else Json.decodeFromString<String>(payload).trim()
                if (scanned.startsWith("{")) {
                    val response = Json.decodeFromString<CatalogLoadResult>(
                        HarmonyFileDownloads.call(id, "file-catalog-document", scanned),
                    )
                    accept(response)
                } else if (scanned.isNotEmpty()) {
                    addressToLoad = scanned
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutable.update { it.copy(error = error.message ?: "无法读取二维码") }
            } finally {
                mutable.update { it.copy(busy = false) }
            }
            addressToLoad?.let { load(it, onApk) }
        }
    }

    private suspend fun accept(response: CatalogLoadResult) {
        val catalog = withContext(Dispatchers.Default) {
            validateAppCatalog(requireNotNull(response.document)) { resolved ->
                require(resolved.startsWith("http://") || resolved.startsWith("https://")) { "列表地址无效" }
                resolved
            }
        }
        val address = response.address.takeIf(String::isNotBlank)
        mutable.update {
            it.copy(
                address = address ?: it.address,
                catalog = catalog,
                selectedUrl = address,
                recent = if (address == null) it.recent else (listOf(address) + it.recent).distinct().take(20),
            )
        }
        if (address != null) persistHistory()
    }

    fun removeRecent(url: String) {
        mutable.update { it.copy(recent = it.recent - url) }
        persistHistory()
    }

    fun error(message: String) { mutable.update { it.copy(error = message) } }

    fun cancel() { job?.cancel() }
}

@Composable
internal fun HarmonyCatalogIcon(url: String) {
    val bitmap by produceState<ImageBitmap?>(null, url) {
        val id = HarmonyTransport.nextId()
        value = null
        try {
            val bytes = HarmonyFileDownloads.call(id, "file-catalog-icon", url)
            value = withContext(Dispatchers.Default) {
                val image = SkiaImage.makeFromEncoded(Base64.decode(bytes))
                check(image.width > 0 && image.height > 0 && image.width.toLong() * image.height <= 4_000_000L)
                image.toComposeImageBitmap()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            value = null
        } finally {
            dispatch(id, "file-catalog-cancel", "")
        }
    }
    val icon = bitmap
    if (icon != null) Image(icon, null, Modifier.size(48.dp))
    else Icon(ManagementIcons.Apps, null, Modifier.size(48.dp), tint = RemoteColors.Secondary)
}
