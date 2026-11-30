package ernest.airc

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val MODEL_CATALOG_MAX_BYTES = 1024 * 1024

@Serializable
private data class CatalogResponse(val data: List<CatalogEntry>)

@Serializable
private data class CatalogEntry(val id: String)

private val catalogJson = Json { ignoreUnknownKeys = true }

fun decodeModelCatalog(response: String): List<String> {
    val entries = catalogJson.decodeFromString<CatalogResponse>(response).data
    check(entries.size <= 2000) { "模型列表超过 2000 项" }
    check(entries.all { it.id.isNotBlank() && it.id.length <= 256 && it.id.none(Char::isISOControl) }) {
        "模型列表包含无效名称"
    }
    return entries.map { it.id }.distinct().sorted()
}
