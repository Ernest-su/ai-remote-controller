package ernest.ascrcpy.scrcpy

import ernest.ascrcpy.adb.AdbChannel
import java.nio.ByteBuffer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ControlMessageWriterTest {
    @Test fun closingReleasesOnlyHeldPointersAndRejectsLateInput() = runBlocking {
        val packets = mutableListOf<ByteArray>()
        val writer = ControlMessageWriter(object : AdbChannel {
            override suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int = -1
            override suspend fun write(buffer: ByteArray, offset: Int, length: Int) {
                packets += buffer.copyOfRange(offset, offset + length)
            }
            override fun close() = Unit
        })
        val size = VideoSize(640, 480)
        writer.injectTouch(0, 1, 10, 20, size, 1f)
        writer.injectTouch(0, 2, 25, 30, size, 1f)
        writer.injectTouch(2, 1, 35, 40, size, 1f)
        writer.injectTouch(1, 2, 25, 30, size, 0f)
        writer.releaseTouches()
        writer.injectTouch(0, 3, 40, 50, size, 1f)
        writer.releaseTouches()

        assertEquals(listOf(0, 0, 2, 1, 1), packets.map { it[1].toInt() })
        val release = ByteBuffer.wrap(packets.last())
        assertEquals(1L, release.getLong(2))
        assertEquals(35, release.getInt(10))
        assertEquals(40, release.getInt(14))
        assertEquals(0, release.getShort(22).toInt())
    }
}
