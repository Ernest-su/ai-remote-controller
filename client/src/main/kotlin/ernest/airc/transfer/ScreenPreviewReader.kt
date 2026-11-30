package ernest.airc

import java.io.InputStream

/** Adapts the shared frame decoder to the JVM streaming response. */
object ScreenPreviewReader {
    const val MAX_FRAME_BYTES = MAX_PREVIEW_FRAME_BYTES

    fun validate(descriptor: ScreenPreviewDescriptor) = descriptor.requireValidPreview()

    fun read(input: InputStream, descriptor: ScreenPreviewDescriptor, onFrame: (ScreenPreviewFrame) -> Unit) {
        val framing = ScreenPreviewFraming(descriptor, onFrame)
        val chunk = ByteArray(32 * 1024)
        while (!framing.complete) {
            val read = input.read(chunk)
            if (read < 0) break
            framing.accept(chunk, read)
        }
        framing.finish()
    }
}
