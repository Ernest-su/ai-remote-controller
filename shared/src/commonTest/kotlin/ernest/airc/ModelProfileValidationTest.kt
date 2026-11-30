package ernest.airc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ModelProfileValidationTest {
    @Test
    fun rejectsControlCharactersBeforeTrimmingCredentialsOrModelNames() {
        val profile = ModelProfile("https://example.test/v1", "fixture-key", "fixture-model")
        profile.validateFields(requireModel = true)
        assertEquals("请输入有效的 API Key", assertFailsWith<IllegalArgumentException> {
            profile.copy(apiKey = "\nfixture-key").validateFields(requireModel = true)
        }.message)
        assertEquals("模型名称无效", assertFailsWith<IllegalArgumentException> {
            profile.copy(model = "fixture-model\t").validateFields(requireModel = true)
        }.message)
        assertEquals("请选择或输入模型名称", assertFailsWith<IllegalArgumentException> {
            profile.copy(model = " ").validateFields(requireModel = true)
        }.message)
    }
}
