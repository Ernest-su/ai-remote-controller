package ernest.airc.harmony

import ernest.airc.GyroMouseMapper
import ernest.airc.MouseController

internal object HarmonyMouseMotion {
    private var generation = 0
    private var listener: ((String) -> Unit)? = null

    fun start(controller: MouseController, sensitivity: Float): () -> Unit {
        val id = (++generation).toString()
        val mapper = GyroMouseMapper()
        listener = handle@{ payload ->
            val values = payload.split(',')
            if (values.size != 5 && values.size != 8) return@handle
            val timestamp = values[0].toLongOrNull() ?: return@handle
            val rotation = values[1].toIntOrNull() ?: return@handle
            val axes = values.drop(2).map { it.toFloatOrNull() ?: return@handle }
            val gravity = if (axes.size == 6) axes.drop(3).toFloatArray() else null
            mapper.sample(timestamp, axes[0], axes[1], rotation, sensitivity, axes[2], gravity)
                ?.let { (dx, dy) -> controller.move(dx, dy) }
        }
        dispatch(id, "mouse-gyro-start", "")
        return {
            if (id == generation.toString()) {
                listener = null
                dispatch(id, "mouse-gyro-stop", "")
            }
        }
    }

    fun sample(id: String, payload: String) {
        if (id == generation.toString() && harmonyPageActive.value) listener?.invoke(payload)
    }
}
