package ernest.airc

data class PreviewQualityConfig(val maxSize: Int, val videoBitRate: Int, val maxFps: Int)

enum class PreviewQuality(val title: String, val config: PreviewQualityConfig) {
    FLUENT("流畅", PreviewQualityConfig(720, 2_000_000, 30)),
    BALANCED("均衡", PreviewQualityConfig(1280, 4_000_000, 30)),
    CLEAR("清晰", PreviewQualityConfig(1920, 8_000_000, 60));

    companion object {
        val default = CLEAR

        fun fromSavedName(name: String?): PreviewQuality =
            entries.firstOrNull { it.name == name } ?: default
    }
}
