package ernest.airc

import kotlin.test.Test
import kotlin.test.assertEquals

class PreviewQualityTest {
    @Test
    fun usesClearWhenNoValidPreferenceWasSaved() {
        for (name in listOf(null, "", "unknown")) {
            assertEquals(PreviewQuality.CLEAR, PreviewQuality.fromSavedName(name))
        }
    }

    @Test
    fun restoresEverySavedQuality() {
        for (quality in PreviewQuality.entries) {
            assertEquals(quality, PreviewQuality.fromSavedName(quality.name))
        }
    }
}
