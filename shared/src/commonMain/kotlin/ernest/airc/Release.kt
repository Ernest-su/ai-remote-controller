package ernest.airc

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class SignedRuntimeManifest(val manifest: String, val signature: String)

/** Project-owned release endpoint and trust root, compiled into each control app. */
object RuntimeReleaseSource {
    const val GITHUB_REPOSITORY = "https://github.com/Ernest-su/ai-remote-controller"
    const val MANIFEST_PATH = "/releases/latest/download/manifest.json"
    const val MAX_MANIFEST_BYTES = 256 * 1024
    const val MAX_SIGNATURE_BYTES = 4096
    const val PUBLIC_KEY_DER = "MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEAzyLDjfxcoVK+/dEdQo/f60KocUjrSfkhqMnpyyU+gJotgp+JqSuKznGrtn6gXkkwTWtUqwlbdHSw+j/xYdsXJkbexuwlT83isln86vIn+ZusBq9HmCyim45ETPC5K7Tlt8jZFJBHmJ4SWTASQlwWEtiB8ManRI/p3S7xwBK7kxCFWHPX0s04aniFLOgEPoYcFaRTaHxBuVbvOoNPpAlIxcnWIvw7IW8jUL4eRTKF0WYJFwoaC62sCPixu90KH3Kdxbw59LmJDZ89Z1dP0eKOEx5lrCcRfsNWgYO8VDTyC0wvpeiGxwvMHeVPv9+MKN74fgMzjC//6rL4BA4cD/o0B7btIBHLYnJHLEkvSBHm/MT32TEl374QjrFRcqGhKEjlE9Jt4jaBx4uMVVllGl/YUaZ5Lqx+EoeAmzmHauS1mFSnzAYbTbwFcx7H1ZdnQACKUzQiSINt9piMUbAXawytVoUQPVx6rW8BtO/UDx3AUnVt9s6g8llYdeKcDoc4axsPAgMBAAE="

    private val json = Json { ignoreUnknownKeys = true }

    /** Call only after verifying the signature over the original manifest bytes. */
    fun decodeVerified(manifest: ByteArray, appVersionCode: Int): RuntimeRelease =
        json.decodeFromString<RuntimeRelease>(manifest.decodeToString(throwOnInvalidSequence = true))
            .also { it.validate(appVersionCode, online = true) }
}

@Serializable
data class RuntimeAsset(val abi: String, val file: String, val sha256: String, val size: Long, val url: String? = null)

@Serializable
data class RuntimeRelease(
    val version: String,
    val protocol: Int,
    val assets: List<RuntimeAsset>,
    val minAppVersionCode: Int = 1,
    val maxAppVersionCode: Int? = null,
) {
    fun validate(appVersionCode: Int, online: Boolean = false) {
        require(version.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:[-+][a-zA-Z0-9.-]+)?"))) { "无效的程序版本" }
        require(protocol == PROTOCOL_VERSION) { "二进制协议不兼容" }
        require(minAppVersionCode > 0 && (maxAppVersionCode == null || maxAppVersionCode >= minAppVersionCode)) { "无效的应用兼容范围" }
        require(appVersionCode >= minAppVersionCode && (maxAppVersionCode == null || appVersionCode <= maxAppVersionCode)) { "当前应用版本与发布不兼容" }
        require(assets.isNotEmpty() && assets.map { it.abi }.distinct().size == assets.size) { "发布 ABI 为空或重复" }
        assets.forEach {
            require(it.abi in setOf("arm64-v8a", "armeabi-v7a", "x86_64")) { "不支持的发布 ABI" }
            require(it.file.matches(Regex("[a-zA-Z0-9_-][a-zA-Z0-9_.-]*"))) { "无效的资产文件名" }
            require(it.sha256.matches(Regex("[a-f0-9]{64}")) && it.size in 1..128L * 1024 * 1024) { "无效的资产摘要或大小" }
            if (online) require(it.url?.startsWith("https://") == true) { "在线资产需要 HTTPS 地址" }
        }
    }
    fun selectAsset(abis: List<String>): RuntimeAsset =
        abis.firstNotNullOfOrNull { abi -> assets.find { it.abi == abi.trim() } }
            ?: error("发布不支持目标 ABI：${abis.joinToString()}")
}
