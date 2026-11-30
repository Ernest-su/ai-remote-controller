package ernest.airc

/** Wire format for scrcpy 4.0 touchscreen input. Fields are big-endian. */
object ScrcpyControlMessage {
    private const val ACTION_UP = 1
    private const val ACTION_CANCEL = 3

    fun touch(
        action: Int,
        pointerId: Long,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        pressure: Float,
    ): ByteArray {
        require(width > 0 && height > 0)
        val message = ByteArray(32)
        message[0] = 2
        // scrcpy 4.0 releases a tracked finger only on ACTION_UP.
        message[1] = (if (action == ACTION_CANCEL) ACTION_UP else action).toByte()
        message.putUnsigned(2, 8, pointerId)
        message.putUnsigned(10, 4, x.coerceIn(0, width - 1).toLong())
        message.putUnsigned(14, 4, y.coerceIn(0, height - 1).toLong())
        message.putUnsigned(18, 2, width.coerceAtMost(0xffff).toLong())
        message.putUnsigned(20, 2, height.coerceAtMost(0xffff).toLong())
        message.putUnsigned(22, 2, (pressure.coerceIn(0f, 1f) * 0xffff).toLong())
        // Action button and button state stay zero for touchscreen input.
        return message
    }

    private fun ByteArray.putUnsigned(offset: Int, size: Int, value: Long) {
        for (index in 0 until size) {
            this[offset + index] = (value ushr ((size - index - 1) * 8)).toByte()
        }
    }
}
