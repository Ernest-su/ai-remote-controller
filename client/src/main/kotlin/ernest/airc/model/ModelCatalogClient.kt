package ernest.airc

import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

class ModelCatalogClient : ModelCatalog, AutoCloseable {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).callTimeout(40, TimeUnit.SECONDS).build()

    override fun close() { client.dispatcher.cancelAll(); client.dispatcher.executorService.shutdown(); client.connectionPool.evictAll() }

    override suspend fun fetch(profile: ModelProfile): List<String> {
        val validated = profile.validated()
        return execute(client.newCall(Request.Builder().url("${validated.baseUrl}/models")
            .header("Authorization", "Bearer ${validated.apiKey}").build())) { response ->
            check(response.isSuccessful) { "模型列表请求失败 HTTP ${response.code}" }
            val body = response.body ?: error("模型列表响应为空")
            val source = body.source()
            source.request(MODEL_CATALOG_MAX_BYTES + 1L)
            check(source.buffer.size <= MODEL_CATALOG_MAX_BYTES) { "模型列表超过 1 MB" }
            decodeModelCatalog(source.readUtf8())
        }
    }
}
