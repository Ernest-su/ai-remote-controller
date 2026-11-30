package ernest.airc

import kotlinx.serialization.Serializable

@Serializable
data class BinaryArtifact(
    val id: String,
    val path: String,
    val mimeType: String,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val expiresInSeconds: Int,
)


const val MAX_SCREEN_ARTIFACT_BYTES = 16L * 1024 * 1024

fun BinaryArtifact.requirePngDescriptor() {
    require(id.matches(Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}"))) { "无效资源 ID" }
    require(path == "/artifacts/$id") { "无效资源路径" }
    require(mimeType == "image/png" && sizeBytes in 33..MAX_SCREEN_ARTIFACT_BYTES) { "无效截图类型或大小" }
    require(width in 1..16384 && height in 1..16384 && width.toLong() * height <= 32L * 1024 * 1024) { "无效截图尺寸" }
}

fun BinaryArtifact.checkPng(bytes: ByteArray) {
    check(bytes.size.toLong() == sizeBytes) { "截图数据长度不匹配" }
    checkPngHeader(bytes, width, height)
}

internal fun checkPngHeader(bytes: ByteArray, width: Int, height: Int) {
    check(bytes.size >= 33) { "截图数据长度不匹配" }
    check(bytes.copyOfRange(0, 8).contentEquals(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10))) { "截图数据不是 PNG" }
    fun uint32At(index: Int): Int =
        (0..3).fold(0) { value, offset -> (value shl 8) or (bytes[index + offset].toInt() and 255) }
    check(uint32At(8) == 13 && uint32At(12) == 0x49484452 &&
        uint32At(16) == width && uint32At(20) == height) { "截图 PNG 尺寸不匹配" }
}
