package ernest.airc.harmony

import ernest.airc.MODEL_CATALOG_MAX_BYTES
import ernest.airc.decodeModelCatalog
import ernest.airc.ModelProfileActions
import ernest.airc.ModelProfileController
import ernest.airc.ModelProfileSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class HarmonyModelProfile private constructor(
    private val controller: ModelProfileController,
) : ModelProfileActions by controller {
    fun sync() {
        val session = HarmonyTransport.sessionKey ?: return
        controller.sync(connected = true) { profile ->
            HarmonyTransport.updateModel(session, "configure", buildJsonObject {
                put("baseUrl", profile.baseUrl)
                put("apiKey", profile.apiKey)
                put("model", profile.model)
            }, configured = true)
        }
    }

    fun clear() {
        val session = HarmonyTransport.sessionKey ?: return
        controller.clearTarget(connected = true) {
            HarmonyTransport.updateModel(session, "clear_model", JsonObject(emptyMap()), configured = false)
        }
    }

    companion object {
        suspend fun load(scope: CoroutineScope): HarmonyModelProfile {
            val snapshot = try {
                val payload = withTimeout(10_000) {
                    HarmonyFileDownloads.call(HarmonyTransport.nextId(), "model-profiles-read", "")
                }
                Result.success(Json.decodeFromString<ModelProfileSnapshot>(payload))
            } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
                Result.failure(error)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Result.failure(error)
            }
            return HarmonyModelProfile(ModelProfileController(
                initialSnapshot = snapshot,
                writeSnapshot = {
                    HarmonyFileDownloads.call(HarmonyTransport.nextId(), "model-profiles-write", Json.encodeToString(it))
                },
                catalog = { profile ->
                    val url = canonicalHarmonyModelUrl(profile.baseUrl)
                    val response = HarmonyFileDownloads.call(
                        HarmonyTransport.nextId(),
                        "model-catalog",
                        buildJsonObject {
                            put("url", "$url/models")
                            put("apiKey", profile.apiKey)
                            put("maxBytes", MODEL_CATALOG_MAX_BYTES)
                        }.toString(),
                    )
                    decodeModelCatalog(response)
                },
                scope = scope,
                canonicalUrl = ::canonicalHarmonyModelUrl,
            ))
        }
    }
}

private fun canonicalHarmonyModelUrl(value: String): String {
    val address = value.trim().trimEnd('/')
    val authority = address.substringAfter("://", "").substringBefore('/')
    require(Regex("https?://[^\\s?#]+", RegexOption.IGNORE_CASE).matches(address) &&
        authority.isNotBlank() && '@' !in authority) { "请输入有效的 HTTP(S) API 地址" }
    return address
}
