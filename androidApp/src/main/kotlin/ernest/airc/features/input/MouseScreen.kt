package ernest.airc

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

@Composable
internal fun MouseScreen(state: RemoteUiState, model: RemoteViewModel) {
    val context = LocalContext.current
    val sensors = remember(context) { context.getSystemService(SensorManager::class.java) }
    val gyro = remember(sensors) { sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE) }
    val gravitySensor = remember(sensors) { sensors.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val view = LocalView.current
    var resumed by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var focused by remember(view) { mutableStateOf(view.hasWindowFocus()) }
    DisposableEffect(lifecycle, model) {
        val observer = LifecycleEventObserver { _, event ->
            resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) model.mouse.stop()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); model.mouse.stop() }
    }
    DisposableEffect(view, model) {
        val listener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            focused = hasFocus
            if (!hasFocus) model.mouse.stop()
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        onDispose { if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnWindowFocusChangeListener(listener) }
    }
    val observeGyroscope = remember(sensors, gyro, gravitySensor, view, model) {
        gyro?.let { sensor ->
            { sensitivity: Float -> observeMouseMotion(sensors, sensor, gravitySensor, view, model.mouse, sensitivity) }
        }
    }
    DragMousePage(
        model.mouse, state.connected, mouseAvailable(state.connected, state.tools), state.selected,
        active = resumed && focused, observeGyroscope = observeGyroscope,
    )
}

private fun observeMouseMotion(
    sensors: SensorManager,
    gyro: Sensor,
    gravitySensor: Sensor?,
    view: android.view.View,
    controller: MouseController,
    sensitivity: Float,
): () -> Unit {
    val mapper = GyroMouseMapper()
    var gravity: FloatArray? = null
    val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (!view.hasWindowFocus()) return
            if (event.sensor.type != Sensor.TYPE_GYROSCOPE) {
                val previous = gravity
                gravity = FloatArray(3) { axis ->
                    val value = event.values[axis]
                    if (event.sensor.type == Sensor.TYPE_ACCELEROMETER && previous != null) {
                        previous[axis] * 0.9f + value * 0.1f
                    } else value
                }
                return
            }
            mapper.sample(
                event.timestamp, event.values[0], event.values[1], view.display?.rotation ?: 0,
                sensitivity, event.values[2], gravity,
            )?.let { (dx, dy) -> controller.move(dx, dy) }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }
    if (sensors.registerListener(listener, gyro, SensorManager.SENSOR_DELAY_GAME)) {
        gravitySensor?.let { sensors.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }
    }
    return { sensors.unregisterListener(listener) }
}
