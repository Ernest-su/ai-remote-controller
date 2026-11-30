package ernest.airc.harmony

import ernest.airc.RuntimeRelease
import ernest.airc.RuntimeReleaseSource
import ernest.airc.SignedRuntimeManifest
import kotlin.io.encoding.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

internal data class HarmonyVerifiedRelease(val release: RuntimeRelease, val signed: SignedRuntimeManifest)

@Serializable
private data class VerifiedRuntimeManifest(val signed: SignedRuntimeManifest, val appVersionCode: Int)

private fun releaseRequest(deviceId: String? = null) = buildJsonObject {
    val source = RuntimeReleaseSource
    deviceId?.let { put("deviceId", it) }
    put("manifestUrl", source.GITHUB_REPOSITORY + source.MANIFEST_PATH)
    put("publicKey", source.PUBLIC_KEY_DER)
    put("manifestLimit", source.MAX_MANIFEST_BYTES)
    put("signatureLimit", source.MAX_SIGNATURE_BYTES)
}

private fun decodeVerifiedRelease(value: String): HarmonyVerifiedRelease {
    val verified = Json.decodeFromString<VerifiedRuntimeManifest>(value)
    return HarmonyVerifiedRelease(
        RuntimeReleaseSource.decodeVerified(Base64.decode(verified.signed.manifest), verified.appVersionCode),
        verified.signed,
    )
}

internal suspend fun checkHarmonyRuntimeRelease(): HarmonyVerifiedRelease {
    val id = HarmonyTransport.nextId()
    try {
        return decodeVerifiedRelease(HarmonyFileDownloads.call(id, "runtime-release-check", releaseRequest().toString()))
    } finally {
        dispatch(id, "runtime-release-cancel", "")
    }
}

internal suspend fun loadHarmonyRuntimeRelease(deviceId: String): RuntimeRelease? =
    HarmonyFileDownloads.call(HarmonyTransport.nextId(), "runtime-release-load", releaseRequest(deviceId).toString())
        .takeIf { it.isNotBlank() }?.let { decodeVerifiedRelease(it).release }

internal fun harmonyRuntimeReleaseStorageRequest(deviceId: String, signed: SignedRuntimeManifest? = null) = buildJsonObject {
    put("deviceId", deviceId)
    signed?.let { put("signed", Json.encodeToJsonElement(it)) }
}
