package ernest.airc

import kotlin.test.Test
import kotlin.test.assertContentEquals

class ScrcpyControlMessageTest {
    @Test
    fun writesBigEndianTouchPacketWithClampedCoordinates() {
        val packet = ScrcpyControlMessage.touch(
            action = 2, pointerId = 0x0123456789abcdefL, x = -1, y = 800,
            width = 1920, height = 480, pressure = 0.5f,
        )
        assertContentEquals(
            byteArrayOf(
                2, 2,
                0x01, 0x23, 0x45, 0x67, 0x89.toByte(), 0xab.toByte(), 0xcd.toByte(), 0xef.toByte(),
                0, 0, 0, 0,
                0, 0, 1, 0xdf.toByte(),
                7, 0x80.toByte(), 1, 0xe0.toByte(),
                0x7f, 0xff.toByte(),
                0, 0, 0, 0, 0, 0, 0, 0,
            ),
            packet,
        )
    }
    @Test
    fun releasesCancelledFingerInScrcpy() {
        val cancelled = ScrcpyControlMessage.touch(3, 1L, 20, 30, 100, 100, 0f)
        val released = ScrcpyControlMessage.touch(1, 1L, 20, 30, 100, 100, 0f)

        assertContentEquals(released, cancelled)
    }
}
