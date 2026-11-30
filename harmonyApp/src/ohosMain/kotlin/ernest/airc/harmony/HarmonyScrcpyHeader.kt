package ernest.airc.harmony

import ernest.airc.ScrcpyVideoFraming
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.get
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.set
import kotlin.experimental.ExperimentalNativeApi

@OptIn(ExperimentalNativeApi::class, ExperimentalForeignApi::class)
@CName("AircScrcpyHeader")
fun aircScrcpyHeader(input: CPointer<ByteVar>?, length: Int, fields: CPointer<LongVar>?): Int {
    if (input == null || fields == null ||
        (length != ScrcpyVideoFraming.CODEC_HEADER_BYTES && length != ScrcpyVideoFraming.RECORD_HEADER_BYTES)) return 0
    return try {
        val bytes = input.readBytes(length)
        if (length == ScrcpyVideoFraming.CODEC_HEADER_BYTES) {
            ScrcpyVideoFraming.requireH264(bytes)
            1
        } else when (val record = ScrcpyVideoFraming.record(bytes)) {
            is ScrcpyVideoFraming.Record.Session -> {
                fields[0] = record.width.toLong()
                fields[1] = record.height.toLong()
                2
            }
            is ScrcpyVideoFraming.Record.Packet -> {
                if (record.presentationTimeUs > 9_007_199_254_740_991L) return 0
                fields[0] = record.sizeBytes.toLong()
                fields[1] = record.presentationTimeUs
                fields[2] = if (record.config) 1 else 0
                fields[3] = if (record.keyFrame) 1 else 0
                3
            }
        }
    } catch (_: IllegalArgumentException) {
        0
    }
}
