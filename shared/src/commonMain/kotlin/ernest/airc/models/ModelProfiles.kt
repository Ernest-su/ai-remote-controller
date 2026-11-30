package ernest.airc

import kotlinx.serialization.Serializable
import kotlinx.coroutines.flow.StateFlow

@Serializable
data class ModelProfile(
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    val models: List<String> = emptyList(),
    val fetchedAt: Long? = null,
) {
    override fun toString() = "ModelProfile(baseUrl=$baseUrl, model=$model, apiKey=<redacted>)"
}

fun ModelProfile.validateFields(requireModel: Boolean = false) {
    require(apiKey.isNotBlank() && apiKey.length <= 8192 && apiKey.none { it.isISOControl() }) {
        "请输入有效的 API Key"
    }
    require(model.length <= 256 && model.none { it.isISOControl() }) { "模型名称无效" }
    if (requireModel) require(model.isNotBlank()) { "请选择或输入模型名称" }
}

fun ModelProfile.validated(canonicalize: (String) -> String, requireModel: Boolean = false): ModelProfile {
    validateFields(requireModel)
    return copy(baseUrl = canonicalize(baseUrl), apiKey = apiKey.trim(), model = model.trim())
}

@Serializable
data class ModelProfileSnapshot(val profiles: List<ModelProfile> = emptyList(), val selectedUrl: String? = null)

interface ModelProfileStore {
    fun read(): ModelProfileSnapshot
    fun write(snapshot: ModelProfileSnapshot)
}

data class ModelProfileState(
    val profiles: List<ModelProfile> = emptyList(),
    val draft: ModelProfile = ModelProfile(),
    val fetching: Boolean = false,
    val syncing: Boolean = false,
    val message: String = "",
)

fun interface ModelCatalog {
    suspend fun fetch(profile: ModelProfile): List<String>
}

interface ModelDraftActions {
    val state: StateFlow<ModelProfileState>
    fun editUrl(value: String)
    fun editKey(value: String)
    fun editModel(value: String)
}

interface ModelProfileActions : ModelDraftActions {
    val canFetch: Boolean get() = true
    fun select(url: String?)
    fun delete(url: String)
    fun save()
    fun fetch()
}
