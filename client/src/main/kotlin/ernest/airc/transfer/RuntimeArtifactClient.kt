package ernest.airc

import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Downloads only server-issued PNG resources from the explicitly selected target. */
class RuntimeArtifactClient : AutoCloseable {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()

    suspend fun download(host: String, port: Int, artifact: BinaryArtifact): ByteArray {
        artifact.requirePngDescriptor()
        return execute(client.newCall(Request.Builder().url(RuntimeConnection.url(host, port, artifact.path)).build())) { response ->
            check(response.isSuccessful) { "截图下载失败 HTTP ${response.code}，请重新截图" }
            val body = checkNotNull(response.body)
            check(body.contentType()?.toString() == "image/png") { "截图响应类型不匹配" }
            check(body.contentLength() == -1L || body.contentLength() == artifact.sizeBytes) { "截图响应长度不匹配" }
            val source = body.source()
            source.request(artifact.sizeBytes + 1)
            val bytes = source.buffer.readByteArray()
            artifact.checkPng(bytes)
            bytes
        }
    }
    suspend fun downloadFile(host: String, port: Int, artifact: FileArtifact): ByteArray {
        require(artifact.id.matches(Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")) && artifact.path == "/artifacts/${artifact.id}") { "无效文件资源路径" }
        require(artifact.mimeType == "application/octet-stream" && artifact.sizeBytes in 0..MAX_BYTES) { "无效文件类型或大小" }
        require(validTargetFileName(artifact.name) && artifact.sha256.matches(Regex("[a-f0-9]{64}"))) { "无效文件名称或摘要" }
        return execute(client.newCall(Request.Builder().url(RuntimeConnection.url(host, port, artifact.path)).build())) { response ->
            check(response.isSuccessful) { "文件下载失败 HTTP ${response.code}，请重新请求" }
            val body = checkNotNull(response.body)
            check(body.contentType()?.toString() == artifact.mimeType) { "文件响应类型不匹配" }
            check(body.contentLength() == -1L || body.contentLength() == artifact.sizeBytes) { "文件响应长度不匹配" }
            val source = body.source(); source.request(artifact.sizeBytes + 1)
            val bytes = source.buffer.readByteArray()
            check(bytes.size.toLong() == artifact.sizeBytes) { "文件数据长度不匹配" }
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
            check(digest == artifact.sha256) { "文件 SHA-256 不匹配，请重新下载" }
            bytes
        }
    }
    override fun close() { client.dispatcher.cancelAll(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown() }
    companion object { const val MAX_BYTES = MAX_SCREEN_ARTIFACT_BYTES }
}
