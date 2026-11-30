package ernest.airc

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class CatalogSource(val file: File, val finalUrl: String, val apk: Boolean, val sha256: String)

class CatalogSourceClient : AutoCloseable {
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    suspend fun download(url: String, directory: File, apkOnly: Boolean = false, progress: (Long, Long?) -> Unit = { _, _ -> }): CatalogSource {
        directory.mkdirs()
        val file = File.createTempFile("catalog-", ".apk", directory)
        try {
            val context = currentCoroutineContext()
            return execute(client.newCall(Request.Builder().url(catalogUrl(url)).build())) { response ->
                check(response.isSuccessful) { "下载失败 HTTP ${response.code}" }
                val body = checkNotNull(response.body)
                val source = body.source()
                val apk = source.request(4) && source.buffer[0] == 0x50.toByte() && source.buffer[1] == 0x4b.toByte() && source.buffer[2] == 3.toByte() && source.buffer[3] == 4.toByte()
                check(!apkOnly || apk) { "下载内容不是 APK" }
                val limit = if (apk) 4L*1024*1024*1024 else 2L*1024*1024
                val total = body.contentLength().takeIf { it >= 0 }
                check(total == null || total <= limit) { "下载内容超过大小限制" }
                val digest = MessageDigest.getInstance("SHA-256")
                var count = 0L
                source.inputStream().use { input -> file.outputStream().use { output ->
                    val buffer = ByteArray(64*1024)
                    while (true) {
                        context.ensureActive()
                        val read = input.read(buffer); if (read < 0) break
                        count += read; check(count <= limit) { "下载内容超过大小限制" }
                        output.write(buffer, 0, read); digest.update(buffer, 0, read)
                        progress(count, total)
                    }
                } }
                check(count > 0 && (total == null || total == count)) { "下载内容为空或不完整" }
                CatalogSource(file, catalogUrl(response.request.url.toString()), apk, digest.digest().hex())
            }
        } catch (e: Exception) { file.delete(); throw e }
    }
    override fun close() { client.dispatcher.cancelAll(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown() }
}
