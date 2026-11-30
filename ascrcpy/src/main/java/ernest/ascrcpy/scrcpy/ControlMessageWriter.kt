package ernest.ascrcpy.scrcpy

import ernest.airc.ScrcpyControlMessage
import ernest.ascrcpy.adb.AdbChannel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ControlMessageWriter(private val channel: AdbChannel) {
    private data class Touch(val x: Int, val y: Int, val size: VideoSize)
    private val writes = Mutex()
    private val pressed = mutableMapOf<Long, Touch>()
    private var closing = false

    suspend fun injectTouch(
        action: Int,
        pointerId: Long,
        x: Int,
        y: Int,
        screenSize: VideoSize,
        pressure: Float,
    ) {
        writes.withLock {
            if (closing) return@withLock
            if (action == 0 || (action == 2 && pointerId in pressed)) pressed[pointerId] = Touch(x, y, screenSize)
            channel.write(ScrcpyControlMessage.touch(action, pointerId, x, y, screenSize.width, screenSize.height, pressure))
            if (action == 1 || action == 3) pressed.remove(pointerId)
        }
    }

    suspend fun releaseTouches() = writes.withLock {
        closing = true
        for ((pointerId, touch) in pressed) {
            channel.write(ScrcpyControlMessage.touch(1, pointerId, touch.x, touch.y, touch.size.width, touch.size.height, 0f))
        }
        pressed.clear()
    }

    suspend fun injectKey(action: Int, keyCode: Int, repeat: Int = 0, metaState: Int = 0) {
        val message = ByteBuffer.allocate(14).order(ByteOrder.BIG_ENDIAN)
            .put(TYPE_INJECT_KEYCODE)
            .put(action.toByte())
            .putInt(keyCode)
            .putInt(repeat)
            .putInt(metaState)
            .array()
        writes.withLock { if (!closing) channel.write(message) }
    }

    private companion object {
        const val TYPE_INJECT_KEYCODE: Byte = 0
    }
}
