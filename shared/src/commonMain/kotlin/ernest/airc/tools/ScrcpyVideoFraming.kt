package ernest.airc

/** Headers from the scrcpy 4.0 H.264 video channel. */
object ScrcpyVideoFraming {
    private const val H264 = 0x68323634L
    private const val SESSION = Long.MIN_VALUE
    private const val CONFIG = 1L shl 62
    private const val KEY_FRAME = 1L shl 61
    private const val MAX_PACKET_BYTES = 16 * 1024 * 1024

    const val CODEC_HEADER_BYTES = 4
    const val RECORD_HEADER_BYTES = 12

    sealed interface Record {
        data class Session(val width: Int, val height: Int) : Record
        data class Packet(val sizeBytes: Int, val presentationTimeUs: Long, val config: Boolean, val keyFrame: Boolean) : Record
    }

    fun requireH264(header: ByteArray) {
        require(header.size == CODEC_HEADER_BYTES)
        val codec = header.readBigEndian(0, CODEC_HEADER_BYTES)
        require(codec == H264) { "Unsupported scrcpy video codec: 0x${codec.toString(16)}" }
    }

    fun record(header: ByteArray): Record {
        require(header.size == RECORD_HEADER_BYTES)
        val stamp = header.readBigEndian(0, 8)
        if (stamp and SESSION != 0L) {
            val width = header.readBigEndian(4, 4).toInt()
            val height = header.readBigEndian(8, 4).toInt()
            require(width in 1..4096 && height in 1..4096 && width.toLong() * height <= 4096L * 2160) {
                "Invalid video dimensions"
            }
            return Record.Session(width, height)
        }

        val size = header.readBigEndian(8, 4).toInt()
        require(size in 1..MAX_PACKET_BYTES) { "Invalid video packet size: $size" }
        val config = stamp and CONFIG != 0L
        return Record.Packet(size, if (config) 0 else stamp and (KEY_FRAME - 1), config, stamp and KEY_FRAME != 0L)
    }

    private fun ByteArray.readBigEndian(offset: Int, count: Int): Long {
        var result = 0L
        for (index in offset until offset + count) {
            result = (result shl 8) or (this[index].toLong() and 0xff)
        }
        return result
    }
}
