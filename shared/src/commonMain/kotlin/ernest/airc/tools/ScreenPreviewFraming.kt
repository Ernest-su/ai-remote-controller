package ernest.airc

const val MAX_PREVIEW_FRAME_BYTES = 16 * 1024 * 1024

fun ScreenPreviewDescriptor.requireValidPreview() {
    require(id.matches(Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")) &&
        path == "/preview/$id") { "无效预览路径" }
    require(mimeType == "application/x-airc-preview" && format == "airc-png-v1") { "不支持的预览格式" }
    require(intervalMs in 500..5000 && durationSeconds in 10..120 && claimWithinSeconds == 30 &&
        maxFrameBytes == MAX_PREVIEW_FRAME_BYTES) { "无效预览限制" }
}

/** Incremental decoder that owns at most one partial frame at a time. */
class ScreenPreviewFraming(
    private val descriptor: ScreenPreviewDescriptor,
    private val onFrame: (ScreenPreviewFrame) -> Unit,
) {
    init { descriptor.requireValidPreview() }

    private var buffer = ByteArray(8)
    private var offset = 0
    private var stage = Stage.MAGIC
    private var count = 0L
    private var elapsed = 0L
    private var sequence = 0L
    private var width = 0
    private var height = 0
    private var clock = 0L
    private enum class Stage { MAGIC, HEADER, PNG, ERROR, END }

    fun accept(chunk: ByteArray, length: Int = chunk.size) {
        require(length in 0..chunk.size)
        var cursor = 0
        while (cursor < length) {
            if (stage == Stage.END) return
            val size = minOf(length - cursor, buffer.size - offset)
            chunk.copyInto(buffer, offset, cursor, cursor + size)
            cursor += size
            offset += size
            if (offset == buffer.size) consume()
        }
    }

    val complete: Boolean get() = stage == Stage.END

    fun finish() {
        check(stage == Stage.END) { "预览流提前结束" }
    }

    private fun next(stage: Stage, size: Int) {
        this.stage = stage
        buffer = ByteArray(size)
        offset = 0
    }

    private fun consume() {
        when (stage) {
            Stage.MAGIC -> {
                check(buffer.contentEquals("AIRCPRV1".encodeToByteArray())) { "预览流版本不匹配" }
                next(Stage.HEADER, 24)
            }
            Stage.HEADER -> {
                sequence = uint(0)
                width = uint(4).toInt()
                height = uint(8).toInt()
                val size = uint(12).toInt()
                clock = (uint(16) shl 32) or uint(20)
                check(clock >= elapsed && clock <= descriptor.durationSeconds * 1000L + 30_000L) { "预览时间戳无效" }
                if (width == 0 && height == 0) {
                    check(sequence == count && size in 0..1024) { "预览结束记录无效" }
                    if (size == 0) next(Stage.END, 0) else next(Stage.ERROR, size)
                } else {
                    check(sequence == count + 1 && sequence <= 241 && width in 1..16384 && height in 1..16384 &&
                        width.toLong() * height <= 32L * 1024 * 1024 && size in 33..MAX_PREVIEW_FRAME_BYTES) {
                        "预览帧序号、尺寸或长度无效"
                    }
                    next(Stage.PNG, size)
                }
            }
            Stage.PNG -> {
                val png = buffer
                checkPngHeader(png, width, height)
                count = sequence
                elapsed = clock
                next(Stage.HEADER, 24)
                onFrame(ScreenPreviewFrame(sequence, clock, width, height, png))
            }
            Stage.ERROR -> error(buffer.decodeToString())
            Stage.END -> Unit
        }
    }

    private fun uint(index: Int): Long =
        (0..3).fold(0L) { value, step -> (value shl 8) or (buffer[index + step].toLong() and 255) }
}
